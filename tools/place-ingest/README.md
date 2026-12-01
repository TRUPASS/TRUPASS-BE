# place-ingest

장소 추천의 뼈대 데이터인 [Overture Maps Places](https://docs.overturemaps.org/guides/places/)를 도시 범위로 내려받아 core의 `places` 테이블(V8)에 넣는다.
API 키나 가입이 필요 없다(공개 S3를 익명으로 읽는다).

| 도시 코드 | 범위 |
| --- | --- |
| `TYO` | 도쿄 23구 대부분 |
| `OSA` | 오사카시 |
| `FUK` | 후쿠오카시 중심 |
| `DAD` | 다낭 시내·미케 해변·호이안 구시가지 |
| `CJU` | 제주도 전역 |
| `SPK` | 삿포로 시내 중심(조잔케이 제외) |
| `NGO` | 나고야 시내·나고야항 |
| `BKK` | 방콕 도심(라따나꼬신~수쿰윗 온눗·짜뚜짝) |
| `TPE` | 타이베이 시내·베이터우·신베이 반차오 |
| `HKG` | 홍콩섬·구룡·샤틴·췬완·란타우 북부 |
| `SIN` | 싱가포르 본섬 대부분(서부 공업지대·우드랜즈 제외) |

범위는 [`place_ingest/cities.py`](place_ingest/cities.py)에 있다. 도시 코드는 core `CityCatalog`의 IATA 도시 코드와 같다.

## 실행

core를 한 번 띄워 Flyway V8까지 적용된 DB가 있어야 한다.

```bash
cd tools/place-ingest
uv sync

# DB에 쓰지 않고 개수와 예시만 본다
uv run place-ingest --city FUK --dry-run

# 레포 루트 .env의 POSTGRES_* 값으로 접속해 넣는다(여러 도시는 --city를 반복)
set -a; source ../../.env; set +a
uv run place-ingest --city FUK --city OSA --city TYO --city DAD --city CJU --city SPK --city NGO --city BKK --city TPE --city HKG --city SIN
```

범위는 여행자가 주로 묵는 동네에 core의 추천 반경(최대 3km)만큼 여유를 더해 잡았다. 출발 도시로만 쓰는 서울(`SEL`)·부산(`PUS`)은 넣지 않는다.

운영 DB에는 자동으로 들어가지 않는다. 도시를 새로 더하면(예: `DAD`) 운영 DB 접속 정보로 그 도시만 한 번 손으로 돌린다. 넣지 않은 도시는 장소 추천이
`PLACE404_1`(장소 데이터 없음)로 거절된다.

- `--release 2026-11-18.0`: Overture 릴리스를 고정한다. 기본은 가장 최근 릴리스다.
- `--min-confidence 0.5`: 이보다 낮은 신뢰도의 장소는 버린다.
- `--dsn "host=... dbname=..."`: 연결 문자열을 직접 준다.

한 도시를 한 트랜잭션으로 바꿔 넣는다. 같은 Overture ID는 갱신하고, 새 릴리스에 없는 그 도시의 장소는 지운다. 도중에 실패하면 이전 데이터가 그대로 남는다.

## 무엇을 남기나

Overture 분류(`taxonomy.hierarchy`)의 첫 칸으로 묶음을 정한다.

| 묶음 | 남기는 분류 | 버리는 분류(예) |
| --- | --- | --- |
| `SIGHT` 명소 | `arts_and_entertainment`, `cultural_and_historic`, `geographic_entities`, 공원·산책로 | 파친코·게임장, 점술, 영화관, 종교 단체 사무소 |
| `FOOD` 음식점 | `food_and_drink` 전부 | |
| `SHOPPING` 쇼핑 | 쇼핑몰, 백화점, 시장, 패션, 전문점, 중고, 할인점 | 편의점, 자동차 판매점, 창고형 매장 |

병원·주차장·학원처럼 위 분류에 없는 장소와 문을 닫은 장소(`operating_status`)는 버린다.

## 알아 둘 점

- 이름은 Overture 대표 이름 그대로라 일본 도시는 대개 일본어, 다낭은 베트남어·영어다. 한국어 이름은 없다. `福岡タワー (Fukuoka Tower)`처럼 괄호 속 영문은 `name_alt`로 뗀다.
- 명소 데이터는 고르지 않다(2026-11-18.0, 후쿠오카 확인).
  - 쿠시다 신사가 `christian_place_of_worship`로 분류돼 있다.
  - 캐널시티 하카타는 본체 없이 입점 매장만 있다.
  - core는 DB 점수만으로 순위를 매기지 않고, 웹 근거에 언급된 수를 함께 쓴다.
- `confidence`는 "실제로 있을 가능성"이지 인기 점수가 아니다.
- 라이선스: 출처별로 CDLA-Permissive-2.0(Meta, Microsoft 등), Apache-2.0(Foursquare), CC0(AllThePlaces). 저장·가공 제한은 없고, 화면에 Overture Maps Foundation 출처를 표기한다.

## 개발

```bash
uv run pytest
uv run ruff format . && uv run ruff check .
```
