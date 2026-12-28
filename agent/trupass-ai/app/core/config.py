from functools import lru_cache
from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


def _split(value: str) -> list[str]:
    return [item.strip() for item in value.split(',') if item.strip()]


class Settings(BaseSettings):
    # docker compose의 env_file은 `KEY=`를 빈 문자열로 넘긴다. 빈 값은 설정 안 한 것으로 보고 기본값을 쓴다.
    model_config = SettingsConfigDict(env_file='.env', extra='ignore', env_ignore_empty=True)

    gemini_api_key: str = Field(default='', validation_alias=AliasChoices('GEMINI_API_KEY', 'GOOGLE_API_KEY'))
    gemini_model: str = 'gemini-2.5-flash-lite'
    internal_api_key: str = ''
    prompt_ttl_seconds: int = Field(default=600, ge=1)
    prompt_max_entries: int = Field(default=256, ge=1)
    cache_ttl_seconds: int = 600
    cache_max_entries: int = 256

    # LLM 여러 개를 순서대로 시도한다. 앞의 것이 실패하면 다음 키·모델로 넘어간다.
    # 비우면 지금처럼 Gemini 하나만 쓴다.
    llm_providers: str = 'gemini'
    # 같은 공급자의 키·모델을 쉼표로 여러 개 넣을 수 있다. 비우면 위의 단일 값을 쓴다.
    gemini_api_keys: str = ''
    gemini_models: str = ''
    anthropic_api_keys: str = Field(default='', validation_alias=AliasChoices('ANTHROPIC_API_KEYS', 'ANTHROPIC_API_KEY'))
    anthropic_models: str = 'claude-opus-5-5'
    anthropic_effort: str = 'low'
    # 요청 하나에 LLM이 쓰는 전체 시간(초). core가 기다리는 시간(agent-read-timeout 30초)보다 짧아야 한다.
    llm_timeout_seconds: float = Field(default=25, gt=0)
    # 뒤에 시도할 LLM이 남아 있을 때 호출 한 번에 쓰는 최대 시간(초). 마지막 LLM은 남은 시간을 모두 쓴다.
    llm_attempt_timeout_seconds: float = Field(default=15, gt=0)
    # 장소 선정은 core가 20초(selection-timeout)만 기다려서 따로 둔다.
    place_llm_timeout_seconds: float = Field(default=17, gt=0)
    place_llm_attempt_timeout_seconds: float = Field(default=10, gt=0)
    # 예산을 넘을 때 바꿀 조건 고르기는 core가 6초만 기다려서 따로 둔다.
    action_llm_timeout_seconds: float = Field(default=5, gt=0)
    action_llm_attempt_timeout_seconds: float = Field(default=3, gt=0)
    llm_cooldown_seconds: int = Field(default=60, ge=0)

    def provider_order(self) -> list[str]:
        return [name.lower() for name in _split(self.llm_providers)] or ['gemini']

    def keys_for(self, provider: str) -> list[str]:
        if provider == 'gemini':
            return _split(self.gemini_api_keys) or _split(self.gemini_api_key)
        if provider == 'anthropic':
            return _split(self.anthropic_api_keys)
        raise ValueError(f'unknown LLM provider: {provider}')

    def models_for(self, provider: str) -> list[str]:
        if provider == 'gemini':
            return _split(self.gemini_models) or [self.gemini_model]
        if provider == 'anthropic':
            return _split(self.anthropic_models)
        raise ValueError(f'unknown LLM provider: {provider}')


@lru_cache

def get_settings() -> Settings:
    return Settings()
