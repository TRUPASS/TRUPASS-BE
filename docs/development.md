# 개발 안내

로컬에서 기능을 하나씩 확인하는 방법이다. 처음 띄우는 방법은 [README의 "5분 온보딩"](../README.md#5분-온보딩), 코드 구조와 규칙은 [architecture.md](architecture.md), 운영 서버는 [운영 안내](operations.md)에 있다.

- [Mock 판매자 실패 주입](#mock-판매자-실패-주입)
- [외부 연동 구현체 바꾸기 (Mock ↔ 실제)](#외부-연동-구현체-바꾸기-mock--실제)
- [실제 판매자 예약 (Duffel · LiteAPI, 테스트 환경)](#실제-판매자-예약-duffel--liteapi-테스트-환경)
- [장소 추천 검색 확인 (로컬)](#장소-추천-검색-확인-로컬)
- [구글 로그인 테스트 (FE 없이)](#구글-로그인-테스트-fe-없이)
- [토스 자동결제 테스트 (FE 없이)](#토스-자동결제-테스트-fe-없이)
- [웹훅 받기 (ngrok / Cloudflare Tunnel)](#웹훅-받기-ngrok--cloudflare-tunnel)

## Mock 판매자 실패 주입

판매자는 `A`(항공), `B`(숙소), `C`(체험)이다. hold는 10분 뒤 만료된다.

```bash
# 오퍼 조회
curl localhost:9001/merchants/A/offers

# 정상 hold (201)
curl -X POST localhost:9001/merchants/A/holds \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: co_demo:A:HOLD' \
  -d '{"offerId":"A-ICN-KIX-001","quantity":1}'

# 같은 Idempotency-Key로 다시 → 첫 응답 그대로 + Idempotent-Replayed: true
curl -i -X POST localhost:9001/merchants/A/holds \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: co_demo:A:HOLD' \
  -d '{"offerId":"A-ICN-KIX-001","quantity":1}'

# 품절 (409 SOLD_OUT)
curl -i -X POST localhost:9001/merchants/A/holds \
  -H 'Content-Type: application/json' -H 'X-Mock-Fail: SOLD_OUT' \
  -d '{"offerId":"A-ICN-KIX-001","quantity":1}'

# 서버 오류 (500) / 타임아웃 (30초 멈춘 뒤 504) / 지연 (3초 뒤 정상 응답)
curl -i -X POST localhost:9001/merchants/A/holds -H 'Content-Type: application/json' -H 'X-Mock-Fail: ERROR_500' -d '{"offerId":"A-ICN-KIX-001"}'
curl -i -X POST localhost:9001/merchants/A/holds -H 'Content-Type: application/json' -H 'X-Mock-Fail: TIMEOUT'   -d '{"offerId":"A-ICN-KIX-001"}'
curl -i -X POST localhost:9001/merchants/A/holds -H 'Content-Type: application/json' -H 'X-Mock-Delay-Ms: 3000'  -d '{"offerId":"A-ICN-KIX-001"}'
```

| 엔드포인트 | 설명 |
| --- | --- |
| `GET /merchants/{id}/offers` | 오퍼 목록 |
| `POST /merchants/{id}/quotes` | 견적 (`{"title","amount","currency"}`, 요청 금액 그대로, 15분 뒤 만료) → `offerId`로 hold |
| `POST /merchants/{id}/holds` | 재고 hold (`{"offerId","quantity"}`) |
| `POST /holds/{holdId}/release` | hold 해제(여러 번 불러도 성공) |
| `POST /holds/{holdId}/pay` | 정산 (`{"amount","currency"}`, 금액이 다르면 422, 만료면 410) |
| `POST /holds/{holdId}/confirm` | 예약 확정 → `bookingId` |
| `GET /bookings/{bookingId}/cancellation` | 지금 취소하면 돌려줄 금액과 수수료 |
| `POST /bookings/{bookingId}/cancel` | 예약 취소. 확정하고 24시간이 지나면 10%를 뗀다(설정 `mock.cancel-free-window`, `mock.cancel-fee-percent`) |

멱등 규칙: 2xx·4xx 응답은 저장해서 재생하고, 5xx·타임아웃은 저장하지 않아 같은 키로 재시도할 수 있다. 같은 키를 다른 요청 본문에 쓰면 422다.

## 외부 연동 구현체 바꾸기 (Mock ↔ 실제)

`.env`에서 한 줄만 바꾼다.

```dotenv
TRUPASS_CLIENTS_MERCHANT=mock          # mock | supplier (항공 Duffel · 숙소 LiteAPI. 아래 "실제 판매자 예약")
TRUPASS_CLIENTS_PAYMENT=mock           # mock | toss
TRUPASS_CLIENTS_AUDIT=localfile        # localfile | s3 (s3는 TRUPASS_AUDIT_S3_BUCKET도 필요. operations.md "감사 보관소 S3")
TRUPASS_CLIENTS_MAIL=mock              # mock | ses (ses는 TRUPASS_DOCUMENTS_MAIL_FROM도 필요. operations.md "예약 확정 메일 SES")
TRUPASS_CLIENTS_PLACE_WEB_SEARCH=mock  # mock | searxng | tavily | exa
TRUPASS_CLIENTS_REVIEW_LINK=mock       # mock | kakao
```

## 실제 판매자 예약 (Duffel · LiteAPI, 테스트 환경)

항공은 Duffel 테스트 모드, 숙소는 LiteAPI 샌드박스로 예약한다. 둘 다 실제 표나 방이 나가지 않는다. 운영 키를 넣으면 core가 뜨지 않는다.

```dotenv
TRUPASS_CLIENTS_MERCHANT=supplier
DUFFEL_ACCESS_TOKEN=duffel_test_...
LITEAPI_SANDBOX_KEY=sand_...
TRUPASS_SUPPLIER_CONTACT_EMAIL=         # 항공사 · 호텔이 일정 변경을 알릴 Trupass 메일
TRUPASS_SUPPLIER_CONTACT_PHONE=         # 국제 형식. 예: +8210...
TRUPASS_CHECKOUT_LEASE=7m               # 예약 응답을 오래 기다린다. 짧으면 core가 뜨지 않는다
```

- 검색 결과 가운데 Duffel 항공과 LiteAPI 숙소만 예약할 수 있다. Kiwi · 마이리얼트립 · Ignav · Google Hotels 상품을 고르면 `MERCHANT422_2`로 답한다.
- Duffel 항공권은 15~30분이면 만료된다. 지나면 `MERCHANT404_1`이고 다시 검색해야 한다.
- 처음 켤 때 확인할 것: Duffel 테스트 잔액이 있는지, LiteAPI 계정에 결제 카드가 등록돼 있는지, 예약 하나를 끝까지 만들고 취소해 두 공급사 화면의 금액과 원장이 맞는지.

켜기 전에 공급사 연동만 따로 확인한다. 검색 → 예약 → 다시 부르기 → 취소를 실제로 보낸다. 위 값을 `.env`에 넣고 레포 루트에서 실행한다(한쪽만 보려면 `DUFFEL_LIVE`나 `LITEAPI_LIVE` 하나만 넣는다).

```bash
(set -o pipefail; set -a; source .env; set +a; DUFFEL_LIVE=1 LITEAPI_LIVE=1 ./gradlew :core:test --tests '*SupplierBookingLiveTest*' -i | grep -E '\[(duffel|liteapi)-live\]|FAILED'); rc=$?; echo "exit=$rc"; (exit "$rc")
```

## 장소 추천 검색 확인 (로컬)

숙소 위치와 추천 장소 화면에 쓸 장소 검색이다. 장소 DB(Overture) 위에 웹 근거(SearXNG · Tavily · Exa)와 표시 전용 후기(카카오 블로그)를 얹는다. 구조는 [아키텍처 문서의 "장소 추천 검색"](architecture.md#장소-추천-검색-숙소-위치와-추천-장소-화면)에 있다.

1. core를 한 번 띄워 Flyway V8(`places`)을 적용한 뒤, 장소 데이터를 넣는다(키 없음, 세 도시 합쳐 30초 안팎).

```bash
# 괄호(서브셸) 안에서 실행해 끝나도 레포 루트에 남는다
(cd tools/place-ingest && uv sync && set -a && source ../../.env && set +a \
  && uv run place-ingest --city TYO --city OSA --city FUK)
```

2. 웹 근거 엔진을 고른다. 키 없이 쓰려면 SearXNG를 띄운다.

```bash
docker compose -f infra/docker-compose.yml --profile search up -d searxng
```

`.env`에 `TRUPASS_CLIENTS_PLACE_WEB_SEARCH=searxng`와 SearXNG 주소를 넣는다. 주소는 core를 어디서 띄우는지에 따라 다르다.

| core 실행 | `SEARXNG_BASE_URL` |
| --- | --- |
| 호스트에서 `./gradlew :core:bootRun` | `http://localhost:8888` (같은 셸에서 `set -a; source .env; set +a`) |
| compose(`docker compose … up core`) | `http://searxng:8080` (`.env`를 바꾸면 core 컨테이너를 다시 만든다) |

Tavily·Exa는 `TAVILY_API_KEY`·`EXA_API_KEY`(둘 다 카드 없는 무료 플랜)를 넣으면 고를 수 있다. 후기는 `TRUPASS_CLIENTS_REVIEW_LINK=kakao`와 `KAKAO_REST_API_KEY`. 같은 설정으로 장소 대표 사진(카카오 이미지 검색)도 찾는다.

3. local 프로필로 core를 띄우고 Swagger의 `dev-place`에서 부른다. `engine`만 바꿔 같은 입력으로 엔진을 비교할 수 있다(키·주소가 있는 엔진만).

```bash
curl -s localhost:8080/internal/dev/place-search -H 'Content-Type: application/json' -d '{
  "cityCode": "TYO", "latitude": 35.7126, "longitude": 139.7792,
  "request": "미술관과 건축물 탐방, 저녁은 조용한 식당", "engine": "searxng"
}'
```

응답의 `groups`는 화면 묶음(요청 맞춤 · 많이 찾는 명소 · 주변 음식점 · 쇼핑), `evidence`는 웹 근거, 장소의 `score`는 점수 항목이다.

4. AI 장소 선정은 agent(`POST /api/v1/places/select`)가 한다. agent를 띄우고(`INTERNAL_API_KEY`는 core와 같은 값, LLM 키는 `GEMINI_API_KEY` 또는 `ANTHROPIC_API_KEYS`) 같은 요청을 보내면 `selectedBy`가 `LLM`이 되고 장소마다 한국어 이름(`nameKo`) · 종류 · 한 줄 이유가 붙는다. agent가 없거나 LLM 키가 없으면 점수 순으로 고르고(`selectedBy: RULE`) `notices`에 이유를 적는다. 요청에 `"llm": false`를 넣으면 점수 순만 본다.

5. FE가 부르는 공개 API는 검색 결과에서 고른 조합의 숙소를 기준으로 한다(로그인 필요). 처음 추천과 장소 화면의 수정 요청 모두 `POST`이고, 화면을 다시 열 때는 `GET`으로 마지막 추천을 읽는다.

| API | 설명 |
| --- | --- |
| `POST /searches/{searchId}/versions/{versionNo}/places` | 본문 없이 보내면 처음 추천, `{"revisionRequest": "조용한 곳 위주로"}`면 앞서 보낸 수정 요청에 이어 붙여 다시 찾는다(최근 5개까지 적용). 웹 검색 · AI를 거쳐 10~30초 걸릴 수 있다. 같은 버전을 만들고 있는 중에 또 보내면 `PLACE409_1`. 하루 30번(`TRUPASS_PLACES_DAILY_LIMIT`) |
| `GET /searches/{searchId}/versions/{versionNo}/places` | 마지막 추천. 없으면 `PLACE404_2`. 그 뒤 조합의 숙소를 바꿨으면 `hotel.current = false` |

## 구글 로그인 테스트 (FE 없이)

`tools/google-login-test/index.html`은 core의 구글 로그인을 직접 확인하는 로컬 전용 페이지다.

1. Google Cloud Console의 OAuth 클라이언트 → 승인된 JavaScript 원본에 `http://localhost`, `http://localhost:5173`이 있어야 한다.
2. `.env`에 `GOOGLE_OAUTH_CLIENT_IDS`를 넣고 core를 띄운다(postgres 필요).
3. 테스트 페이지를 5173에서 연다. FE 개발 서버와 포트가 같으니 동시에 띄우지 않는다.

```bash
cd tools/google-login-test && python3 -m http.server 5173 --bind 127.0.0.1
```

4. Chrome에서 http://localhost:5173 → 클라이언트 ID 입력 → 구글 버튼으로 로그인 → `/users/me`, `/auth/refresh`, `/auth/logout`을 눌러 본다.
5. 처음 로그인한 계정은 회원 정보 입력 전(`profileCompleted: false`)이다. 3번 칸의 본문으로 `PUT /users/me/profile`을 보내면 가입을 마친다. 칸 규칙은 [아키텍처 문서의 "회원 정보 입력"](architecture.md#회원-정보-입력-가입-2단계)에 있다.
6. `DELETE /users/me (탈퇴)`를 누르면 탈퇴한다. 그 뒤 `/users/me`는 `USER401_1`, `/auth/refresh`는 `AUTH401_3`이고, 같은 Google 계정으로 다시 로그인하면 새 회원이다.

## 토스 자동결제 테스트 (FE 없이)

`tools/toss-billing-test/`에서 토스 카드 등록창을 띄워 authKey를 받고, `TossBillingLiveTest`로 토스 테스트 상점에 빌링키 발급 → 자동결제 → 일부 취소 · 나머지 취소 → 빌링키 삭제를 실제로 보낸다. 순서는 [tools/toss-billing-test/README.md](../tools/toss-billing-test/README.md)에 있다.

## 웹훅 받기 (ngrok / Cloudflare Tunnel)

토스페이먼츠 같은 PG는 공인 URL로만 웹훅을 보낸다. 로컬 core(8080)를 잠깐 외부에 연다.

```bash
# ngrok
ngrok http 8080
# → https://xxxx.ngrok-free.app/webhooks/payments 를 PG 콘솔 웹훅 URL로 등록

# Cloudflare Tunnel (계정 없이 임시 URL)
cloudflared tunnel --url http://localhost:8080
# → https://xxxx.trycloudflare.com/webhooks/payments 를 등록
```

터널 URL은 실행할 때마다 바뀌므로 PG 콘솔도 다시 등록해야 한다. 테스트 키로만 쓴다.

토스 콘솔에서는 `PAYMENT_STATUS_CHANGED` 이벤트를 고른다. core는 `TRUPASS_CLIENTS_PAYMENT=toss`로 띄운다(Mock PG면 501). 받은 웹훅은 토스에 다시 조회해 확인하므로 서명 키 설정은 없다.
