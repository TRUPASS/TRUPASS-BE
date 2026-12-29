<p align="center">
  <img src="docs/images/hero.jpg" width="100%" alt="Trupass 소개 이미지. 말 한 번으로 떠나고, 결제는 서명 한 번. 브라우저에는 찾은 항공권 3건이, 휴대폰에는 곧 자동으로 결제합니다 2분 54초 화면이 보인다">
</p>

# Trupass 백엔드

문장 세 개를 적으면 AI가 항공 · 숙소 · 장소를 고르고, 미리 서명한 한도 안에서만 결제까지 끝내는 여행 서비스의 백엔드다.

[![CI](https://github.com/TRUPASS/TRUPASS-BE/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/TRUPASS/TRUPASS-BE/actions/workflows/ci.yml?query=branch%3Amain)
[![배포](https://github.com/TRUPASS/TRUPASS-BE/actions/workflows/docker-publish.yml/badge.svg?branch=main)](https://github.com/TRUPASS/TRUPASS-BE/actions/workflows/docker-publish.yml?query=branch%3Amain)

**[서비스 열기](https://www.trupass.online)** · [프론트엔드 레포](https://github.com/TRUPASS/TRUPASS-FE) · [아키텍처 문서](docs/architecture.md) · [운영 안내](docs/operations.md) · [개발 안내](docs/development.md)

> [!NOTE]
> 결제와 예약은 **테스트로만** 된다. 토스페이먼츠 · Duffel · LiteAPI의 라이브 키를 넣으면 서버가 뜨지 않는다. 이 문서의 화면에 나오는 사람 · 카드 · 예약번호 · 금액은 모두 예시다.

## 차례

[한눈에 보기](#한눈에-보기) · [운영 아키텍처](#운영-아키텍처) · [주요 기능](#주요-기능) · [안전하게 만든 것](#안전하게-만든-것) · [기술 스택](#기술-스택) · [레포 구조](#레포-구조) · [5분 온보딩](#5분-온보딩) · [개발](#개발) · [브랜치와 CI](#브랜치와-ci) · [문서](#문서)

## 한눈에 보기

AI 자동 결제를 켠 여행 한 번이다. 문장을 적고 켜 두면, 요청에 가장 가까운 조합을 메일로 알리고, 고른 시간(기본 3분)이 지나면 결제한다.

<p align="center">
  <img src="docs/images/demo.gif" width="960" alt="움직이는 화면. 문장 세 개를 적고, AI 자동 결제를 켜고, 항공과 숙소를 찾아 고르고, 메일로 알리고, 3분 뒤 결제해 예약을 확정하는 일곱 단계">
</p>

- **AI는 고르기만 한다.** 문장을 읽고 후보 안에서 고르는 일만 맡긴다. 순위 · 금액 · 결제 여부는 서버의 규칙이 정한다.
- **결제는 서명한 권한 안에서만 한다.** 한도 · 항목 · 기간을 적은 권한에 패스키로 서명하고, 결제할 때마다 맞춰 본다. AI 결제 프로토콜 [AP2](https://github.com/google-agentic-commerce/AP2)의 Mandate(서명한 위임) 방식을 따른다.
- **카드는 한 번, 예약은 모두 함께.** 항공과 숙소의 자리를 먼저 잡고 한 번만 결제한다. 하나라도 실패하면 거꾸로 되돌린다.

![네 걸음이면 여행이 정해진다. 1 문장 세 개를 적는다, 2 AI가 읽고 조합을 찾는다, 3 서명한 권한 안에서 승인한다, 4 항공과 숙소가 함께 확정된다](docs/images/flow.png)

## 운영 아키텍처

AWS 서울 리전의 EC2 한 대에서 Docker Compose로 돌고, 메일은 Amazon SES로 보낸다. 프론트엔드는 Vercel이 배포한다. 그림은 누르면 크게 볼 수 있다.

![운영 아키텍처. 여행자가 Vercel의 프론트엔드를 거쳐 EC2의 Caddy로 들어오고, core가 agent · 가상 판매자 · PostgreSQL · Redis를 쓴다. core는 IAM 역할로 Amazon SES에 메일을 보내고, 토스페이먼츠 · Duffel · LiteAPI 같은 외부 서비스를 부른다](docs/diagrams/architecture.png)

| 구성 | 하는 일 | 알아 둘 것 |
| --- | --- | --- |
| **EC2 · Docker Compose** | Caddy, `core`, `agent`, 가상 판매자, PostgreSQL, Redis, DB 백업을 한 서버에서 돌린다 | 컨테이너가 밖으로 여는 포트는 Caddy의 80 · 443뿐이다 |
| **Caddy** | HTTPS 인증서를 자동으로 받고 `core`로 넘긴다 | `/internal`과 `/actuator`(상태 확인 제외)는 밖에서 404다. 배포 중에 온 조회는 최대 60초 기다린다 |
| **IAM 역할 · IMDSv2** | 액세스 키 없이 임시 자격 증명으로 AWS를 부른다 | 방화벽이 `core` 컨테이너만 자격 증명을 받게 한다. 역할에는 필요한 동작만 허용한다 |
| **Amazon SES** | 조합 안내 · 예약 확정 · 출발 전 안내 · 결제 결과를 메일로 보낸다 | DKIM으로 서명한 도메인에서 `no-reply@trupass.online`으로만 보낸다 |
| **S3 Object Lock** (선택) | 결제 권한에 서명한 원본을 지울 수 없게 보관한다 | 기본은 서버 볼륨이다. 환경 변수로 켠다 |
| **DB 백업** | 날마다, 그리고 배포 직전에 백업한다 | 최근 7개씩 같은 서버에 둔다 |
| **운영 알림** | 결제 불일치 · 메일 실패 · 백업 멈춤을 팀 Slack으로 알린다 | 5분마다 확인한다 |

`main`에 머지하면 서버까지 자동으로 배포한다. DB 구조를 바꾸기 전에 먼저 백업하고, 백업이 실패하면 거기서 멈춘다. 되돌리는 방법은 [운영 안내](docs/operations.md#수동-배포와-롤백)에 있다.

![배포 순서. main에 머지하면 GitHub Actions가 이미지 세 개를 만들어 GHCR에 올리고, EC2에서 이미지 받기, DB 백업, 컨테이너 교체, 상태 확인, 설정 다시 읽기, 정리를 차례로 한다](docs/diagrams/deploy.png)

## 주요 기능

### 말로 찾는다

항공 · 숙소 · 체험을 평소 말하듯 적는다. AI가 도시 · 날짜 · 인원 · 예산 · 취향으로 바꾸고, 적은 문장과 읽은 조건을 나란히 보여 준다.

![적은 문장 옆에 AI가 읽은 구간 · 출발 · 인원 · 기간 · 예산을 보여 주고, 아래에 항공권 3건을 요청에 가까운 순서로 늘어놓은 결과 화면](docs/images/search-result.png)

- 항공권은 요청에 가까운 순서로 3건을 보여 준다. 맞는 항공이 적으면 앞뒤 3일까지 넓혀 찾는다.
- 항공마다 숙소를 3곳씩 붙인다. 예산 안에서 평점이 높은 두 곳과 가장 싼 한 곳이다.
- 마음에 들지 않으면 "숙소를 우에노역에서 더 가까운 곳으로 바꿔 주세요"처럼 말로 고친다. 이전 결과는 버전으로 남는다.

![대한항공 항공편 아래에 숙소 세 곳이 사진과 가격으로 붙고, 오른쪽에 고른 조합의 합계 909,000원과 예산 대비 여유 금액이 나온 화면](docs/images/stays.png)

![문장 세 개를 agent가 조건으로 바꾸고, core가 항공과 숙소를 찾아 순위와 금액을 정하고, agent가 그 안에서 조합을 고르는 순서. 장소도 core가 후보를 모으고 agent가 고른다](docs/diagrams/search.png)

### 걸어갈 수 있는 곳까지 고른다

고른 숙소 주변에서 요청에 맞는 곳, 많이 찾는 명소, 음식점을 3곳씩 고른다. 도보 시간과 후기 링크를 붙이고, 어디에서 찾은 정보인지 함께 적는다. AI가 답하지 못하면 점수 순으로 보여 준다.

![맞춤 추천 장소 9곳 화면. 국립서양미술관, 도쿄도 미술관, 도쿄 국립박물관과 시노바즈 연못이 사진 · 도보 시간 · 후기 링크와 함께 나온다](docs/images/places.png)

### 결제 권한은 패스키로 서명한다

1회 한도 · 월 한도 · 항목 · 기간 · 승인 방식을 정하고 지문이나 얼굴로 서명한다. 서버는 서명을 검증해 원문과 함께 보관하고, 결제할 때마다 금액과 이번 달에 쓴 돈을 권한과 맞춰 본다. 하나라도 어긋나면 결제하지 않는다.

![결제 권한 등록 화면. 카드, 1회 한도 2,000,000원, 월 누적 한도 5,000,000원, 허용 항목, 유효기간, 승인 방식을 정하고 패스키로 서명한다](docs/images/permission.png)

![권한을 정하고, 패스키로 서명하고, 서버가 검증하고, 결제마다 맞춰 보는 네 단계. 승인 방식은 결제마다 패스키, 한도 안은 그대로, 3분 뒤 자동 결제 가운데 하나다](docs/diagrams/mandate.png)

### AI 자동 결제: 메일로 알리고 잠시 기다린 뒤 결제한다

검색할 때 켜 두면 1순위 조합을 메일로 알리고, 고른 시간(3~7분, 기본 3분)이 지나면 등록한 카드로 결제한다. 화면을 닫아도 진행한다.

![휴대폰 화면 네 장. 자동 결제를 켜고, 조합을 메일로 알리고, 남은 시간 2분 54초를 보여 주고, 결제한 뒤 예약 확정 메일을 보낸다](docs/images/auto-pay.png)

- 기본은 꺼짐이다. 검색할 때마다 직접 켜고, 한 사람에 하나만 기다릴 수 있다.
- 기다리는 시간은 조합 안내 메일이 발송된 때부터 센다. 2분 안에 발송되지 않으면 결제하지 않는다.
- 메일의 링크로 로그인 없이 멈출 수 있다. 링크를 여는 것만으로는 멈추지 않고 버튼을 눌러야 멈춘다.
- 켤 때마다 검색 문장 · 여행자 · 결제 권한의 1회 한도 · 기다릴 시간(3~7분, 기본 3분)에 패스키로 서명한다. 결제 직전에 서명한 내용과 다르면 결제하지 않는다.
- 기다리는 동안 조합을 바꾸거나, 수정 요청을 보내거나, 직접 결제하면 자동 결제를 멈춘다.
- 한도나 적은 예산을 넘거나, 인원과 여행자 수가 다르거나, 여권이나 견적 기한이 맞지 않거나, 같은 날짜에 확정된 여행이 있으면 결제하지 않고 이유를 남긴다.
- 실패해도 자동으로 다시 결제하지 않는다.

![자동 결제 여섯 단계. 검색할 때 켠다, 조합을 고른다, 견적과 조건을 본다, 조합 안내 메일을 보낸다, 3분 기다린다, 결제하고 알린다. 조건이 맞지 않거나 여행자가 멈추면 결제하지 않는다. 결제에 실패하면 되돌리고, 못 되돌리면 사람이 확인한다](docs/diagrams/auto-payment.png)

요청 · 응답과 상태는 [자동 결제 API 문서](docs/auto-payment-api.md)에 있다.

### 카드는 한 번, 예약은 모두 함께

두 판매자의 자리를 먼저 잡고(HOLD), 카드로 한 번 결제하고(COLLECT), 판매자에게 지급하고(PAY), 예약을 확정한다(CONFIRM). 진행 상황은 판매자마다 화면에 그대로 보여 준다.

![판매자별 진행 상황 화면. 대한항공은 확보와 결제가 끝났고 우에노 스테이 인은 결제하는 중이며 7단계 중 4단계를 마쳤다. 오른쪽은 결제 요약이다](docs/images/payment.png)

- 하나라도 실패하면 성공한 단계를 거꾸로 되돌린다. 그래도 끝내지 못하면 멈추고 사람이 확인한다.
- 상대가 답하지 않으면 같은 멱등키로 다시 묻는다. 그래서 두 번 결제하지 않는다.
- 진행 상태는 DB에 있다. 서버가 꺼져도 30초마다 멈춘 주문을 찾아 이어 간다.
- 오간 돈은 차변과 대변을 함께 적는 원장에 남기고, 하루가 끝나면 결제사 기록과 맞춰 본다.

![승인, 자리 확보, 카드 결제, 판매자 지급, 예약 확정, 알림으로 이어지는 결제 순서와, 실패했을 때 판매자 예약 취소, 카드 결제 취소, 자리 풀기로 거꾸로 되돌리는 순서](docs/diagrams/checkout.png)

### 메일과 문서로 남긴다

중요한 순간마다 메일을 보낸다. 예약이 확정되면 영수증과 확정서를 PDF로 만들어 붙이고, 출발 7일 전과 전날에 한 번씩 더 보낸다.

![메일 네 종류. 자동 결제 3분 전, 예약 확정, 출발 7일 전과 전날, 결제하지 못했을 때](docs/images/mails.png)

취소는 출발 전날까지 할 수 있다. 돌려받을 금액을 먼저 보여 주고, 패스키로 한 번 더 확인한 뒤 항공과 숙소를 함께 취소한다.

![결제 영수증, 항공 예약 확정서, 숙소 예약 확정서 PDF와, 판매자별 취소 수수료와 돌려받을 금액 909,000원을 보여 주는 예약 취소 창](docs/images/documents.png)

### 예약한 뒤에도 한곳에서 본다

일정과 예약번호를 날짜 순서로 보여 주고 캘린더 파일(.ics)로도 준다. 함께 가는 사람에게는 로그인 없이 여는 링크를 보낸다. 링크에는 이름 · 예약번호 · 금액이 나오지 않고, 언제든 끊을 수 있다.

![도쿄 3박 4일 일정 화면과, 휴대폰에서 연 공유받은 일정 화면. 공유 화면에는 이름과 예약번호가 없다](docs/images/trip.png)

### 한 번 등록하면 고르기만 한다

Google 계정으로 시작해 패스키 · 카드 · 여행자를 등록해 둔다. 여권번호는 암호화해 저장하고, 카드번호는 토스페이먼츠 창에서 받아 끝 네 자리만 남긴다.

![회원 정보, 등록된 여행자 두 명, 등록된 패스키, 등록된 카드 화면. 여권번호와 카드번호는 끝 네 자리만 보인다](docs/images/account.png)

휴대폰에서도 같은 흐름이다.

![휴대폰 화면 다섯 장. 첫 화면, 문장 적기, 찾은 항공권과 자동 결제 남은 시간, 추천 장소, 자동 결제를 멈춘 화면](docs/images/mobile.png)

## 안전하게 만든 것

| 걱정 | 이렇게 막는다 |
| --- | --- |
| AI가 엉뚱한 결제를 한다 | `agent`에는 결제 API도 카드 정보도 없다. 후보의 번호만 고르고, 금액은 `core`가 판매자에게 다시 묻는다 |
| 서명한 권한을 누가 고친다 | 원문의 SHA-256에 서명하므로 한 글자만 달라도 검증에 실패한다. 원문과 서명은 따로 보관한다 |
| 로그인된 기기를 남이 쓴다 | 탈퇴 · 카드 변경 · 패스키 변경 · 예약 취소 앞에서 패스키로 다시 확인한다. 결제는 서명한 승인 방식을 따른다 |
| 두 번 결제한다 | 바깥을 바꾸는 호출마다 `{주문번호}:{판매자}:{단계}` 멱등키를 붙이고, 응답을 잃으면 같은 키로 다시 부른다 |
| 진짜 돈이 빠진다 | 테스트 키가 아니면 서버가 뜨지 않는다 |
| DB나 로그가 새어 나간다 | 여권번호와 카드 자동결제 키는 AES-256-GCM으로 암호화한다. 자동 결제 멈추기 토큰은 해시만 저장하고 로그에 남기지 않는다 |
| 다른 컨테이너가 뚫린다 | 방화벽이 `core`만 AWS 자격 증명을 받게 한다. 내부 API는 키가 있어야 하고 밖에서는 열리지 않는다 |
| 배포가 DB를 망가뜨린다 | 배포 직전에 백업하고, 백업이 실패하면 배포를 멈춘다 |

## 기술 스택

| 영역 | 쓰는 것 |
| --- | --- |
| `core` · `mock-merchant` | Java 25, Spring Boot 4.1, Spring Security, JPA, Flyway, WebAuthn4J(패스키), PDFBox, AWS SDK, springdoc |
| `agent` | Python 3.14, FastAPI, Google ADK, Gemini · Claude, uv |
| 데이터 | PostgreSQL 18, Redis 8 |
| 인프라 | AWS EC2 · SES · IAM, Docker Compose, Caddy 2, GitHub Actions, GHCR |
| 결제 · 예약 | 토스페이먼츠, Duffel(항공), LiteAPI(숙소), 가상 판매자 |
| 장소 · 지도 | Overture Maps, Google Places · Routes, 카카오 검색, Tavily · Exa · SearXNG |
| 검사 | JUnit 6, Testcontainers, ArchUnit, Spotless, pytest, ruff, mypy |

예약은 기본으로 가상 판매자(`mock-merchant`)와 한다. Duffel · LiteAPI 테스트 환경으로 예약하려면 [설정을 바꾼다](docs/development.md#실제-판매자-예약-duffel--liteapi-테스트-환경).

## 레포 구조

| 디렉터리 | 내용 |
| --- | --- |
| `core/` | Java · Spring Boot 메인 API: 검색, 장소, 결제 권한, 주문 진행, 결제, 원장, 메일 · 문서 (포트 8080) |
| `agent/` | Python · Google ADK · FastAPI AI 에이전트: 문장 읽기, 조합과 장소 고르기 (포트 8001) |
| `mock-merchant/` | Java · Spring Boot 가상 판매자 A · B · C: 실패 주입, 멱등 처리 (포트 9001) |
| `infra/` | 로컬 · 운영 Docker Compose, Caddy, DB 백업과 복구, 자격 증명 방화벽, 로컬 SearXNG |
| `docs/` | [아키텍처](docs/architecture.md), [운영 안내](docs/operations.md), [개발 안내](docs/development.md), [ADR](docs/adr), 이미지와 그림 |
| `tools/` | 구글 로그인 · 토스 자동결제 테스트 페이지, [장소 데이터 적재 도구](tools/place-ingest/README.md) |

## 5분 온보딩

### 1. 요구사항

- Docker Desktop (compose v2)
- 직접 빌드할 때만: JDK 아무 버전 17+ (Gradle이 JDK 25를 자동으로 내려받는다), [uv](https://docs.astral.sh/uv/) 0.13+

### 2. `.env` 만들기

```bash
cp .env.example .env
```

`POSTGRES_PASSWORD`와 외부 API 테스트 키는 **노션**에서 받아 채운다. `.env`는 절대 커밋하지 않는다(`.gitignore`에 있음).

> [!WARNING]
> 운영 키(`IGNAV_API_KEY`, `SERPAPI_API_KEY`, `DATA_GO_KR_SERVICE_KEY`, `GOOGLE_PLACES_API_KEY`)는 로컬 `.env`나 테스트 셸에 두지 않는다. 테스트는 Gradle이 비우지만, 로컬 실행(bootRun)은 그대로 유료 API를 부른다.

### 3. 전체 실행

```bash
docker compose -f infra/docker-compose.yml up --build
```

| 서비스 | 주소 | 확인 |
| --- | --- | --- |
| core | http://localhost:8080 | `curl localhost:8080/actuator/health` |
| Swagger UI | http://localhost:8080/swagger-ui | OpenAPI: http://localhost:8080/v3/api-docs |
| agent | http://localhost:8001 | `curl localhost:8001/health` |
| mock-merchant | http://localhost:9001 | `curl localhost:9001/actuator/health` |
| postgres | localhost:5432 | `pgvector/pgvector:0.8.7-pg18` |
| redis | localhost:6379 | `redis:8.12.0-alpine` |

프론트엔드는 [별도 레포](https://github.com/TRUPASS/TRUPASS-FE)에서 `pnpm dev`(5173)로 띄우고 `http://localhost:8080`을 호출한다. core는 `http://localhost:5173`에 CORS를 열어 두었다.

## 개발

```bash
# 빌드 + 테스트 + 포맷 검사(Spotless) + 구조 검사(ArchUnit)
# 테스트가 Testcontainers를 쓰므로 Docker를 켜 둔다
./gradlew build

# 포맷 자동 수정
./gradlew spotlessApply

# core만 로컬 실행 (DB와 Redis는 compose의 것을 쓴다)
docker compose -f infra/docker-compose.yml up -d postgres redis mock-merchant
./gradlew :core:bootRun
```

```bash
cd agent
uv sync
uv run ruff format . && uv run ruff check . && uv run mypy && uv run pytest
uv run uvicorn trupass_agent.main:app --reload --port 8001
```

### 구조와 규칙

- `core`는 기능(도메인)별 폴더(`search`, `merchant`, `checkout`, `payment`, `mandate`, `ledger` 등) 안을 `controller / service / repository / entity / dto / exception / client`로 나눈다.
- 외부 API는 도메인의 `client/` 인터페이스로만 부르고, 구현체는 `global/config/ClientConfig`에서만 연결한다.
- controller가 repository · client를 직접 부르거나, client 구현체를 다른 곳에서 import하면 ArchUnit 테스트가 실패해 빌드가 깨진다.
- 모든 API 응답은 `ApiResponse`(`isSuccess`, `code`, `message`, `result`) 형식이다.

자세한 내용은 [아키텍처 문서](docs/architecture.md), 기능을 하나씩 확인하는 방법은 [개발 안내](docs/development.md)를 본다.

## 브랜치와 CI

| 브랜치 | 쓰임 |
| --- | --- |
| `main` | 기본 브랜치. 운영에 올라간 코드다. 머지하면 바로 배포한다 |
| `develop` | 다음 배포에 넣을 코드를 모은다. 기능 PR은 여기로 보낸다 |

> [!IMPORTANT]
> PR을 만들면 받는 브랜치가 `main`으로 잡힌다. 기능 PR은 `develop`으로 바꿔서 연다. `main`에 머지하거나 Actions에서 `Docker Publish`를 `main`으로 실행하면 운영에 배포된다.

- `ci.yml`: PR마다 경로 필터로 바뀐 부분만 검사한다.
  - `core/**`, `mock-merchant/**`, Gradle 공통 파일 → Gradle build + test
  - `agent/**` → `uv sync` → ruff → mypy → pytest
- `docker-publish.yml`: main에 머지하면 세 서비스 이미지를 GHCR에 push하고 EC2에 배포한다. 문서만 바꿨으면 머지 커밋 메시지에 `[skip ci]`를 넣어 배포를 건너뛴다.

## 문서

코드와 설정 파일의 주석이 README의 제목을 가리키면 아래 표에서 찾는다.

| 찾는 것 | 있는 곳 |
| --- | --- |
| 구조 · 도메인 · 결제 흐름 · 오류 코드 | [아키텍처](docs/architecture.md) |
| 자동 결제 요청 · 응답 | [자동 결제 API](docs/auto-payment-api.md) |
| 기술 결정 기록 | [ADR](docs/adr) |
| 배포 · 수동 배포와 롤백 | [운영 안내: 배포](docs/operations.md#배포) |
| AI 자동 결제를 끌 때 | [운영 안내](docs/operations.md#ai-자동-결제를-끌-때) |
| 감사 보관소 S3 (운영) | [운영 안내](docs/operations.md#감사-보관소-s3-운영) |
| 예약 확정 메일 SES (운영) | [운영 안내](docs/operations.md#예약-확정-메일-ses-운영) |
| 유료 검색 공급사 · 환율 · 여행 정보 (운영) | [운영 안내](docs/operations.md#유료-검색-공급사--환율--여행-정보-운영) |
| DB 백업과 복구 | [운영 안내](docs/operations.md#db-백업과-복구) |
| Mock 판매자 실패 주입 | [개발 안내](docs/development.md#mock-판매자-실패-주입) |
| 외부 연동 구현체 바꾸기 · 실제 판매자 예약 | [개발 안내](docs/development.md#외부-연동-구현체-바꾸기-mock--실제) |
| 장소 추천 검색 확인 (로컬) | [개발 안내](docs/development.md#장소-추천-검색-확인-로컬) |
| 구글 로그인 · 토스 자동결제 테스트 | [개발 안내](docs/development.md#구글-로그인-테스트-fe-없이) |
| 웹훅 받기 | [개발 안내](docs/development.md#웹훅-받기-ngrok--cloudflare-tunnel) |
| 이미지 · 그림의 출처와 고치는 방법 | [이미지 안내](docs/images/README.md) |
