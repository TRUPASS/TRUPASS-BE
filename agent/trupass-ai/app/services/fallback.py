"""여러 LLM(공급자·모델·키)을 순서대로 시도하는 래퍼.

앞의 항목이 실패하면 다음 항목으로 넘어간다. 모두 실패하면 마지막 오류를 그대로 올려서
라우트의 기존 상태 코드 매핑(502·503)이 바뀌지 않게 한다.
요청 하나의 전체 시간을 정해 두고, 남은 시간 안에서만 다음 항목을 시도한다.
로그에는 `provider:model#번호` 이름만 남기고 키 값은 남기지 않는다.
"""

import logging
import time
from collections.abc import Callable
from typing import Any

import httpx
from google.genai.errors import APIError

from app.core.call_timeout import limit_call
from app.domain.models import TripInput, TripRequirements
from app.domain.recommend import Recommendation, RecommendRequest
from app.services.claude import ModelOutputError, ModelTimeoutError
from app.services.recommender import InvalidRecommendation

logger = logging.getLogger(__name__)

# 남은 시간이 이보다 짧으면 다음 항목을 시도하지 않는다. 답을 받을 가능성이 거의 없다.
MIN_ATTEMPT_SECONDS = 2.0

# 다음 항목으로 넘어가도 되는 오류. 그 밖의 오류(코드 버그 등)는 바로 올린다.
FALLBACK_ERRORS: tuple[type[BaseException], ...] = (
    APIError, httpx.RequestError, RuntimeError, ValueError, InvalidRecommendation,
)


def _is_unavailable(exc: BaseException) -> bool:
    """키·모델 자체가 안 되는 오류인지. 이런 항목은 잠시 건너뛴다.

    응답 내용이 틀린 경우(검증 실패, 거절, 토큰 부족)는 그 입력만의 문제라 건너뛰지 않는다.
    """
    if isinstance(exc, (InvalidRecommendation, ValueError, ModelOutputError)):
        return False
    return isinstance(exc, (APIError, httpx.RequestError, RuntimeError))


def _is_timeout(exc: BaseException) -> bool:
    """제한 시간이 끝나서 끊긴 오류인지. 공급자가 준 다른 오류(503, 연결 실패 등)는 아니다.

    Gemini에는 제한 시간을 X-Server-Timeout으로도 보내므로, 서버가 먼저 끊으면 504(DEADLINE_EXCEEDED)로 온다.
    """
    if isinstance(exc, APIError):
        return exc.code == 504
    return isinstance(exc, (httpx.TimeoutException, ModelTimeoutError))


class _FallbackChain:
    def __init__(self, entries: list[tuple[str, Any]], cooldown_seconds: float,
                 clock: Callable[[], float] = time.monotonic, *,
                 total_seconds: float = 25, attempt_seconds: float = 15) -> None:
        if not entries:
            raise ValueError('at least one LLM entry is required')
        self._entries = entries
        self._cooldown = cooldown_seconds
        self._clock = clock
        self._total = total_seconds
        self._attempt = attempt_seconds
        self._blocked_until: dict[str, float] = {}

    @property
    def labels(self) -> list[str]:
        return [label for label, _ in self._entries]

    def _order(self) -> list[tuple[str, Any]]:
        now = self._clock()
        ready = [entry for entry in self._entries if self._blocked_until.get(entry[0], 0) <= now]
        # 모두 쉬는 중이면 그래도 전부 다시 시도한다. 아무것도 안 해 보고 실패하지 않기 위해서다.
        return ready or list(self._entries)

    def _run(self, call: Callable[[Any], Any]) -> Any:
        last: BaseException | None = None
        deadline = self._clock() + self._total
        order = self._order()
        for index, (label, target) in enumerate(order):
            started = self._clock()
            remaining = deadline - started
            if last is not None and remaining < MIN_ATTEMPT_SECONDS:
                logger.warning('LLM time budget (%ss) is used up, skipping %d left', self._total, len(order) - index)
                break
            is_last = index == len(order) - 1
            limit = remaining if is_last else min(self._attempt, remaining)
            try:
                with limit_call(limit):
                    result = call(target)
            except FALLBACK_ERRORS as exc:
                last = exc
                # 앞 항목이 시간을 써서 짧게 받은 시간이 끝나 끊긴 경우는 이 항목이 죽었다고 볼 수 없다.
                # 같은 때에 왔더라도 공급자가 준 오류면 쉬게 한다.
                cut_short = (_is_timeout(exc) and limit < self._attempt
                             and self._clock() - started >= limit * 0.9)
                if self._cooldown and _is_unavailable(exc) and not cut_short:
                    self._blocked_until[label] = self._clock() + self._cooldown
                logger.warning('LLM %s failed (%s), trying next', label, type(exc).__name__)
                continue
            self._blocked_until.pop(label, None)
            logger.info('LLM %s served the request', label)
            return result
        assert last is not None
        raise last


class FallbackAnalyzer(_FallbackChain):
    def analyze(self, request: TripInput) -> tuple[TripRequirements, bool, int | None, int | None]:
        return self._run(lambda analyzer: analyzer.analyze(request))


class FallbackRecommender(_FallbackChain):
    def recommend(self, request: RecommendRequest) -> tuple[Recommendation, bool, int | None, int | None]:
        return self._run(lambda recommender: recommender.recommend(request))
