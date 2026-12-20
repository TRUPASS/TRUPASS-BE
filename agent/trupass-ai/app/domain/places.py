"""core가 고른 장소 후보와 웹 근거로 장소를 고르는 요청·응답 모델.

후보는 core가 장소 DB(Overture)에서 숙소 주변만 골라 묶음별로 보낸다. AI는 그 후보 key(P1, P2 …) 안에서만 고르고,
한국어 이름·종류·한 줄 이유·맞는 요청 구절·근거 번호를 쓴다. 거리·좌표·점수 계산은 core가 한다.
JSON은 core(Java) PlaceClientReqDTO.Selection / PlaceClientResDTO.Selection과 맞춘다.
"""
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

from app.domain.recommend import TravelerProfile

PlaceKey = Annotated[str, StringConstraints(strip_whitespace=True, pattern=r'^P[0-9]{1,3}$')]
GroupKey = Literal['fit', 'sight', 'food', 'shopping']


class _Strict(BaseModel):
    model_config = ConfigDict(extra='forbid', populate_by_name=True)


class PlaceCandidate(_Strict):
    """후보 장소 하나. name은 현지 표기(대개 일본어), name_alt는 괄호에 있던 영문 표기."""
    key: PlaceKey
    name: str = Field(min_length=1, max_length=300)
    name_alt: str | None = Field(default=None, max_length=300)
    category: str | None = Field(default=None, max_length=80)
    distance_m: int = Field(ge=0)
    # core가 문자열로 대조해 찾은, 이 장소 이름이 나온 근거 번호
    evidence: list[int] = Field(default=[], max_length=30)


class CandidateGroup(_Strict):
    """화면 묶음 하나와 그 후보. fit은 요청 맞춤, sight는 명소, food는 음식점, shopping은 쇼핑."""
    key: GroupKey
    title: str = Field(max_length=30)
    candidates: list[PlaceCandidate] = Field(default=[], max_length=15)

    @model_validator(mode='after')
    def unique_keys(self):
        keys = [c.key for c in self.candidates]
        if len(keys) != len(set(keys)):
            raise ValueError(f'{self.key} candidate keys must be unique')
        return self


class Evidence(_Strict):
    """웹 근거 한 건(검색 API가 준 제목·발췌). core가 AI 입력이 허용된 것만 보낸다."""
    no: int = Field(ge=1)
    title: str | None = Field(default=None, max_length=500)
    snippet: str | None = Field(default=None, max_length=1000)
    site: str | None = Field(default=None, max_length=200)


class PlaceSelectRequest(_Strict):
    city: str = Field(min_length=1, max_length=50)
    area: str | None = Field(default=None, max_length=50)
    request: str | None = Field(default=None, max_length=500)
    revision: str | None = Field(default=None, max_length=1000)
    groups: list[CandidateGroup] = Field(min_length=1, max_length=4)
    evidence: list[Evidence] = Field(default=[], max_length=30)
    per_group: int = Field(default=3, ge=1, le=5)
    traveler_profile: TravelerProfile | None = None

    @model_validator(mode='after')
    def unique_groups_and_evidence(self):
        groups = [g.key for g in self.groups]
        if len(groups) != len(set(groups)):
            raise ValueError('group keys must be unique')
        numbers = [e.no for e in self.evidence]
        if len(numbers) != len(set(numbers)):
            raise ValueError('evidence numbers must be unique')
        return self


class PlacePick(BaseModel):
    """AI가 고른 장소 하나."""
    key: str
    group: str
    name_ko: str
    kind: str
    reason: str
    fit_phrase: str | None = None
    evidence: list[int] = []


class PlaceSelection(BaseModel):
    """LLM 응답 스키마. phrases는 요청을 나눈 구절, area_ko는 동네 이름의 한국어 표기."""
    phrases: list[str]
    area_ko: str | None = None
    picks: list[PlacePick]


class PlaceSelectResponse(PlaceSelection):
    llm_called: bool
    prompt_tokens: int | None = None
    output_tokens: int | None = None
