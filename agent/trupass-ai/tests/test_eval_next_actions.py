from unittest.mock import Mock

import pytest
from app.domain.next_actions import NextActions
from evals import next_actions as evals
from evals.next_actions import SHIFTS, build_request, load_cases, run_cases, score
from google.genai.errors import APIError

CASES = load_cases()


def test_cases_are_distinct_and_consistent():
    assert len({case['id'] for case in CASES}) == len(CASES) == 16
    for case in CASES:
        assert not set(case['must']) & set(case['must_not'])
        assert set(case['must'] + case['must_not'] + case['first']) <= set(SHIFTS)
        assert len(build_request(case).options) == 3


def test_score_checks_forbidden_missing_and_first_actions():
    case = {'must': ['ONE_NIGHT_LESS'], 'must_not': ['DEPART_LATER'], 'first': ['ONE_NIGHT_LESS']}

    def scored(*actions):
        return list(score(case, NextActions(reason='', actions=list(actions))).values())

    assert scored('ONE_NIGHT_LESS', 'DEPART_EARLIER') == [True, True, True, True]
    assert scored('DEPART_LATER', 'ONE_NIGHT_LESS') == [True, False, True, False]
    assert scored() == [True, True, False, False]
    assert list(score(case, None).values()) == [False] * 4
    assert score({**case, 'first': []}, None)['order'] is None


@pytest.mark.parametrize(('code', 'calls'), [(503, 2), (400, 1)])
def test_only_temporary_errors_are_retried(monkeypatch, code, calls):
    monkeypatch.setattr(evals.time, 'sleep', Mock())
    good = (NextActions(reason='', actions=[]), True, 1, 1)
    chooser = Mock(choose=Mock(side_effect=[APIError(code, {}), good]))
    [row] = run_cases(CASES[:1], lambda: chooser)
    assert row['calls'] == calls
    assert (row['error'] is None) is (code == 503)


def test_does_not_call_the_llm_without_yes(monkeypatch, capsys):
    monkeypatch.setattr(evals, 'make_chooser', Mock(side_effect=AssertionError))
    evals.main([])
    assert '호출 16번' in capsys.readouterr().out
