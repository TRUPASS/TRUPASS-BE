"""적재할 도시와 범위(bbox). 코드는 core의 CityCatalog(IATA 도시 코드)와 같다.

범위는 여행자가 주로 묵는 시내만 잡는다. 넓히면 행 수가 크게 늘어난다(도쿄 23구 기준 수십만 곳).
"""

from dataclasses import dataclass


@dataclass(frozen=True)
class City:
    code: str
    name_ko: str
    # 경도 최소, 위도 최소, 경도 최대, 위도 최대 (WGS84)
    xmin: float
    ymin: float
    xmax: float
    ymax: float


CITIES: dict[str, City] = {
    city.code: city
    for city in (
        # 23구 대부분(신주쿠·시부야·우에노·아사쿠사·긴자·오다이바)
        City("TYO", "도쿄", 139.56, 35.52, 139.92, 35.82),
        # 오사카시(우메다·난바·신사이바시·텐노지·오사카성)
        City("OSA", "오사카", 135.40, 34.58, 135.60, 34.78),
        # 후쿠오카시 중심(하카타·텐진·나카스·오호리 공원·모모치)
        City("FUK", "후쿠오카", 130.30, 33.53, 130.50, 33.66),
        # 다낭 시내·미케 해변·호이안 구시가지
        City("DAD", "다낭", 108.15, 15.85, 108.35, 16.13),
    )
}
