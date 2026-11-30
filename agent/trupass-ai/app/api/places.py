"""장소 추천: core가 보낸 후보 안에서 LLM이 장소를 고른다."""
import httpx
from fastapi import APIRouter, Depends, HTTPException, Request
from google.genai.errors import APIError
from pydantic import ValidationError

from app.api.routes import require_internal_key
from app.domain.places import PlaceSelectRequest, PlaceSelectResponse
from app.services.places import InvalidPlaceSelection

router = APIRouter(prefix='/api/v1')


@router.post('/places/select', response_model=PlaceSelectResponse, dependencies=[Depends(require_internal_key)],
             summary='core가 고른 장소 후보와 웹 근거로 묶음별 추천 장소 고르기')
def select_places(body: PlaceSelectRequest, request: Request) -> PlaceSelectResponse:
    try:
        selection, called, inputs, outputs = request.app.state.place_selector.select(body)
    except (InvalidPlaceSelection, ValidationError):
        raise HTTPException(502, detail='AI가 후보에 없는 장소나 올바르지 않은 형식을 돌려줬습니다.') from None
    except (APIError, httpx.RequestError, RuntimeError, ValueError):
        raise HTTPException(503, detail='장소 선정에 실패했습니다. 다시 시도해 주세요.') from None
    return PlaceSelectResponse(**selection.model_dump(), llm_called=called,
                               prompt_tokens=inputs, output_tokens=outputs)
