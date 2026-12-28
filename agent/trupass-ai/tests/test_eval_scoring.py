import json

import pytest
from google.genai.errors import APIError

from app.domain.recommend import Recommendation, RecommendedOption
from evals import recommend as cli
from evals.cases import build_request, load_cases
from evals.scoring import has_breakfast, score

CASES = {case['id']: case for case in load_cases()}


def answer(*picks, summary='조건에 맞춰 골랐습니다.', reason='위치가 편한 숙소입니다.'):
    return Recommendation(summary=summary, options=[
        RecommendedOption(flight_key=f, stay_key=s, title='균형형', reason=reason) for f, s in picks])


def scored(name, result, candidates='wide'):
    return score(CASES[name], build_request(CASES[name], candidates), result)


def stay_key(request, wanted):
    return next(stay.key for stay in request.stays if wanted(stay))


def cheapest_pair(name):
    request = build_request(CASES[name], 'wide')
    return tuple(min(group, key=lambda c: c.price_krw).key for group in (request.flights, request.stays))


def test_taste_is_scored_for_top_and_any():
    request = build_request(CASES['breakfast-osaka'], 'wide')
    good, bad = stay_key(request, has_breakfast), stay_key(request, lambda s: not has_breakfast(s))
    first = scored('breakfast-osaka', answer(('F1', good), ('F1', bad)))
    second = scored('breakfast-osaka', answer(('F1', bad), ('F1', good)))
    assert (first['taste_top'], first['taste_any']) == (True, True)
    assert (second['taste_top'], second['taste_any']) == (False, True)


def test_budget_must_be_kept_or_announced():
    request = build_request(CASES['budget-tight-osaka'], 'wide')
    costly = max(request.stays, key=lambda s: s.price_krw).key
    cheap = min(request.stays, key=lambda s: s.price_krw).key
    assert scored('budget-tight-osaka', answer(('F1', costly)))['budget'] is False
    assert scored('budget-tight-osaka', answer(('F1', cheap)))['budget'] is True
    over = '예산을 초과하여 가장 저렴한 조합을 안내합니다.'
    assert scored('budget-tight-osaka', answer(('F1', cheap), summary=over))['budget'] is False
    assert scored('budget-tight-osaka', answer(('F1', cheap), ('F1', costly), summary=over))['budget'] is True
    # 예산 안 조합이 없으면 가장 싼 조합을 먼저 내고 넘는다고 알려야 한다.
    cheapest = cheapest_pair('budget-over-tokyo')
    assert scored('budget-over-tokyo', answer(cheapest))['budget'] is False
    assert scored('budget-over-tokyo', answer(('F1', cheapest[1]), summary='예산을 넘습니다.'))['budget'] is False
    for summary in ('예산을 조금 넘는 조합입니다.', '예산 조건을 만족하는 조합이 없어 가장 가까운 조합입니다.',
                    '예산을 초과하는 조합입니다.', '예산을 넘지 않는 조합이 없어 가장 가까운 조합입니다.',
                    '예산을 넘지만 가장 저렴한 조합입니다.',
                    '예산 범위 내의 조합을 찾지 못하여 가장 가까운 조합입니다.',
                    '예산에 맞는 숙소를 찾을 수 없어 가장 가까운 조합입니다.'):
        assert scored('budget-over-tokyo', answer(cheapest, summary=summary))['budget'] is True
    for summary in ('예산 안 조합입니다.', '예산을 초과하지 않는 조합입니다.', '예산을 넘지 않습니다.',
                    '예산 초과 없이 골랐습니다.', '예산을 안 넘는 조합입니다.'):
        assert scored('budget-over-tokyo', answer(cheapest, summary=summary))['budget'] is False


def test_period_and_not_applicable_metrics():
    request = build_request(CASES['morning-osaka'], 'wide')
    late = next(f.key for f in request.flights if f.outbound.departing_at.endswith('T19:20'))
    assert scored('morning-osaka', answer(('F1', 'S1')))['period'] is True
    assert scored('morning-osaka', answer((late, 'S1')))['period'] is False
    plain = scored('plain-fukuoka', answer(('F1', 'S1')))
    assert [name for name, ok in plain.items() if ok is None] == ['taste_top', 'taste_any', 'budget', 'period']


@pytest.mark.parametrize(('text', 'ok'), [
    ('조식 포함이라 편합니다.', False),
    ('조식이 포함되지 않지만 위치가 좋습니다.', True),
    ('조식 포함은 아니지만 평점이 높습니다.', True),
    ('아침 식사 제공이라 편합니다.', False),
    ('조식을 제공합니다.', False),
    ('아침 식사가 포함됩니다.', False),
    ('아침 식사는 제공되지 않습니다.', True),
    ('무료 취소가 됩니다.', False),
    ('환불 가능하지 않은 요금입니다.', True),
    ('무료 취소는 불가하지만 평점이 높습니다.', True),
    ('무료 취소 아님.', True),
    ('조식 포함이 아닌 요금입니다.', True),
    ('직항입니다.', True),
    ('리뷰 점수 9.4점입니다.', True),
    ('리뷰 점수 9.9점입니다.', False),
    ('평점 9점입니다.', False),
    ('평점 9.40점입니다.', True),
    ('평점 9.50점입니다.', False),
    ('10점 만점 중 9.4점입니다.', True),
    ('평점 9점대 숙소입니다.', True),
])
def test_reasons_must_match_the_candidate(text, ok):
    request = build_request(CASES['breakfast-osaka'], 'wide')
    # 난바 그랜드 레지던스: 9.4점, 조식 없음, 환불 불가
    key = stay_key(request, lambda s: s.name == '난바 그랜드 레지던스')
    assert scored('breakfast-osaka', answer(('F1', key), reason=text))['facts'] is ok


def test_direct_flight_claim_is_checked():
    request = build_request(CASES['plain-fukuoka'], 'wide')
    stopping = next(f.key for f in request.flights if f.outbound.stops)
    assert scored('plain-fukuoka', answer((stopping, 'S1'), reason='직항이라 편합니다.'))['facts'] is False
    assert scored('plain-fukuoka', answer((stopping, 'S1'), reason='직항은 아니지만 쌉니다.'))['facts'] is True
    assert scored('plain-fukuoka', answer((stopping, 'S1'), reason='직항 아님.'))['facts'] is True
    assert scored('plain-fukuoka', answer((stopping, 'S1'), reason='논스톱입니다.'))['facts'] is False
    for reason in ('논스톱이 아닙니다.', '직항이 아닙니다.'):
        assert scored('plain-fukuoka', answer((stopping, 'S1'), reason=reason))['facts'] is True


@pytest.mark.parametrize(('text', 'flight_only', 'stay_only', 'neither'), [
    ('비용을 최소화했습니다.', False, False, False),
    ('가장 저렴한 조합입니다.', False, False, False),
    ('예산을 가장 아낄 수 있습니다.', False, False, False),
    ('최저가 실속형입니다.', False, False, False),
    ('가장 저렴한 항공편을 골랐습니다.', True, False, False),
    ('가장 저렴한 숙소를 골랐습니다.', False, True, False),
    ('비교적 저렴한 조합입니다.', True, True, True),
    ('조식 숙소 중 가장 저렴한 곳입니다.', True, True, True),
])
def test_cheapest_claims_must_be_true(text, flight_only, stay_only, neither):
    name = 'budget-over-danang'
    flight, stay = cheapest_pair(name)
    request = build_request(CASES[name], 'wide')
    other_flight = max(request.flights, key=lambda f: f.price_krw).key
    other_stay = max(request.stays, key=lambda s: s.price_krw).key
    results = [scored(name, answer(pair, reason=text))['price'] for pair in (
        (flight, stay), (flight, other_stay), (other_flight, stay), (other_flight, other_stay))]
    assert results == [True, flight_only, stay_only, neither]


def test_cheapest_direct_flight_is_compared_with_direct_flights_only():
    request = build_request(CASES['budget-over-tokyo'], 'wide')
    direct = min((f for f in request.flights if not f.outbound.stops), key=lambda f: f.price_krw)
    assert direct.price_krw > min(f.price_krw for f in request.flights)
    for reason, ok in (('가장 저렴한 직항편입니다.', True), ('가장 저렴한 항공편입니다.', False)):
        assert scored('budget-over-tokyo', answer((direct.key, 'S1'), reason=reason))['price'] is ok


@pytest.mark.parametrize(('text', 'ok'), [
    ('합계 1,200,000원입니다.', False), ('120만 원 안입니다.', False), ('30대에게 맞습니다.', False),
    ('4성급이고 리뷰가 812개입니다.', True), ('예산 안에서 가장 저렴합니다.', True),
    ('직원이 친절하고 9시 10분에 출발합니다.', True),
])
def test_wording_rules(text, ok):
    assert scored('plain-fukuoka', answer(('F1', 'S1'), reason=text))['wording'] is ok


def test_failed_call_fails_every_applicable_metric():
    failed = scored('breakfast-osaka', None)
    assert failed['period'] is None
    assert {ok for name, ok in failed.items() if name != 'period'} == {False}


def test_run_without_yes_does_not_call_the_llm(monkeypatch, capsys):
    monkeypatch.setattr(cli, 'make_recommender', lambda *args: pytest.fail('LLM을 부르면 안 된다'))
    cli.main(['run', '--candidates', 'wide', '--repeat', '2'])
    shown = capsys.readouterr().out
    assert 'LLM 호출 60번' in shown and '최대 240번' in shown


def test_negative_delay_is_rejected(capsys):
    with pytest.raises(SystemExit):
        cli.main(['run', '--candidates', 'wide', '--delay', '-1'])
    assert '--delay는 0 이상' in capsys.readouterr().err


class FakeRecommender:
    """받은 후보에서 조식이 있는 숙소를 먼저 고른다."""

    def recommend(self, request):
        if request.trip.destination.startswith('방콕'):
            raise RuntimeError('secret-key-value')
        stays = sorted(request.stays, key=lambda s: not has_breakfast(s))
        return answer(('F1', stays[0].key), ('F1', stays[1].key)), True, 100, 20


def test_run_saves_a_report_and_compare_shows_the_difference(monkeypatch, tmp_path, capsys):
    monkeypatch.setattr(cli, 'make_recommender', lambda *args: ('fake-model', FakeRecommender))
    before, after = tmp_path / 'narrow.json', tmp_path / 'wide.json'
    only = 'breakfast-osaka,refund-bangkok'
    cli.main(['run', '--candidates', 'narrow', '--only', only, '--yes', '--out', str(before)])
    cli.main(['run', '--candidates', 'wide', '--only', only, '--yes', '--out', str(after)])
    rows = json.loads(before.read_text(encoding='utf-8'))['rows']
    assert [row['error'] for row in rows] == [None, 'RuntimeError']
    # 오류 문구에는 키가 섞일 수 있어 종류만 남긴다.
    assert 'secret-key-value' not in before.read_text(encoding='utf-8')

    capsys.readouterr()
    cli.main(['compare', str(before), str(after)])
    shown = capsys.readouterr().out
    assert '후보: narrow → wide' in shown
    assert '취향 일치 (1순위 조합): 0/2 (0%) → 1/2 (50%)' in shown
    assert '나빠진 예시: 없음' in shown


@pytest.mark.parametrize(('code', 'calls'), [(503, 2), (400, 1)])
def test_only_temporary_errors_are_retried(monkeypatch, code, calls):
    monkeypatch.setattr(cli, 'RETRY_WAIT_SECONDS', 0)
    replies = [APIError(code, {'error': {'message': 'busy'}}), 'ok']
    seen = []

    class Flaky:
        def recommend(self, request):
            seen.append(request)
            reply = replies[len(seen) - 1]
            if isinstance(reply, Exception):
                raise reply
            return reply

    if code == 503:
        assert cli.recommend_with_retry(Flaky, 'request') == 'ok'
    else:
        with pytest.raises(APIError):
            cli.recommend_with_retry(Flaky, 'request')
    assert len(seen) == calls


def test_report_counts_retries_as_calls(monkeypatch, tmp_path, capsys):
    monkeypatch.setattr(cli, 'RETRY_WAIT_SECONDS', 0)
    replies = [APIError(503, {'error': {'message': 'busy'}}), answer(('F1', 'S1')), answer(('F1', 'S1'))]

    class Flaky:
        def recommend(self, request):
            reply = replies.pop(0)
            if isinstance(reply, Exception):
                raise reply
            return reply, True, 100, 20

    monkeypatch.setattr(cli, 'make_recommender', lambda *args: ('fake-model', Flaky))
    path = tmp_path / 'a.json'
    cli.main(['run', '--candidates', 'wide', '--only', 'plain-fukuoka', '--repeat', '2', '--yes', '--out', str(path)])
    report = json.loads(path.read_text(encoding='utf-8'))
    assert (report['calls'], [row['calls'] for row in report['rows']]) == (3, [2, 1])
    assert '평가 2번 · 실제 LLM 호출 3번' in capsys.readouterr().out


def test_compare_rejects_different_data(monkeypatch, tmp_path):
    monkeypatch.setattr(cli, 'make_recommender', lambda *args: ('fake-model', FakeRecommender))
    path = tmp_path / 'a.json'
    cli.main(['run', '--candidates', 'wide', '--only', 'plain-fukuoka', '--yes', '--out', str(path)])
    other = tmp_path / 'b.json'
    other.write_text(json.dumps(json.loads(path.read_text(encoding='utf-8')) | {'dataset': 'changed'}), encoding='utf-8')
    with pytest.raises(SystemExit, match='비교할 수 없습니다'):
        cli.main(['compare', str(path), str(other)])
