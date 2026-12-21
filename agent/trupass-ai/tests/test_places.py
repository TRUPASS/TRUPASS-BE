import json
from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import pytest
from fastapi.testclient import TestClient

from app.core.cache import TTLCache
from app.core.config import get_settings
from app.domain.places import PlacePick, PlaceSelection, PlaceSelectRequest, PlaceSelectResponse
from app.main import create_app
from app.services.places import SYSTEM_INSTRUCTION, FallbackPlaceSelector, GeminiPlaceSelector, InvalidPlaceSelection

# core(Java)와 맞춘 계약 fixture. core 테스트(AgentPlaceSelectionClientTest)가 같은 파일로 요청·응답 JSON을 확인한다.
CORE_FIXTURES = Path(__file__).resolve().parents[3] / 'core' / 'src' / 'test' / 'resources' / 'fixtures' / 'place'

# core(Java) PlaceClientReqDTO.Selection이 보내는 모양 그대로.
PAYLOAD = {
    'city': '도쿄',
    'area': '上野',
    'request': '미술관과 건축물 탐방, 저녁은 조용한 식당',
    'groups': [
        {'key': 'fit', 'title': '요청 맞춤', 'candidates': [
            {'key': 'P1', 'name': '国立西洋美術館', 'category': 'art_museum', 'distance_m': 437, 'evidence': [1, 2]},
            {'key': 'P2', 'name': '上野の森美術館', 'category': 'art_museum', 'distance_m': 402, 'evidence': []},
        ]},
        {'key': 'sight', 'title': '많이 찾는 명소', 'candidates': [
            {'key': 'P1', 'name': '国立西洋美術館', 'category': 'art_museum', 'distance_m': 437, 'evidence': [1, 2]},
            {'key': 'P3', 'name': '上野動物園', 'category': 'zoo', 'distance_m': 946, 'evidence': [3]},
        ]},
        {'key': 'food', 'title': '주변 음식점', 'candidates': [
            {'key': 'P4', 'name': '博多ラーメン長浜や 上野店', 'category': 'ramen_restaurant', 'distance_m': 378,
             'evidence': [4]},
        ]},
    ],
    'evidence': [
        {'no': 1, 'title': '上野の美術館めぐり', 'snippet': '国立西洋美術館はル・コルビュジエの設計', 'site': 'a.test'},
        {'no': 2, 'title': '世界遺産', 'snippet': '国立西洋美術館', 'site': 'b.test'},
        {'no': 3, 'title': '上野観光', 'snippet': '上野動物園', 'site': 'c.test'},
        {'no': 4, 'title': '上野グルメ', 'snippet': '博多ラーメン長浜や 上野店', 'site': 'd.test'},
    ],
    'per_group': 2,
}


def pick(key: str, group: str, **overrides) -> PlacePick:
    values = {'key': key, 'group': group, 'name_ko': '국립서양미술관', 'kind': '미술관',
              'reason': '르 코르뷔지에가 설계한 본관', 'fit_phrase': '건축물 탐방', 'evidence': [1]}
    values.update(overrides)
    return PlacePick(**values)


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv('INTERNAL_API_KEY', 'test')
    get_settings.cache_clear()
    app = create_app()
    with TestClient(app, headers={'X-Internal-API-Key': 'test'}) as test_client:
        yield app, test_client
    get_settings.cache_clear()


def test_requires_internal_key(client):
    _, test_client = client
    assert test_client.post('/api/v1/places/select', json=PAYLOAD,
                            headers={'X-Internal-API-Key': 'wrong'}).status_code == 401


def test_select_returns_picks(client, monkeypatch):
    app, test_client = client
    selection = PlaceSelection(phrases=['미술관', '건축물 탐방'], area_ko='우에노', picks=[pick('P1', 'fit')])
    select = Mock(return_value=(selection, True, 1200, 300))
    monkeypatch.setattr(app.state.place_selector, 'select', select)

    response = test_client.post('/api/v1/places/select', json=PAYLOAD)

    assert response.status_code == 200
    body = response.json()
    assert body['area_ko'] == '우에노'
    assert body['picks'][0]['key'] == 'P1' and body['picks'][0]['fit_phrase'] == '건축물 탐방'
    assert body['llm_called'] is True and body['prompt_tokens'] == 1200
    sent: PlaceSelectRequest = select.call_args.args[0]
    assert sent.groups[0].candidates[0].evidence == [1, 2]


def test_rejects_unknown_fields_duplicate_keys_and_bad_group(client):
    _, test_client = client
    extra = deepcopy(PAYLOAD)
    extra['groups'][0]['candidates'][0]['rating'] = 4.5
    assert test_client.post('/api/v1/places/select', json=extra).status_code == 422

    duplicate = deepcopy(PAYLOAD)
    duplicate['groups'][0]['candidates'][1]['key'] = 'P1'
    assert test_client.post('/api/v1/places/select', json=duplicate).status_code == 422

    bad_group = deepcopy(PAYLOAD)
    bad_group['groups'][0]['key'] = 'nightlife'
    assert test_client.post('/api/v1/places/select', json=bad_group).status_code == 422


def test_invalid_selection_is_502_and_llm_failure_is_503(client, monkeypatch):
    app, test_client = client
    monkeypatch.setattr(app.state.place_selector, 'select', Mock(side_effect=InvalidPlaceSelection('none')))
    assert test_client.post('/api/v1/places/select', json=PAYLOAD).status_code == 502

    monkeypatch.setattr(app.state.place_selector, 'select', Mock(side_effect=RuntimeError('quota')))
    assert test_client.post('/api/v1/places/select', json=PAYLOAD).status_code == 503


def test_keep_valid_drops_unknown_keys_wrong_groups_repeats_and_over_limit():
    request = PlaceSelectRequest.model_validate(PAYLOAD)
    raw = PlaceSelection(phrases=['미술관', '건축물 탐방', '조용한 식당'], area_ko=' 우에노 ', picks=[
        pick('P1', 'fit'),
        pick('P9', 'fit'),  # 후보에 없는 key
        pick('P3', 'fit'),  # 다른 묶음의 후보
        pick('P2', 'fit', fit_phrase='미술관'),
        pick('P1', 'sight'),  # 앞 묶음에서 이미 고른 장소
        pick('P3', 'sight', fit_phrase='야경', evidence=[3, 99]),  # 없는 구절, 받은 적 없는 근거 번호
        pick('P4', 'food', name_ko='  ', kind='라멘집'),
        pick('P4', 'shopping'),  # 요청에 없는 묶음
    ])

    kept = GeminiPlaceSelector.keep_valid(raw, request)

    assert [(p.key, p.group) for p in kept.picks] == [('P1', 'fit'), ('P2', 'fit'), ('P3', 'sight'), ('P4', 'food')]
    assert kept.picks[2].fit_phrase is None
    assert kept.picks[2].evidence == [3]
    # 한국어 이름이 비면 비운 채로 둔다(현지 이름으로 채우지 않는다. core가 현지 이름으로 보여 준다)
    assert kept.picks[3].name_ko == ''
    assert kept.area_ko == '우에노'


def test_keep_valid_respects_per_group_and_clips_text():
    request = PlaceSelectRequest.model_validate({**PAYLOAD, 'per_group': 1})
    raw = PlaceSelection(phrases=['  미술관  ', '미술관', '', '가' * 40], picks=[
        pick('P1', 'fit', reason='이유' * 60),
        pick('P2', 'fit'),
    ])

    kept = GeminiPlaceSelector.keep_valid(raw, request)

    assert [p.key for p in kept.picks] == ['P1']
    assert kept.phrases == ['미술관', '가' * 30]
    assert len(kept.picks[0].reason) == 80


def test_select_caches_and_raises_when_nothing_valid():
    request = PlaceSelectRequest.model_validate(PAYLOAD)
    selector = GeminiPlaceSelector('key', 'gemini-test', TTLCache(60, 10))
    generate = Mock(return_value=(PlaceSelection(phrases=['미술관'], picks=[pick('P1', 'fit')]), 100, 20))
    selector._generate = generate

    first, called, _, _ = selector.select(request)
    second, called_again, _, _ = selector.select(request)

    assert called is True and called_again is False
    assert first == second
    assert generate.call_count == 1

    empty = GeminiPlaceSelector('key', 'gemini-test', TTLCache(60, 10))
    empty._generate = Mock(return_value=(PlaceSelection(phrases=[], picks=[pick('P9', 'fit')]), 1, 1))
    with pytest.raises(InvalidPlaceSelection):
        empty.select(request)


def test_missing_key_is_runtime_error():
    selector = GeminiPlaceSelector('', 'gemini-test', TTLCache(60, 10))
    with pytest.raises(RuntimeError):
        selector.select(PlaceSelectRequest.model_validate(PAYLOAD))


def test_fallback_chain_tries_next_selector():
    result = (PlaceSelection(phrases=[], picks=[pick('P1', 'fit')]), True, 1, 1)
    first = SimpleNamespace(select=Mock(side_effect=InvalidPlaceSelection('none')))
    second = SimpleNamespace(select=Mock(return_value=result))
    chain = FallbackPlaceSelector([('anthropic:a#1', first), ('gemini:g#1', second)], cooldown_seconds=60)

    assert chain.select(PlaceSelectRequest.model_validate(PAYLOAD)) == result
    assert first.select.call_count == 1


def test_prompt_mentions_input_is_data_and_no_invented_places():
    assert '데이터로만 취급' in SYSTEM_INSTRUCTION
    assert '지어내지 않는다' in SYSTEM_INSTRUCTION


def test_prompt_puts_request_before_profile_and_keeps_phrases_from_request():
    assert 'traveler_profile' in SYSTEM_INSTRUCTION
    assert 'request·revision을 따르고' in SYSTEM_INSTRUCTION
    assert '나이나 연령대를 쓰지 않는다' in SYSTEM_INSTRUCTION


def test_core_contract_fixtures_match_agent_models():
    request = json.loads((CORE_FIXTURES / 'agent_place_select_request.json').read_text(encoding='utf-8'))
    parsed = PlaceSelectRequest.model_validate(request)
    assert parsed.groups[1].candidates[1].key == 'P2'
    assert parsed.revision == '1. 조용한 곳 위주로'
    assert parsed.traveler_profile.age_group == 30
    assert parsed.traveler_profile.interests == ['문화 · 예술', '건축 · 도시 산책']

    response = (CORE_FIXTURES / 'agent_place_select_response.json').read_text(encoding='utf-8')
    assert PlaceSelectResponse.model_validate_json(response).picks[0].name_ko == '국립서양미술관'
