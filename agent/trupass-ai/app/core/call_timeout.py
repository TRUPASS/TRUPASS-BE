"""LLM 호출 한 번에 허락된 시간을 폴백 체인에서 실제 호출부까지 전달한다.

체인은 남은 시간을 알고, 호출부(Gemini·Claude·ADK)는 요청을 보낸다. 그 사이의 메서드 시그니처를 바꾸지 않으려고
ContextVar를 쓴다. 요청마다 스레드가 달라도 값이 섞이지 않는다.
"""

from collections.abc import Iterator
from contextlib import contextmanager
from contextvars import ContextVar

_limit: ContextVar[float | None] = ContextVar('llm_call_timeout', default=None)


def call_timeout(default: float) -> float:
    """이번 호출에 쓸 시간(초). 체인 없이 LLM 하나만 쓰면 default를 쓴다."""
    limit = _limit.get()
    return default if limit is None else limit


@contextmanager
def limit_call(seconds: float) -> Iterator[None]:
    token = _limit.set(seconds)
    try:
        yield
    finally:
        _limit.reset(token)
