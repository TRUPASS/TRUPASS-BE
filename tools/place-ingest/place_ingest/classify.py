"""Overture 장소 한 행을 places 테이블 한 행으로 바꾼다. 여행자에게 쓸모없는 분류(병원·주차장·편의점 등)는 버린다.

Overture 분류는 taxonomy.hierarchy(예: ["food_and_drink", "restaurant", "asian_restaurant", "ramen_restaurant"])로 본다.
첫 칸으로 묶음을 정하고, 둘째 칸으로 잡음을 거른다.
"""

import re
from dataclasses import dataclass
from typing import Any

SIGHT = "SIGHT"
FOOD = "FOOD"
SHOPPING = "SHOPPING"

# 명소로 보는 첫 칸. 둘째 칸이 아래 제외 목록에 있으면 버린다.
_SIGHT_TOP = {"arts_and_entertainment", "cultural_and_historic", "geographic_entities"}
_SIGHT_EXCLUDED = {
    "gaming_venue",  # 파친코·게임장
    "spiritual_advising",  # 점술
    "social_club",
    "ticket_office_or_booth",
    "nightlife_venue",
    "movie_theater",
    "arts_and_crafts_space",  # 공방·교실
    "religious_organization",  # 종교 단체 사무소(신사·절 자체는 place_of_worship)
}
# 스포츠·레저 중 명소로 볼 것
_SIGHT_RECREATION = {"park", "recreational_trail_or_path"}

# 쇼핑은 여행자가 찾아가는 곳만 남긴다(편의점·자동차 판매점·대형 창고형 매장 제외).
_SHOPPING_KEPT = {
    "shopping_mall",
    "department_store",
    "market",
    "fashion_and_apparel_store",
    "specialty_store",
    "second_hand_store",
    "discount_store",
}

# 묶음은 맞아도 여행지로 보기 어려운 세부 분류(동네 놀이터, 노래방, 생활용품·자동차 부품 가게 등)
_EXCLUDED_CATEGORIES = {
    "playground",
    "dog_park",
    "karaoke_venue",
    "internet_cafe",
    "auto_parts_store",
    "building_supply_store",
    "home_improvement_store",
    "hardware_store",
    "hardware_home_and_garden_store",
    "mattress_store",
    "office_supply_store",
    "framing_store",
    "pawn_shop",
    "mobile_phone_store",
    "appliance_store",
    "furniture_store",
    "pet_store",
    "aquatic_pet_store",
    "nursery_and_gardening_store",
    "smoke_and_vape_store",
}

_CLOSED = {"permanently_closed", "temporarily_closed"}
# "福岡タワー (Fukuoka Tower)": 괄호 안이 영문뿐이면 다른 표기로 떼어 둔다. 전각 괄호(U+FF08, U+FF09)도 본다.
_ALT_NAME = re.compile(r"^(?P<main>.+?)\s*[(\uff08](?P<alt>[\x20-\x7e]+)[)\uff09]\s*$")
_MAX_NAME = 300
_MAX_ADDRESS = 300
_MAX_WEBSITE = 500


@dataclass(frozen=True)
class PlaceRow:
    source_id: str
    city_code: str
    name: str
    name_alt: str | None
    place_group: str
    category: str | None
    category_path: str | None
    latitude: float
    longitude: float
    confidence: float
    source_count: int
    website: str | None
    address: str | None


def place_group(hierarchy: list[str] | None) -> str | None:
    """분류 계층으로 묶음을 정한다. 여행자에게 쓸모없는 분류면 None."""
    if not hierarchy:
        return None
    top = hierarchy[0]
    second = hierarchy[1] if len(hierarchy) > 1 else None
    if top == "food_and_drink":
        return FOOD
    if top == "shopping":
        return SHOPPING if second is None or second in _SHOPPING_KEPT else None
    if top in _SIGHT_TOP:
        return None if second in _SIGHT_EXCLUDED else SIGHT
    if top == "sports_and_recreation" and second in _SIGHT_RECREATION:
        return SIGHT
    return None


def split_name(primary: str) -> tuple[str, str | None]:
    """대표 이름에서 괄호 속 영문 표기를 떼어 낸다."""
    match = _ALT_NAME.match(primary)
    if not match:
        return primary.strip(), None
    return match.group("main").strip(), match.group("alt").strip()


def _website(websites: list[str] | None) -> str | None:
    if not websites:
        return None
    url = websites[0].strip()
    if not url:
        return None
    if not re.match(r"^https?://", url, re.IGNORECASE):
        url = "http://" + url
    return url[:_MAX_WEBSITE]


def _address(addresses: list[dict[str, Any]] | None) -> str | None:
    if not addresses:
        return None
    freeform = (addresses[0] or {}).get("freeform")
    return freeform.strip()[:_MAX_ADDRESS] if freeform else None


def _source_count(sources: list[dict[str, Any]] | None) -> int:
    # 모든 행에 Overture 자신이 출처로 들어 있어서 뺀다.
    datasets = {s.get("dataset") for s in sources or [] if s.get("dataset") and s.get("dataset") != "Overture"}
    return max(len(datasets), 1)


def to_place_row(row: dict[str, Any], city_code: str, min_confidence: float) -> PlaceRow | None:
    """Overture 한 행 → places 한 행. 거를 행이면 None."""
    if row.get("operating_status") in _CLOSED:
        return None
    confidence = row.get("confidence") or 0.0
    if confidence < min_confidence:
        return None
    taxonomy = row.get("taxonomy") or {}
    hierarchy = taxonomy.get("hierarchy")
    group = place_group(hierarchy)
    if group is None or taxonomy.get("primary") in _EXCLUDED_CATEGORIES:
        return None
    names = row.get("names") or {}
    primary = (names.get("primary") or "").strip()
    bbox = row.get("bbox") or {}
    if not primary or bbox.get("xmin") is None or bbox.get("ymin") is None:
        return None
    name, name_alt = split_name(primary)
    return PlaceRow(
        source_id=row["id"],
        city_code=city_code,
        name=name[:_MAX_NAME],
        name_alt=name_alt[:_MAX_NAME] if name_alt else None,
        place_group=group,
        category=taxonomy.get("primary"),
        category_path=">".join(hierarchy)[:300] if hierarchy else None,
        # 장소는 점이라 bbox의 xmin==xmax, ymin==ymax다.
        latitude=float(bbox["ymin"]),
        longitude=float(bbox["xmin"]),
        confidence=round(float(confidence), 4),
        source_count=_source_count(row.get("sources")),
        website=_website(row.get("websites")),
        address=_address(row.get("addresses")),
    )
