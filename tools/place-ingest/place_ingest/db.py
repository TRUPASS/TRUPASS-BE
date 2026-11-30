"""places 테이블에 한 도시를 통째로 바꿔 넣는다.

임시 테이블에 COPY → source_id 기준 upsert → 이번에 넣지 않은 그 도시의 행 삭제를 한 트랜잭션으로 한다.
새 릴리스에서 사라진 장소와, 거르는 규칙을 바꿔 이번에 빠진 장소가 함께 지워진다.
도중에 실패하면 이전 데이터가 그대로 남는다.
"""

from collections.abc import Iterable

import psycopg

from .classify import PlaceRow

_FIELDS = (
    "source_id",
    "city_code",
    "name",
    "name_alt",
    "place_group",
    "category",
    "category_path",
    "latitude",
    "longitude",
    "confidence",
    "source_count",
    "website",
    "address",
)
_COLUMN_LIST = ", ".join(_FIELDS)
_UPDATE_LIST = ", ".join(f"{f} = EXCLUDED.{f}" for f in _FIELDS if f != "source_id")


def replace_city(dsn: str, city_code: str, release: str, rows: Iterable[PlaceRow]) -> tuple[int, int]:
    """(넣거나 바꾼 행 수, 지운 행 수)를 돌려준다."""
    with psycopg.connect(dsn) as conn, conn.cursor() as cur:
        # 같은 도시를 동시에 적재하면 서로의 미커밋 행을 못 봐서 두 릴리스가 섞인다.
        # 도시마다 트랜잭션 잠금으로 줄 세운다(커밋·롤백 때 풀림).
        cur.execute("SELECT pg_advisory_xact_lock(hashtext(%s))", (f"places:{city_code}",))
        # CREATE TABLE AS는 제약(NOT NULL, identity)을 가져오지 않아 넣을 칸만 가진 빈 임시 테이블이 된다.
        cur.execute(f"CREATE TEMP TABLE places_load ON COMMIT DROP AS SELECT {_COLUMN_LIST} FROM places WITH NO DATA")
        with cur.copy(f"COPY places_load ({_COLUMN_LIST}) FROM STDIN") as copy:
            for row in rows:
                copy.write_row(tuple(getattr(row, f) for f in _FIELDS))
        cur.execute("SELECT count(*) FROM places_load")
        loaded = cur.fetchone()[0]
        if loaded == 0:
            # 읽은 장소가 0곳이면(범위·릴리스·스키마 문제) 기존 데이터를 지우지 않고 멈춘다. 트랜잭션은 롤백된다.
            raise RuntimeError(f"{city_code}: 넣을 장소가 0곳이라 기존 데이터를 지우지 않고 멈춥니다")
        cur.execute(
            f"""
            INSERT INTO places ({_COLUMN_LIST}, data_release, updated_at)
            SELECT DISTINCT ON (source_id) {_COLUMN_LIST}, %s, now() FROM places_load
            ON CONFLICT (source_id) DO UPDATE SET {_UPDATE_LIST},
                data_release = EXCLUDED.data_release, updated_at = EXCLUDED.updated_at
            """,
            (release,),
        )
        upserted = cur.rowcount
        cur.execute(
            """
            DELETE FROM places p
            WHERE p.city_code = %s
              AND NOT EXISTS (SELECT 1 FROM places_load l WHERE l.source_id = p.source_id)
            """,
            (city_code,),
        )
        deleted = cur.rowcount
    return upserted, deleted
