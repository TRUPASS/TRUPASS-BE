import re
from pathlib import Path

import pytest

from place_ingest.cities import CITIES

# core의 지원 도시 목록. 적재 도시 코드는 여기 있는 IATA 도시 코드와 같아야 core가 찾는다.
CITY_CATALOG = (
    Path(__file__).resolve().parents[3] / "core/src/main/java/com/trupass/core/domain/search/service/CityCatalog.java"
)
CATALOG_CITY = re.compile(r'new City\(\s*"([A-Z]{3})",\s*"[^"]+",\s*"[^"]+",\s*"[A-Z]{2}",\s*([\d.]+),\s*([\d.]+)\)')

# 출발 도시로만 쓰는 국내 도시. 장소 추천 대상이 아니라 적재하지 않는다.
DEPARTURE_ONLY = {"SEL", "PUS"}


def catalog_centers() -> dict[str, tuple[float, float]]:
    found = CATALOG_CITY.findall(CITY_CATALOG.read_text(encoding="utf-8"))
    assert found, "CityCatalog에서 도시를 읽지 못했다"
    return {code: (float(lat), float(lng)) for code, lat, lng in found}


def test_도착_도시는_모두_적재_범위가_있다() -> None:
    assert set(CITIES) == set(catalog_centers()) - DEPARTURE_ONLY


@pytest.mark.parametrize("code", sorted(CITIES))
def test_범위는_최소가_최대보다_작고_도심을_담는다(code: str) -> None:
    city = CITIES[code]
    lat, lng = catalog_centers()[code]
    assert city.code == code
    assert -180 <= city.xmin < city.xmax <= 180
    assert -90 <= city.ymin < city.ymax <= 90
    assert city.xmin <= lng <= city.xmax
    assert city.ymin <= lat <= city.ymax
