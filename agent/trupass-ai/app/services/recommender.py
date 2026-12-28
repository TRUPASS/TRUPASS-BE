"""후보 목록을 받아 Gemini 한 번으로 추천 조합을 고른다. 합계 금액은 응답에 넣지 않는다(core 담당)."""
import hashlib
import json
import re
from pathlib import Path
from typing import Any

from app.core.cache import TTLCache
from app.core.call_timeout import call_timeout
from app.domain.recommend import Recommendation, RecommendRequest
from app.services.gemini_http import http_options

PROMPT_PATH = Path(__file__).resolve().parents[1] / 'prompts' / 'recommend_combinations.md'
SYSTEM_INSTRUCTION = PROMPT_PATH.read_text(encoding='utf-8')

_KEY = re.compile(r'(?<![A-Za-z0-9])[FS][0-9]{1,2}(?![A-Za-z0-9])')


class InvalidRecommendation(Exception):
    """Gemini가 후보에 없는 key만 골랐을 때."""


def price_facts(request: RecommendRequest) -> dict[str, Any]:
    """AI가 가격을 직접 견주다 틀리지 않도록 미리 비교한 결과. 값이 같으면 key를 모두 넣는다."""
    def cheapest(candidates: list[Any]) -> list[str]:
        lowest = min((c.price_krw for c in candidates), default=None)
        return [c.key for c in candidates if c.price_krw == lowest]

    direct = [f for f in request.flights if not f.outbound.stops and not (f.inbound and f.inbound.stops)]
    facts: dict[str, Any] = {
        'cheapest_flight_keys': cheapest(request.flights),
        'cheapest_direct_flight_keys': cheapest(direct),
        'cheapest_stay_keys': cheapest(request.stays),
    }
    if request.trip.budget_krw is not None:
        lowest_total = min(f.price_krw for f in request.flights) + min(s.price_krw for s in request.stays)
        facts['within_budget_possible'] = lowest_total <= request.trip.budget_krw
    return facts


class GeminiRecommender:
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

    def recommend(self, request: RecommendRequest) -> tuple[Recommendation, bool, int | None, int | None]:
        payload = request.model_dump(mode='json', by_alias=True, exclude_none=True)
        payload['price_facts'] = price_facts(request)
        cache_key = hashlib.sha256(
            json.dumps([payload, self._model], sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        cached = self._cache.get(cache_key)
        if cached is not None:
            return cached.model_copy(deep=True), False, 0, 0
        if not self._key:
            raise RuntimeError('GEMINI_API_KEY is not configured')

        user_text = json.dumps(payload, ensure_ascii=False, separators=(',', ':'))
        raw, prompt_tokens, output_tokens = self._generate(user_text)
        recommendation = self.keep_valid(raw, request)
        if not recommendation.options:
            raise InvalidRecommendation('no option refers to known candidates')
        self._cache.put(cache_key, recommendation.model_copy(deep=True))
        return recommendation, True, prompt_tokens, output_tokens

    @staticmethod
    def keep_valid(recommendation: Recommendation, request: RecommendRequest) -> Recommendation:
        """후보에 없는 key, 같은 조합 반복을 버리고 max_options개까지만 남긴다. 문장에 섞인 key는 이름으로 바꾼다."""
        names = {f.key: f.carrier or '항공편' for f in request.flights} | {s.key: s.name for s in request.stays}

        def readable(text: str) -> str:
            return _KEY.sub(lambda match: names.get(match[0], match[0]), text)

        flight_keys = {f.key for f in request.flights}
        stay_keys = {s.key for s in request.stays}
        seen: set[tuple[str, str]] = set()
        kept = []
        for option in recommendation.options:
            pair = (option.flight_key.strip(), option.stay_key.strip())
            if pair[0] not in flight_keys or pair[1] not in stay_keys or pair in seen:
                continue
            seen.add(pair)
            kept.append(option.model_copy(update={
                'flight_key': pair[0], 'stay_key': pair[1], 'title': readable(option.title),
                'reason': readable(option.reason)}))
            if len(kept) == request.max_options:
                break
        return Recommendation(summary=readable(recommendation.summary), options=kept)

    def _generate(self, user_text: str) -> tuple[Recommendation, int | None, int | None]:
        from google.genai import types
        response = self._get_client().models.generate_content(
            model=self._model,
            contents=user_text,
            config=types.GenerateContentConfig(
                http_options=http_options(call_timeout(self._timeout)),
                system_instruction=SYSTEM_INSTRUCTION,
                response_mime_type='application/json',
                response_schema=Recommendation,
                temperature=0.2,
                max_output_tokens=2048,
            ),
        )
        if response.parsed is not None:
            recommendation = Recommendation.model_validate(response.parsed)
        elif response.text:
            recommendation = Recommendation.model_validate_json(response.text)
        else:
            raise RuntimeError('Empty Gemini recommendation response')
        usage = response.usage_metadata
        return (recommendation,
                getattr(usage, 'prompt_token_count', None),
                getattr(usage, 'candidates_token_count', None))
