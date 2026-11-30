from typing import Any

import pytest
from psycopg.conninfo import conninfo_to_dict

from place_ingest.classify import FOOD, SHOPPING, SIGHT, place_group, split_name, to_place_row
from place_ingest.cli import _dsn_from_env


def overture_row(**overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "id": "08f2f0e0-0000-0000-0000-000000000001",
        "names": {"primary": "福岡タワー (Fukuoka Tower)", "common": None, "rules": None},
        "taxonomy": {"primary": "monument", "hierarchy": ["cultural_and_historic", "memorial_site", "monument"]},
        "confidence": 0.77,
        "websites": ["www.fukuokatower.co.jp"],
        "addresses": [{"freeform": "早良区百道浜2-3-26", "locality": "福岡市", "country": "JP"}],
        "sources": [{"dataset": "Foursquare"}, {"dataset": "meta"}, {"dataset": "Overture"}],
        "operating_status": None,
        "bbox": {"xmin": 130.3515, "xmax": 130.3515, "ymin": 33.5933, "ymax": 33.5933},
    }
    row.update(overrides)
    return row


def test_분류_계층으로_묶음을_정한다() -> None:
    assert place_group(["food_and_drink", "restaurant", "asian_restaurant", "ramen_restaurant"]) == FOOD
    assert place_group(["food_and_drink"]) == FOOD
    assert place_group(["cultural_and_historic", "place_of_worship", "shinto_shrine"]) == SIGHT
    assert place_group(["arts_and_entertainment", "museum"]) == SIGHT
    assert place_group(["sports_and_recreation", "park"]) == SIGHT
    assert place_group(["shopping", "department_store"]) == SHOPPING
    assert place_group(["shopping"]) == SHOPPING


def test_여행자에게_쓸모없는_분류는_버린다() -> None:
    assert place_group(["shopping", "convenience_store"]) is None
    assert place_group(["shopping", "vehicle_dealer"]) is None
    assert place_group(["arts_and_entertainment", "gaming_venue"]) is None  # 파친코
    assert place_group(["cultural_and_historic", "religious_organization"]) is None
    assert place_group(["sports_and_recreation", "gym"]) is None
    assert place_group(["health_care", "hospital"]) is None
    assert place_group(["travel_and_transportation", "parking"]) is None
    assert place_group(None) is None
    assert place_group([]) is None


def test_괄호_속_영문_표기를_다른_이름으로_뗀다() -> None:
    assert split_name("福岡タワー (Fukuoka Tower)") == ("福岡タワー", "Fukuoka Tower")
    assert split_name("櫛田神社前駅\uff08Kushida Shrine Sta.\uff09") == ("櫛田神社前駅", "Kushida Shrine Sta.")
    # 괄호 안이 일본어면 이름의 일부로 둔다
    assert split_name("元祖 もつ鍋 (東中州)") == ("元祖 もつ鍋 (東中州)", None)
    assert split_name("一蘭") == ("一蘭", None)


def test_한_행을_places_행으로_바꾼다() -> None:
    row = to_place_row(overture_row(), "FUK", 0.5)

    assert row is not None
    assert row.name == "福岡タワー"
    assert row.name_alt == "Fukuoka Tower"
    assert row.place_group == SIGHT
    assert row.category == "monument"
    assert row.category_path == "cultural_and_historic>memorial_site>monument"
    assert (row.latitude, row.longitude) == (33.5933, 130.3515)
    assert row.source_count == 2  # Overture 자신은 세지 않는다
    assert row.website == "http://www.fukuokatower.co.jp"
    assert row.address == "早良区百道浜2-3-26"


def test_문을_닫았거나_신뢰도가_낮으면_버린다() -> None:
    assert to_place_row(overture_row(operating_status="permanently_closed"), "FUK", 0.5) is None
    assert to_place_row(overture_row(operating_status="temporarily_closed"), "FUK", 0.5) is None
    assert to_place_row(overture_row(confidence=0.3), "FUK", 0.5) is None
    assert to_place_row(overture_row(confidence=None), "FUK", 0.5) is None
    assert to_place_row(overture_row(operating_status="open"), "FUK", 0.5) is not None


def test_동네_놀이터는_명소로_넣지_않는다() -> None:
    playground = {"primary": "playground", "hierarchy": ["sports_and_recreation", "park", "playground"]}

    assert to_place_row(overture_row(taxonomy=playground), "FUK", 0.5) is None


def test_이름이나_좌표가_없으면_버린다() -> None:
    assert to_place_row(overture_row(names={"primary": "  "}), "FUK", 0.5) is None
    assert to_place_row(overture_row(names=None), "FUK", 0.5) is None
    assert to_place_row(overture_row(bbox=None), "FUK", 0.5) is None


def test_출처가_Overture뿐이어도_출처_수는_1이다() -> None:
    row = to_place_row(overture_row(sources=[{"dataset": "Overture"}], websites=None, addresses=None), "FUK", 0.5)

    assert row is not None
    assert row.source_count == 1
    assert row.website is None
    assert row.address is None


def test_DSN은_비밀번호의_공백과_따옴표를_인용한다(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("POSTGRES_PASSWORD", "a b'c\\d")
    monkeypatch.setenv("POSTGRES_HOST", "db")

    parsed = conninfo_to_dict(_dsn_from_env())

    assert parsed["password"] == "a b'c\\d"
    assert parsed["host"] == "db"
