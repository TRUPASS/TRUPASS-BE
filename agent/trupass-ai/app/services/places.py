"""core가 보낸 장소 후보와 웹 근거로 LLM 한 번에 장소를 고른다. 거리·점수 계산은 하지 않는다(core 담당).

Gemini 구현이 캐시·검증 흐름을 갖고, Claude 구현은 모델을 부르는 부분(_generate)만 바꾼다(claude.py와 같은 방식).
"""
import hashlib
import json
from pathlib import Path

from app.core.cache import TTLCache
from app.core.call_timeout import call_timeout
from app.domain.places import PlacePick, PlaceSelection, PlaceSelectRequest
from app.services.claude import _ClaudeCaller
from app.services.fallback import _FallbackChain
from app.services.gemini_http import http_options

PROMPT_PATH = Path(__file__).resolve().parents[1] / 'prompts' / 'select_places.md'
SYSTEM_INSTRUCTION = PROMPT_PATH.read_text(encoding='utf-8')

MAX_PHRASES = 6
MAX_PHRASE_LENGTH = 30
MAX_NAME_LENGTH = 100
MAX_KIND_LENGTH = 20
MAX_REASON_LENGTH = 80


class InvalidPlaceSelection(ValueError):
    """후보에 있는 장소를 하나도 고르지 않았을 때. ValueError라 폴백 체인이 다음 모델로 넘어가되 쉬게 하지는 않는다."""


def _clip(text: str | None, limit: int) -> str:
    value = ' '.join((text or '').split())
    return value[:limit]


class GeminiPlaceSelector:
    def __init__(self, api_key: str, model: str, cache: TTLCache, timeout: float = 25):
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

    def select(self, request: PlaceSelectRequest) -> tuple[PlaceSelection, bool, int | None, int | None]:
        payload = request.model_dump(mode='json', exclude_none=True)
        cache_key = hashlib.sha256(
            json.dumps([payload, self._model], sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        cached = self._cache.get(cache_key)
        if cached is not None:
            return cached.model_copy(deep=True), False, 0, 0
        if not self._key:
            raise RuntimeError('GEMINI_API_KEY is not configured')

        user_text = json.dumps(payload, ensure_ascii=False, separators=(',', ':'))
        raw, prompt_tokens, output_tokens = self._generate(user_text)
        selection = self.keep_valid(raw, request)
        if not selection.picks:
            raise InvalidPlaceSelection('no pick refers to a known candidate')
        self._cache.put(cache_key, selection.model_copy(deep=True))
        return selection, True, prompt_tokens, output_tokens

    @staticmethod
    def keep_valid(selection: PlaceSelection, request: PlaceSelectRequest) -> PlaceSelection:
        """후보에 없는 key·묶음, 두 번째로 고른 같은 장소, 묶음 한도를 넘는 것을 버린다.

        근거 번호는 받은 것만, 맞는 구절은 phrases에 있는 것만 남긴다. 글자 수는 화면에 맞게 자른다.
        """
        phrases: list[str] = []
        for phrase in selection.phrases:
            value = _clip(phrase, MAX_PHRASE_LENGTH)
            if value and value not in phrases:
                phrases.append(value)
            if len(phrases) == MAX_PHRASES:
                break

        candidates = {group.key: {c.key: c for c in group.candidates} for group in request.groups}
        known_evidence = {e.no for e in request.evidence}
        picked: set[str] = set()
        per_group: dict[str, int] = {}
        kept: list[PlacePick] = []
        for pick in selection.picks:
            key = pick.key.strip()
            group = pick.group.strip()
            candidate = candidates.get(group, {}).get(key)
            if candidate is None or key in picked or per_group.get(group, 0) >= request.per_group:
                continue
            picked.add(key)
            per_group[group] = per_group.get(group, 0) + 1
            fit = _clip(pick.fit_phrase, MAX_PHRASE_LENGTH)
            kept.append(PlacePick(
                key=key,
                group=group,
                # 비면 비운 채로 둔다. 현지 이름을 넣으면 core가 한국어 이름이 없는 것과 가리지 못한다.
                name_ko=_clip(pick.name_ko, MAX_NAME_LENGTH),
                kind=_clip(pick.kind, MAX_KIND_LENGTH),
                reason=_clip(pick.reason, MAX_REASON_LENGTH),
                fit_phrase=fit if fit in phrases else None,
                evidence=sorted({n for n in pick.evidence if n in known_evidence}),
            ))
        area_ko = _clip(selection.area_ko, 50) or None
        return PlaceSelection(phrases=phrases, area_ko=area_ko, picks=kept)

    def _generate(self, user_text: str) -> tuple[PlaceSelection, int | None, int | None]:
        from google.genai import types
        response = self._get_client().models.generate_content(
            model=self._model,
            contents=user_text,
            config=types.GenerateContentConfig(
                http_options=http_options(call_timeout(self._timeout)),
                system_instruction=SYSTEM_INSTRUCTION,
                response_mime_type='application/json',
                response_schema=PlaceSelection,
                temperature=0.2,
                max_output_tokens=4096,
            ),
        )
        if response.parsed is not None:
            selection = PlaceSelection.model_validate(response.parsed)
        elif response.text:
            selection = PlaceSelection.model_validate_json(response.text)
        else:
            raise RuntimeError('Empty Gemini place selection response')
        usage = response.usage_metadata
        return (selection,
                getattr(usage, 'prompt_token_count', None),
                getattr(usage, 'candidates_token_count', None))


class ClaudePlaceSelector(_ClaudeCaller, GeminiPlaceSelector):
    def __init__(self, api_key: str, model: str, cache: TTLCache, effort: str = 'low', timeout: float = 25) -> None:
        super().__init__(api_key, model, cache, timeout)
        self._init_claude(effort)

    def _generate(self, user_text: str) -> tuple[PlaceSelection, int, int]:
        return self._call(SYSTEM_INSTRUCTION, user_text, PlaceSelection, 8192)


class FallbackPlaceSelector(_FallbackChain):
    def select(self, request: PlaceSelectRequest) -> tuple[PlaceSelection, bool, int | None, int | None]:
        return self._run(lambda selector: selector.select(request))
