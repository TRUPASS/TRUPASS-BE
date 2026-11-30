"""place-ingest --city FUK [--release 2026-11-18.0] [--dsn postgresql://...] [--dry-run]

DSN을 주지 않으면 레포 .env와 같은 이름의 환경 변수(POSTGRES_HOST, POSTGRES_PORT, POSTGRES_DB, POSTGRES_USER,
POSTGRES_PASSWORD)로 만든다. --dry-run은 DB에 쓰지 않고 묶음별 개수와 예시만 보여 준다.
"""

import argparse
import collections
import os
import sys
import time
from collections.abc import Iterator

from psycopg.conninfo import make_conninfo

from .cities import CITIES, City
from .classify import PlaceRow, to_place_row
from .overture import latest_release, read_places


def _dsn_from_env() -> str:
    host = os.environ.get("POSTGRES_HOST", "localhost")
    port = os.environ.get("POSTGRES_PORT", "5432")
    db = os.environ.get("POSTGRES_DB", "trupass")
    user = os.environ.get("POSTGRES_USER", "trupass")
    password = os.environ.get("POSTGRES_PASSWORD", "")
    # 비밀번호에 공백·따옴표·백슬래시가 있어도 그대로 전달되게 인용한다.
    return make_conninfo(host=host, port=port, dbname=db, user=user, password=password)


def _rows(city: City, release: str, min_confidence: float, stats: collections.Counter[str]) -> Iterator[PlaceRow]:
    for raw in read_places(city, release):
        stats["read"] += 1
        row = to_place_row(raw, city.code, min_confidence)
        if row is None:
            stats["skipped"] += 1
            continue
        stats[row.place_group] += 1
        yield row


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="place-ingest", description=__doc__)
    parser.add_argument("--city", required=True, choices=sorted(CITIES), action="append", help="여러 번 줄 수 있다")
    parser.add_argument("--release", help="Overture 릴리스(기본: 가장 최근)")
    parser.add_argument("--dsn", help="PostgreSQL 연결 문자열(기본: POSTGRES_* 환경 변수)")
    parser.add_argument("--min-confidence", type=float, default=0.5, help="이보다 낮은 신뢰도는 버린다(기본 0.5)")
    parser.add_argument("--dry-run", action="store_true", help="DB에 쓰지 않고 개수와 예시만 출력")
    args = parser.parse_args(argv)

    release = args.release or latest_release()
    for code in args.city:
        city = CITIES[code]
        stats: collections.Counter[str] = collections.Counter()
        started = time.monotonic()
        if args.dry_run:
            samples: dict[str, list[str]] = collections.defaultdict(list)
            for row in _rows(city, release, args.min_confidence, stats):
                if len(samples[row.place_group]) < 5:
                    samples[row.place_group].append(f"{row.name} ({row.category}, {row.confidence})")
            for group, names in samples.items():
                print(f"  {group} 예시: {' / '.join(names)}")
            written = "dry-run"
        else:
            from .db import replace_city

            upserted, deleted = replace_city(
                args.dsn or _dsn_from_env(), city.code, release, _rows(city, release, args.min_confidence, stats)
            )
            written = f"upsert {upserted}, delete {deleted}"
        elapsed = time.monotonic() - started
        print(
            f"{city.code}({city.name_ko}) release={release} 읽음 {stats['read']} 버림 {stats['skipped']} "
            f"명소 {stats['SIGHT']} 음식점 {stats['FOOD']} 쇼핑 {stats['SHOPPING']} → {written} ({elapsed:.1f}s)"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
