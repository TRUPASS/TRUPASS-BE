"""예산 안 조합이 없을 때 무엇을 바꿔 다시 찾을지 고르는 요청·응답 모델.

가능한 행동과 바꾼 날짜는 core가 정한다. AI는 그 안에서 고르기만 하고, 검색과 금액 계산은 core가 한다.
JSON은 core(Java) AgentClientReqDTO / AgentClientResDTO와 맞춘다.
"""
from datetime import date
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

Action = Literal['DEPART_EARLIER', 'DEPART_LATER', 'ONE_NIGHT_LESS']


class _Strict(BaseModel):
    model_config = ConfigDict(extra='forbid', str_strip_whitespace=True)


class ActionOption(_Strict):
    """고를 수 있는 행동 하나와, 그렇게 바꿨을 때의 일정."""
    action: Action
    departure_date: date
    return_date: date


class NextActionsRequest(_Strict):
    """문장 3개는 /trips/plan에 보내는 것과 같다(수정 요청 포함)."""
    prompt: str | None = Field(default=None, max_length=3000)
    accommodation_prompt: str | None = Field(default=None, max_length=1000)
    purpose_prompt: str | None = Field(default=None, max_length=1000)
    departure_date: date
    return_date: date
    options: list[ActionOption] = Field(min_length=1, max_length=3)

    @model_validator(mode='after')
    def unique_actions(self):
        actions = [option.action for option in self.options]
        if len(actions) != len(set(actions)):
            raise ValueError('options must have unique actions')
        return self


class NextActions(BaseModel):
    """LLM 응답 스키마. actions는 먼저 해 볼 순서이고, 아무것도 바꾸면 안 되면 빈 배열이다."""
    reason: str
    actions: list[Action]


class NextActionsResponse(NextActions):
    gemini_called: bool
    prompt_tokens: int | None = None
    output_tokens: int | None = None
