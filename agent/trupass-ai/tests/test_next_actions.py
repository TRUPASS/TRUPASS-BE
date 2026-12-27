from datetime import date
from unittest.mock import Mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app.bootstrap import install_planner
from app.core.cache import TTLCache
from app.core.config import get_settings
from app.domain.next_actions import NextActions, NextActionsRequest
from app.main import create_app
from app.services.next_actions import (
    SYSTEM_INSTRUCTION,
    ClaudeNextActionChooser,
    FallbackNextActionChooser,
    GeminiNextActionChooser,
    InvalidNextActions,
    to_payload,
)

URL = '/api/v1/trips/next-actions'
# core(Java) AgentClientReqDTO.NextActions가 보내는 모양 그대로.
PAYLOAD = {
    'prompt': '1월 8일부터 10일까지 오사카, 일요일까지는 꼭 돌아와야 해',
    'departure_date': '2027-01-08', 'return_date': '2027-01-10',
    'options': [
        {'action': 'DEPART_EARLIER', 'departure_date': '2027-01-07', 'return_date': '2027-01-09'},
        {'action': 'DEPART_LATER', 'departure_date': '2027-01-09', 'return_date': '2027-01-11'},
        {'action': 'ONE_NIGHT_LESS', 'departure_date': '2027-01-08', 'return_date': '2027-01-09'},
    ],
}


def chosen(*actions: str) -> NextActions:
    return NextActions(reason='일요일까지 돌아와야 한다.', actions=list(actions))


def chooser_returning(result: NextActions) -> GeminiNextActionChooser:
    chooser = GeminiNextActionChooser('fake-key', 'model', TTLCache(600, 8))
    chooser._generate = Mock(return_value=(result, 10, 5))
    return chooser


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
    assert test_client.post(URL, json=PAYLOAD, headers={'X-Internal-API-Key': 'wrong'}).status_code == 401


@pytest.mark.parametrize('actions', [['ONE_NIGHT_LESS', 'DEPART_EARLIER'], []])
def test_returns_chosen_actions_in_order(client, actions):
    app, test_client = client
    app.state.next_action_chooser = chooser_returning(chosen(*actions))
    response = test_client.post(URL, json=PAYLOAD)
    assert response.status_code == 200
    assert response.json() == {'reason': '일요일까지 돌아와야 한다.', 'actions': actions, 'gemini_called': True,
                               'prompt_tokens': 10, 'output_tokens': 5}


@pytest.mark.parametrize(('error', 'status'), [(InvalidNextActions('x'), 502), (RuntimeError('x'), 503)])
def test_llm_failures_become_502_or_503(client, error, status):
    app, test_client = client
    app.state.next_action_chooser = Mock(choose=Mock(side_effect=error))
    assert test_client.post(URL, json=PAYLOAD).status_code == status


@pytest.mark.parametrize('change', [
    {'options': []},
    {'options': [PAYLOAD['options'][0]] * 2},
    {'options': [{**PAYLOAD['options'][0], 'action': 'CHANGE_CITY'}]},
    {'budget_krw': 1},
])
def test_rejects_bad_requests(client, change):
    _, test_client = client
    assert test_client.post(URL, json={**PAYLOAD, **change}).status_code == 422


def test_drops_actions_that_were_not_offered_and_repeats():
    request = NextActionsRequest.model_validate({**PAYLOAD, 'options': PAYLOAD['options'][:2]})
    keep = GeminiNextActionChooser.keep_offered
    assert keep(chosen('ONE_NIGHT_LESS', 'DEPART_LATER', 'DEPART_LATER'), request).actions == ['DEPART_LATER']
    assert keep(chosen(), request).actions == []
    with pytest.raises(InvalidNextActions):
        keep(chosen('ONE_NIGHT_LESS'), request)


def test_dates_are_computed_before_the_llm_call():
    payload = to_payload(NextActionsRequest.model_validate(PAYLOAD))
    assert (payload['departure_date'], payload['return_date']) == ('2027-01-08(금)', '2027-01-10(일)')
    assert payload['options'][1] == {
        'action': 'DEPART_LATER', 'departure_date': '2027-01-09(토)', 'return_date': '2027-01-11(월)',
        'days': ['2027-01-09(토)', '2027-01-10(일)', '2027-01-11(월)']}
    assert payload['days'] == ['2027-01-08(금)', '2027-01-09(토)', '2027-01-10(일)']


def test_same_request_is_cached_and_result_is_a_copy():
    chooser = chooser_returning(chosen('DEPART_LATER'))
    request = NextActionsRequest.model_validate(PAYLOAD)
    first = chooser.choose(request)
    first[0].actions.clear()
    second = chooser.choose(request)
    assert (first[1], second[1]) == (True, False)
    assert second[0].actions == ['DEPART_LATER']
    assert chooser._generate.call_count == 1


def test_without_key_raises_runtime_error():
    with pytest.raises(RuntimeError, match='not configured'):
        GeminiNextActionChooser('', 'model', TTLCache(1, 1)).choose(NextActionsRequest.model_validate(PAYLOAD))


def test_unknown_action_from_the_llm_is_rejected():
    with pytest.raises(ValidationError):
        NextActions(reason='x', actions=['CHANGE_CITY'])


def test_chain_uses_short_time_limits_and_tries_claude_first(monkeypatch, tmp_path):
    monkeypatch.chdir(tmp_path)
    for name in ('ACTION_LLM_TIMEOUT_SECONDS', 'ACTION_LLM_ATTEMPT_TIMEOUT_SECONDS'):
        monkeypatch.setenv(name, '')
    monkeypatch.setenv('LLM_PROVIDERS', 'anthropic,gemini')
    monkeypatch.setenv('ANTHROPIC_API_KEYS', 'key-a')
    monkeypatch.setenv('GEMINI_API_KEYS', 'gem-key')
    get_settings.cache_clear()
    app = FastAPI()
    try:
        install_planner(app)
    finally:
        get_settings.cache_clear()
    chain = app.state.next_action_chooser
    assert isinstance(chain, FallbackNextActionChooser)
    assert [type(target) for _, target in chain._entries][0] is ClaudeNextActionChooser
    # core는 6초(BudgetAlternativeFinder.CHOICE_LIMIT)만 기다린다.
    assert (chain._total, chain._attempt) == (5, 3)


def test_prompt_documents_every_action_and_output_field():
    for word in ('DEPART_EARLIER', 'DEPART_LATER', 'ONE_NIGHT_LESS', '| reason |', '| actions |', '빈 배열'):
        assert word in SYSTEM_INSTRUCTION


def test_dates_are_parsed():
    assert NextActionsRequest.model_validate(PAYLOAD).options[0].departure_date == date(2027, 1, 7)
