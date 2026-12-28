"""예시 요청과 후보 데이터를 agent가 받는 추천 요청으로 바꾼다.

같은 예시를 후보만 바꿔 두 번 만든다.
- narrow: 예전에 core가 넘기던 만큼(항공 3개, 숙소 3곳). core ResultRanker의 순위 규칙을 간단히 옮겼다.
- wide: 지금 core가 넘기는 만큼(항공 최대 8개, 숙소 최대 15곳). narrow의 후보가 앞에 오고 나머지가 뒤에 붙는다.
  core는 추천 · 더보기 10곳에 취향에 맞는 곳만 최대 5곳 더하지만, 여기서는 도시마다 숙소가 15곳뿐이라 모두 넘긴다.
"""
import hashlib
import json
from datetime import date, datetime, timedelta
from pathlib import Path
from statistics import median
from typing import Any, Literal

from app.domain.recommend import RecommendRequest

HERE = Path(__file__).parent
CandidateSet = Literal['narrow', 'wide']
CANDIDATE_SETS: tuple[CandidateSet, ...] = ('narrow', 'wide')
# (항공, 숙소) 최대 개수
LIMITS: dict[CandidateSet, tuple[int, int]] = {'narrow': (3, 3), 'wide': (8, 15)}
# core DeparturePeriod와 같은 뜻의 시간대. [시작, 끝)
PERIOD_HOURS = {'morning': (6, 12), 'afternoon': (12, 18), 'evening': (18, 24)}
KOREA_UTC_OFFSET = 9
# core ResultRanker.KOREAN_CARRIERS와 같은 목록
KOREAN_CARRIERS = {'KE', 'OZ', '7C', 'LJ', 'TW', 'BX', 'RS', 'ZE', 'YP', 'RF', 'WE'}

Case = dict[str, Any]


def load_cases() -> list[Case]:
    return json.loads((HERE / 'cases.json').read_text(encoding='utf-8'))


def load_pools() -> dict[str, Any]:
    return json.loads((HERE / 'pools.json').read_text(encoding='utf-8'))


def dataset_digest() -> str:
    """결과끼리 비교할 때 같은 예시와 채점 규칙으로 쟀는지 확인하는 값."""
    names = ('cases.json', 'pools.json', 'cases.py', 'scoring.py')
    data = b''.join((HERE / name).read_bytes() for name in names)
    return hashlib.sha256(data).hexdigest()[:12]


def in_period(departing_at: str, period: str | None) -> bool:
    if period is None:
        return True
    start, end = PERIOD_HOURS[period]
    return start <= datetime.fromisoformat(departing_at).hour < end


def _leg(origin: str, to: str, day: date, clock: str, minutes: int, offset_hours: int, stops: int,
         number: str) -> dict[str, Any]:
    departing = datetime.fromisoformat(f'{day}T{clock}')
    arriving = departing + timedelta(minutes=minutes, hours=offset_hours)
    return {'from': origin, 'to': to, 'departing_at': departing.strftime('%Y-%m-%dT%H:%M'),
            'arriving_at': arriving.strftime('%Y-%m-%dT%H:%M'), 'duration_minutes': minutes, 'stops': stops,
            'flight_numbers': [number]}


def _foreign_legs(flight: dict[str, Any]) -> int:
    """외국 항공사가 운항하는 구간 수. 가상 항공편은 편명 앞 두 글자가 운항사다."""
    return sum(number[:2] not in KOREAN_CARRIERS
               for leg in (flight['outbound'], flight['inbound']) for number in leg['flight_numbers'])


def _flights(case: Case, pools: dict[str, Any], city: dict[str, Any]) -> list[dict[str, Any]]:
    out_day = date.fromisoformat(case['departure_date'])
    back_day = out_day + timedelta(days=case['nights'])
    shift = city['utc_offset'] - KOREA_UTC_OFFSET
    flights = []
    for row in city['flights']:
        f = dict(zip(pools['flight_columns'], row, strict=True))
        flights.append({
            'carrier': f['carrier'], 'price_krw': f['price'] * case['travelers'],
            'outbound': _leg('ICN', city['airport'], out_day, f['outbound_at'], f['outbound_minutes'], shift,
                             f['stops'], f['outbound_no']),
            'inbound': _leg(city['airport'], 'ICN', back_day, f['inbound_at'], f['inbound_minutes'], -shift,
                            f['stops'], f['inbound_no']),
        })
    period, budget = case['trip'].get('departure_period'), case['budget_krw']
    # core처럼 원하는 시간대 → 예산 안 → 경유 적은 순 → 외국 항공사 구간 적은 순 → 싼 순. 항공사 번갈아 놓기는 항공사가 모두 달라 필요 없다.
    return sorted(flights, key=lambda f: (not in_period(f['outbound']['departing_at'], period),
                                          budget is not None and f['price_krw'] > budget,
                                          f['outbound']['stops'], _foreign_legs(f), f['price_krw']))


def _stays(case: Case, pools: dict[str, Any], city: dict[str, Any], flight_price: int) -> list[dict[str, Any]]:
    rooms = (case['travelers'] + 1) // 2
    stays = [dict(zip(pools['stay_columns'], row, strict=True)) for row in city['stays']]
    stays = [{**{k: v for k, v in s.items() if k != 'price'}, 'price_krw': s['price'] * rooms * case['nights']}
             for s in stays]
    limit = (2 * median(s['price_krw'] for s in stays) if case['budget_krw'] is None
             else case['budget_krw'] - flight_price)
    preferred = [s for s in stays if s['price_krw'] <= limit] or stays

    def by_price(s):
        return s['price_krw']

    def by_rating(s):
        return -s['review_score'], s['price_krw']

    # core처럼 추천은 평점 1·2위와 남은 곳 중 가장 싼 곳, 모자라면 나머지에서 싼 순. 더보기는 평점 순 → 싼 순.
    top = sorted(preferred, key=by_rating)[:2]
    top += sorted((s for s in preferred if s not in top), key=by_price)[:1]
    rest = sorted((s for s in stays if s not in preferred), key=by_price)
    top += rest[:3 - len(top)]
    more = sorted((s for s in preferred if s not in top), key=by_rating) + [s for s in rest if s not in top]
    return top + more


def build_request(case: Case, candidates: CandidateSet, pools: dict[str, Any] | None = None) -> RecommendRequest:
    pools = pools or load_pools()
    city = pools['cities'][case['city']]
    max_flights, max_stays = LIMITS[candidates]
    flights = _flights(case, pools, city)
    stays = _stays(case, pools, city, flights[0]['price_krw'])
    departure = date.fromisoformat(case['departure_date'])
    return RecommendRequest.model_validate({
        'trip': {'origin': '서울(SEL)', 'destination': city['destination'], 'departure_date': case['departure_date'],
                 'return_date': (departure + timedelta(days=case['nights'])).isoformat(), 'nights': case['nights'],
                 'travelers': case['travelers'], 'budget_krw': case['budget_krw'], **case['trip']},
        'flights': [{'key': f'F{i}', **f} for i, f in enumerate(flights[:max_flights], start=1)],
        'stays': [{'key': f'S{i}', **s} for i, s in enumerate(stays[:max_stays], start=1)],
        'max_options': 3,
    })
