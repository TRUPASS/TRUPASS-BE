"""여행자가 쓴 문장을 보고, 예산을 넘을 때 바꿔도 되는 조건을 LLM 한 번으로 고른다."""
import hashlib
import json
from datetime import date, timedelta
from pathlib import Path
from typing import Any

from app.core.cache import TTLCache
from app.core.call_timeout import call_timeout
from app.domain.next_actions import NextActions, NextActionsRequest
from app.services.claude import _ClaudeCaller
from app.services.fallback import _FallbackChain
from app.services.gemini_http import http_options

PROMPT_PATH = Path(__file__).resolve().parents[1] / 'prompts' / 'choose_next_actions.md'
SYSTEM_INSTRUCTION = PROMPT_PATH.read_text(encoding='utf-8')

_WEEKDAYS = '월화수목금토일'


class InvalidNextActions(ValueError):
    """고를 수 없는 행동만 골랐을 때. 빈 배열은 바꾸면 안 된다는 뜻이라 오류가 아니다."""


def _with_weekday(day: date) -> str:
    return f'{day.isoformat()}({_WEEKDAYS[day.weekday()]})'


def to_payload(request: NextActionsRequest) -> dict[str, Any]:
    """AI가 날짜를 직접 따지다 틀리지 않도록 요일과 일정에 들어가는 날을 미리 계산해 적는다."""
    payload = request.model_dump(mode='json', exclude_none=True)
    for item, source in [(payload, request), *zip(payload['options'], request.options, strict=True)]:
        item['departure_date'] = _with_weekday(source.departure_date)
        item['return_date'] = _with_weekday(source.return_date)
        nights = (source.return_date - source.departure_date).days
        item['days'] = [_with_weekday(source.departure_date + timedelta(days=n)) for n in range(nights + 1)]
    return payload


class GeminiNextActionChooser:
    def __init__(self, api_key: str, model: str, cache: TTLCache, timeout: float = 5):
        self._key = api_key
        self._model = model
        self._cache = cache
        self._timeout = timeout
        self._client = None

    def _get_client(self):
        if self._client is None:
            from google import genai
            self._client = genai.Client(api_key=self._key)
        return self._client

    def choose(self, request: NextActionsRequest) -> tuple[NextActions, bool, int | None, int | None]:
        payload = to_payload(request)
        cache_key = hashlib.sha256(
            json.dumps([payload, self._model], sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        cached = self._cache.get(cache_key)
        if cached is not None:
            return cached.model_copy(deep=True), False, 0, 0
        if not self._key:
            raise RuntimeError('GEMINI_API_KEY is not configured')

        raw, prompt_tokens, output_tokens = self._generate(
            json.dumps(payload, ensure_ascii=False, separators=(',', ':')))
        chosen = self.keep_offered(raw, request)
        self._cache.put(cache_key, chosen.model_copy(deep=True))
        return chosen, True, prompt_tokens, output_tokens

    @staticmethod
    def keep_offered(chosen: NextActions, request: NextActionsRequest) -> NextActions:
        """고를 수 없는 행동과 반복을 버린다."""
        offered = {option.action for option in request.options}
        kept = [action for action in dict.fromkeys(chosen.actions) if action in offered]
        if chosen.actions and not kept:
            raise InvalidNextActions('no action was offered')
        return chosen.model_copy(update={'actions': kept})

    def _generate(self, user_text: str) -> tuple[NextActions, int | None, int | None]:
        from google.genai import types
        response = self._get_client().models.generate_content(
            model=self._model,
            contents=user_text,
            config=types.GenerateContentConfig(
                http_options=http_options(call_timeout(self._timeout)),
                system_instruction=SYSTEM_INSTRUCTION,
                response_mime_type='application/json',
                response_schema=NextActions,
                temperature=0,
                max_output_tokens=512,
            ),
        )
        if response.parsed is not None:
            chosen = NextActions.model_validate(response.parsed)
        elif response.text:
            chosen = NextActions.model_validate_json(response.text)
        else:
            raise RuntimeError('Empty Gemini next actions response')
        usage = response.usage_metadata
        return (chosen,
                getattr(usage, 'prompt_token_count', None),
                getattr(usage, 'candidates_token_count', None))


class ClaudeNextActionChooser(_ClaudeCaller, GeminiNextActionChooser):
    def __init__(self, api_key: str, model: str, cache: TTLCache, effort: str = 'low', timeout: float = 5,
                 *, server_fallback: bool = True) -> None:
        super().__init__(api_key, model, cache, timeout)
        self._init_claude(effort, server_fallback)

    def _generate(self, user_text: str) -> tuple[NextActions, int, int]:
        # 생각(thinking) 토큰도 max_tokens에 들어가므로 출력 크기보다 넉넉하게 잡는다.
        return self._call(SYSTEM_INSTRUCTION, user_text, NextActions, 4096)


class FallbackNextActionChooser(_FallbackChain):
    def choose(self, request: NextActionsRequest) -> tuple[NextActions, bool, int | None, int | None]:
        return self._run(lambda chooser: chooser.choose(request))
