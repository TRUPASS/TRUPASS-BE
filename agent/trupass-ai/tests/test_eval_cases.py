import pytest

from evals import cases as eval_cases
from evals.cases import CANDIDATE_SETS, build_request, dataset_digest, load_cases
from evals.scoring import in_period, reachable

CASES = load_cases()
IDS = [case['id'] for case in CASES]


def test_there_are_30_distinct_cases():
    assert len(CASES) == 30
    assert len(set(IDS)) == 30


@pytest.mark.parametrize('changed', ['cases.json', 'pools.json', 'cases.py', 'scoring.py'])
def test_digest_changes_with_data_and_scoring_rules(monkeypatch, tmp_path, changed):
    before = dataset_digest()
    for name in ('cases.json', 'pools.json', 'cases.py', 'scoring.py'):
        data = (eval_cases.HERE / name).read_bytes()
        (tmp_path / name).write_bytes(data + b' ' if name == changed else data)
    monkeypatch.setattr(eval_cases, 'HERE', tmp_path)
    assert dataset_digest() != before


@pytest.mark.parametrize('case', CASES, ids=IDS)
def test_wide_candidates_extend_narrow_ones(case):
    # build_request는 agent의 RecommendRequest로 검증하므로 실제 API가 받는 모양이다.
    narrow, wide = (build_request(case, candidates) for candidates in CANDIDATE_SETS)
    assert (len(narrow.flights), len(narrow.stays)) == (3, 3)
    assert (len(wide.flights), len(wide.stays)) == (8, 15)
    assert wide.flights[:3] == narrow.flights and wide.stays[:3] == narrow.stays
    assert narrow.trip == wide.trip


@pytest.mark.parametrize('case', CASES, ids=IDS)
def test_wide_candidates_can_satisfy_every_wish(case):
    assert reachable(case, build_request(case, 'wide')) is not False


@pytest.mark.parametrize('case', CASES, ids=IDS)
def test_every_flight_has_the_same_stay_dates(case):
    # 숙소 요금은 nights박으로 계산하므로 모든 항공이 출발일에 도착하고 귀국일에 떠나야 한다.
    request = build_request(case, 'wide')
    dates = {(f.outbound.arriving_at[:10], f.inbound.departing_at[:10]) for f in request.flights}
    assert dates == {(request.trip.departure_date.isoformat(), request.trip.return_date.isoformat())}


def test_narrow_stays_follow_the_core_rule():
    # 예산 안에서 평점 1·2위와 남은 곳 중 가장 싼 곳
    case = next(case for case in CASES if case['id'] == 'mixed-morning-breakfast-tokyo')
    request = build_request(case, 'narrow')
    everything = build_request(case, 'wide').stays
    left = case['budget_krw'] - request.flights[0].price_krw
    within = [stay for stay in everything if stay.price_krw <= left]
    best = sorted(within, key=lambda s: (-s.review_score, s.price_krw))[:2]
    cheapest = min((s for s in within if s not in best), key=lambda s: s.price_krw)
    assert [s.name for s in request.stays] == [s.name for s in [*best, cheapest]]
    assert in_period(request.flights[0].outbound.departing_at, 'morning')


def test_korean_carriers_come_before_cheaper_foreign_ones():
    case = next(case for case in CASES if case['id'] == 'breakfast-osaka')
    numbers = [f.outbound.flight_numbers[0] for f in build_request(case, 'narrow').flights]
    assert numbers == ['RS711', '7C1302', 'BX172']


def test_budget_cases_cover_both_possible_and_impossible():
    def cheapest_total(name):
        request = build_request(next(case for case in CASES if case['id'] == name), 'wide')
        return min(f.price_krw for f in request.flights) + min(s.price_krw for s in request.stays)

    budgets = {case['id']: case['budget_krw'] for case in CASES}
    for name in ('budget-tight-osaka', 'budget-tight-bangkok'):
        assert cheapest_total(name) <= budgets[name]
    for name in ('budget-over-tokyo', 'budget-over-danang'):
        assert cheapest_total(name) > budgets[name]
