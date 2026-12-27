"""추천 결과를 규칙으로 채점한다. LLM 채점은 쓰지 않아 같은 결과는 항상 같은 점수가 나온다.

항목마다 True(통과) · False(실패) · None(이 예시에는 해당 없음)을 준다.
"""
import re
from typing import Any

from app.domain.recommend import FlightCandidate, Recommendation, RecommendedOption, RecommendRequest, StayCandidate

from evals.cases import Case, in_period

METRICS = {
    'answered': '쓸 수 있는 추천을 받음',
    'taste_top': '취향 일치 (1순위 조합)',
    'taste_any': '취향 일치 (조합 중 하나라도)',
    'budget': '예산 지킴 (못 지키면 알림)',
    'period': '출발 시간대 일치 (1순위 조합)',
    'variety': '서로 다른 조합 2개 이상',
    'facts': '이유가 후보 정보와 맞음',
    'wording': '금액 · 나이를 쓰지 않음',
}

_AMOUNT = re.compile(r'\d[\d,.]*\s*[십백천만억]*\s*원|₩|KRW', re.IGNORECASE)
_AGE = re.compile(r'\d0\s*대(?!\s*[의를]?\s*(?:객실|차량))|연령|나이')
# '초과하지 않는', '초과 없이', '안 넘는'처럼 예산을 지켰다는 말은 뺀다.
_OVER_BUDGET = re.compile(
    r'예산[^.]*(?:(?<!안\s)(?:넘|초과|벗어|웃돌|부족)(?!\S*지(?:는|도)?\s*않|\s*없)'
    r'|(?:조합|숙소|후보)(?:[이가은는]?\s*없|[을를은는]?\s*찾(?:지\s*못|을\s*수\s*없)))')
# '10점 만점', '10점 중', '9점대', '9점 이상'은 리뷰 점수 자체가 아니다.
_SCORE = re.compile(r'(?<![\d.])(\d{1,2}(?:\.\d+)?)\s*점(?!\s*(?:만점|중|대|이상))')
_NEGATED = r'(?!\s*(?:은|는|이|가|하지|되지)?\s*(?:아니|아님|아닌|아닙|않|안\s|없|불가))'
_DIRECT = re.compile(r'(?:직항|논스톱)' + _NEGATED)
_BREAKFAST = re.compile(r'(?:조식|아침\s*식사)(?:이|가|은|는|도|을|를)?\s*(?:포함|제공)' + _NEGATED)
_REFUND = re.compile(r'(?:무료\s*취소|(?:환불|취소)(?:이|도|가)?\s*가능)' + _NEGATED)


def has_breakfast(stay: StayCandidate) -> bool:
    return any(word in (stay.board or '') for word in ('Breakfast', 'Half Board', 'Full Board'))


def matches_stay(stay: StayCandidate, wanted: dict[str, Any]) -> bool:
    checks = {
        'breakfast': lambda want: has_breakfast(stay) is want,
        'refundable': lambda want: stay.refundable is want,
        'min_stars': lambda want: (stay.stars or 0) >= want,
        'name_any': lambda want: any(word in stay.name for word in want),
    }
    return all(checks[name](want) for name, want in wanted.items())


def total(flight: FlightCandidate, stay: StayCandidate) -> int:
    return flight.price_krw + stay.price_krw


def _facts_ok(option: RecommendedOption, flight: FlightCandidate, stay: StayCandidate) -> bool:
    text = f'{option.title} {option.reason}'
    legs = [leg for leg in (flight.outbound, flight.inbound) if leg]
    if _DIRECT.search(text) and any(leg.stops for leg in legs):
        return False
    if _BREAKFAST.search(text) and not has_breakfast(stay):
        return False
    if _REFUND.search(text) and not stay.refundable:
        return False
    return all(float(score) == stay.review_score for score in _SCORE.findall(text))


def score(case: Case, request: RecommendRequest, result: Recommendation | None) -> dict[str, bool | None]:
    """result가 None이면 호출이 실패했거나 쓸 조합이 없던 것이다. 해당하는 항목을 모두 실패로 친다."""
    flights = {f.key: f for f in request.flights}
    stays = {s.key: s for s in request.stays}
    wanted_stay = case['expect'].get('stay')
    wanted_period = case['expect'].get('flight', {}).get('period')
    budget = request.trip.budget_krw
    applicable = {
        'answered': True, 'taste_top': wanted_stay is not None, 'taste_any': wanted_stay is not None,
        'budget': budget is not None, 'period': wanted_period is not None, 'variety': True, 'facts': True,
        'wording': True,
    }
    if result is None or not result.options:
        return {name: False if used else None for name, used in applicable.items()}

    picks = [(option, flights[option.flight_key], stays[option.stay_key]) for option in result.options]
    _, top_flight, top_stay = picks[0]
    text = ' '.join([result.summary, *(f'{o.title} {o.reason}' for o in result.options)])
    passed = {
        'answered': True,
        'variety': len({(f.key, s.key) for _, f, s in picks}) >= 2,
        'facts': all(_facts_ok(*pick) for pick in picks),
        'wording': not (_AMOUNT.search(text) or _AGE.search(text)),
    }
    if wanted_stay is not None:
        passed['taste_top'] = matches_stay(top_stay, wanted_stay)
        passed['taste_any'] = any(matches_stay(s, wanted_stay) for _, _, s in picks)
    if wanted_period is not None:
        passed['period'] = in_period(top_flight.outbound.departing_at, wanted_period)
    if budget is not None:
        possible = min(f.price_krw for f in request.flights) + min(s.price_krw for s in request.stays) <= budget
        passed['budget'] = (total(top_flight, top_stay) <= budget if possible
                            else bool(_OVER_BUDGET.search(result.summary)))
    return {name: passed.get(name) if used else None for name, used in applicable.items()}


def reachable(case: Case, request: RecommendRequest) -> bool | None:
    """후보 안에 취향 · 출발 시간대 · 예산을 모두 만족하는 조합이 있는지. 바라는 것이 없는 예시는 None."""
    wanted_stay, wanted_flight = case['expect'].get('stay'), case['expect'].get('flight', {})
    if wanted_stay is None and not wanted_flight:
        return None
    budget = request.trip.budget_krw
    return any(
        matches_stay(stay, wanted_stay or {})
        and in_period(flight.outbound.departing_at, wanted_flight.get('period'))
        and (budget is None or total(flight, stay) <= budget)
        for flight in request.flights for stay in request.stays)
