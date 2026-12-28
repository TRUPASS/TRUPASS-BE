import importlib.util
import logging
from typing import Any

from fastapi import FastAPI

from app.api.places import router as places_router
from app.api.routes import router
from app.core.cache import TTLCache
from app.core.config import Settings, get_settings
from app.core.prompt_memory import PromptMemory
from app.services.analyzer import GeminiAnalyzer
from app.services.claude import ClaudeAnalyzer, ClaudeRecommender
from app.services.fallback import FallbackAnalyzer, FallbackRecommender
from app.services.next_actions import (
    ClaudeNextActionChooser,
    FallbackNextActionChooser,
    GeminiNextActionChooser,
)
from app.services.places import ClaudePlaceSelector, FallbackPlaceSelector, GeminiPlaceSelector
from app.services.recommender import GeminiRecommender

logger = logging.getLogger(__name__)


def _entries(settings: Settings, gemini_type: type, claude_type: type, cache: TTLCache,
             timeout: float) -> list[tuple[str, Any]]:
    """LLM_PROVIDERS 순서대로 (이름, 구현) 목록을 만든다.

    같은 공급자 안에서는 모델 하나에 키를 차례로 붙인다. 키 하나의 크레딧이 떨어져도
    같은 모델의 다음 키가 먼저 시도된다. 이름에는 키 번호만 넣고 키 값은 넣지 않는다.
    """
    entries: list[tuple[str, Any]] = []
    for provider in settings.provider_order():
        keys = settings.keys_for(provider)
        models = settings.models_for(provider)
        if not keys:
            logger.warning('LLM provider %s has no API key, skipped', provider)
            continue
        if provider == 'anthropic' and importlib.util.find_spec('anthropic') is None:
            logger.error('LLM provider anthropic needs the anthropic package, skipped')
            continue
        for model in models:
            for index, key in enumerate(keys, start=1):
                if provider == 'anthropic':
                    instance = claude_type(key, model, cache, effort=settings.anthropic_effort,
                                           timeout=timeout)
                else:
                    instance = gemini_type(key, model, cache, timeout)
                entries.append((f'{provider}:{model}#{index}', instance))
    return entries


def _chain(settings: Settings, entries: list[tuple[str, Any]], wrapper: type, fallback: Any,
           total: float, attempt: float) -> Any:
    if not entries:
        # 키가 하나도 없으면 예전처럼 Gemini 하나를 둔다. 호출할 때 "키 없음" 오류가 난다.
        return fallback
    if len(entries) == 1:
        # 하나뿐이면 래퍼 없이 그대로 둔다. 기존 테스트가 이 객체의 속성을 직접 바꾼다.
        return entries[0][1]
    return wrapper(entries, settings.llm_cooldown_seconds, total_seconds=total, attempt_seconds=attempt)


def install_planner(app: FastAPI, analyzer_type: type[GeminiAnalyzer] = GeminiAnalyzer,
                    recommender_type: type[GeminiRecommender] = GeminiRecommender,
                    place_selector_type: type[GeminiPlaceSelector] = GeminiPlaceSelector,
                    chooser_type: type[GeminiNextActionChooser] = GeminiNextActionChooser) -> None:
    settings = get_settings()
    app.state.prompt_memory = PromptMemory(settings.prompt_ttl_seconds, settings.prompt_max_entries)

    total, attempt = settings.llm_timeout_seconds, settings.llm_attempt_timeout_seconds
    analyze_cache = TTLCache(settings.cache_ttl_seconds, settings.cache_max_entries)
    analyzers = _entries(settings, analyzer_type, ClaudeAnalyzer, analyze_cache, total)
    app.state.analyzer = _chain(settings, analyzers, FallbackAnalyzer,
                                analyzer_type(settings.gemini_api_key, settings.gemini_model, analyze_cache,
                                              total),
                                total, attempt)

    recommend_cache = TTLCache(settings.cache_ttl_seconds, settings.cache_max_entries)
    recommenders = _entries(settings, recommender_type, ClaudeRecommender, recommend_cache, total)
    app.state.recommender = _chain(settings, recommenders, FallbackRecommender,
                                   recommender_type(settings.gemini_api_key, settings.gemini_model, recommend_cache,
                                                    total),
                                   total, attempt)

    # 장소 선정도 조건 추출·조합 추천과 같은 LLM 순서(LLM_PROVIDERS)와 폴백을 쓴다.
    place_total, place_attempt = settings.place_llm_timeout_seconds, settings.place_llm_attempt_timeout_seconds
    place_cache = TTLCache(settings.cache_ttl_seconds, settings.cache_max_entries)
    selectors = _entries(settings, place_selector_type, ClaudePlaceSelector, place_cache, place_total)
    app.state.place_selector = _chain(settings, selectors, FallbackPlaceSelector,
                                      place_selector_type(settings.gemini_api_key, settings.gemini_model, place_cache,
                                                          place_total),
                                      place_total, place_attempt)

    # 예산을 넘을 때 바꿀 조건 고르기. 고르지 못하면 core가 정해진 순서로 찾는다.
    action_total, action_attempt = settings.action_llm_timeout_seconds, settings.action_llm_attempt_timeout_seconds
    action_cache = TTLCache(settings.cache_ttl_seconds, settings.cache_max_entries)
    choosers = _entries(settings, chooser_type, ClaudeNextActionChooser, action_cache, action_total)
    app.state.next_action_chooser = _chain(settings, choosers, FallbackNextActionChooser,
                                           chooser_type(settings.gemini_api_key, settings.gemini_model, action_cache,
                                                        action_total),
                                           action_total, action_attempt)

    logger.info('LLM order: %s', ', '.join(label for label, _ in analyzers) or 'gemini (no key)')
    app.include_router(router)
    app.include_router(places_router)
