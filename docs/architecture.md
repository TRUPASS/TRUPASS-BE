# Trupass 백엔드 아키텍처

> "말 한 번으로 떠나고, 결제는 서명 한 번" — AI 여행 패키지 서비스

## 요약

- **기능(도메인)별로 폴더를 나누고**, 그 안을 `controller / service / repository / entity / dto / exception`으로 나눈다.
- **외부 API는 `client/`에 인터페이스 + 구현체로** 둔다. Mock과 실제 서비스(Duffel, 토스)를 설정 한 줄로 바꿀 수 있다.
- **Java 백엔드(`core`)와 AI 에이전트(`agent`)는 한 레포에** 있고, 서로 HTTP로만 통신한다.

구조를 이렇게 정한 배경은 [ADR-0004](adr/0004-domain-layered-structure.md). 서버를 준비하고 배포하는 방법은 [운영 안내](operations.md), 로컬에서 기능을 확인하는 방법은 [개발 안내](development.md)에 있다.

![운영 아키텍처. AWS 서울 리전의 EC2 한 대에서 Caddy, core, agent, 가상 판매자, PostgreSQL, Redis, DB 백업이 Docker Compose로 돌고, core가 IAM 역할로 Amazon SES에 메일을 보낸다](diagrams/architecture.png)

## 사용자 흐름

1. 사용자가 항공 · 숙소 · 체험을 세 문장으로 적는다. core(`search`)가 AI 에이전트(`agent`)에게 보내 검색 조건으로 바꾼다.
2. core가 항공 · 숙소를 찾아 규칙으로 후보를 추린다. agent는 그 후보 안에서 조합을 고르고 이유를 적는다. 금액은 core가 정한다.
3. 사용자가 결제 권한(한도 · 항목 · 기간)에 패스키로 **한 번** 서명한다. AI 결제 프로토콜 AP2의 Mandate(서명한 위임) 방식을 따른다.
4. core(`checkout`)가 여러 판매자에 걸친 주문을 HOLD → COLLECT → PAY → CONFIRM 순서로 진행하고, 실패하면 되돌린다.

![문장 세 개를 agent가 조건으로 바꾸고, core가 상품을 찾아 규칙으로 추리고, agent가 그 안에서 고르는 순서](diagrams/search.png)

## 1. 레포 전체

```
TRUPASS-BE/
├── core/            메인 백엔드 (Java · Spring Boot, :8080)
├── agent/           AI 에이전트 (Python · Google ADK, :8001)
├── mock-merchant/   가짜 판매자 서버 (항공·숙소·체험, :9001)
├── infra/           docker-compose, 배포 설정
├── docs/            아키텍처 문서, 결정 기록(ADR)
└── .github/         CI, 이슈·PR 템플릿
```

`docker compose -f infra/docker-compose.yml up` 한 줄로 core, agent, mock-merchant, DB, Redis가 같이 뜬다.

```
FE(Vercel / localhost:5173) ──▶ core:8080 ──▶ mock-merchant:9001  예약 (설정으로 Duffel · LiteAPI)
                                  │
                                  ├──▶ agent:8001           문장 읽기 · 조합 고르기 · 장소 고르기
                                  ├──▶ postgres:5432
                                  ├──▶ redis:6379
                                  └──▶ 외부 API             항공 · 숙소 검색, 결제(Mock PG 또는 토스페이먼츠), 메일
```

## 2. 사용 기술과 버전

### core · mock-merchant (Java)

| 기술 | 버전 | 비고 |
| --- | --- | --- |
| Java | 25 (LTS) | Gradle이 로컬에 없으면 자동으로 내려받는다 |
| Spring Boot | 4.1.4 | Web MVC, Validation, Actuator, Data JPA, Flyway |
| Gradle | 9.9.0 | Wrapper(`./gradlew`)로 실행 |
| PostgreSQL | 18 (`pgvector/pgvector:0.8.7-pg18`) | 로컬 compose와 테스트가 같은 이미지를 쓴다 |
| Redis | 8.12.0 (`redis:8.12.0-alpine`) | 잠깐 쓰는 값만 둔다(access token 폐기 시각, 방금 로그인한 표시, 패스키 challenge · 재확인 토큰, 서명 요청, 하루 검색 횟수, 장소 추천 잠금). 운영은 AOF로 재시작에도 남긴다 |
| springdoc-openapi | 3.2.0 | Swagger UI, FE 타입 생성용 OpenAPI |
| 테스트 | JUnit 6, Testcontainers, ArchUnit 1.5.1 |  |
| 포맷 | Spotless 8.11.0 + google-java-format 2.0.0 | 2칸 들여쓰기, 100자 |

### agent (Python)

| 기술 | 버전 | 비고 |
| --- | --- | --- |
| Python | 3.14 (최소 3.12) |  |
| uv | 0.13.7 | 패키지 관리, `uv.lock`으로 버전 고정 |
| Google ADK | 2.14.0 | 에이전트 프레임워크 |
| google-genai | 2.34.0 | Gemini API (모델 이름은 환경 변수 `GEMINI_MODEL`) |
| FastAPI | 0.162.2 |  |
| pydantic | 2.12.5 | AP2 SDK가 요구하는 버전에 맞춤 |
| AP2 SDK | GitHub 커밋 고정 | PyPI의 `ap2`는 공식 패키지가 아니라 쓰지 않는다. 의존성으로만 두었고 아직 코드에서 부르지 않는다 |
| 품질 도구 | ruff 0.17.4, mypy 2.4.1 (strict), pytest 9.0.3 |  |

### 버전을 적어 두는 곳

- Java: `gradle/libs.versions.toml` (Spring Boot가 관리하는 라이브러리는 BOM이 맞춰 준다)
- Python: `agent/pyproject.toml` + `agent/uv.lock`
- Docker 이미지: `infra/docker-compose.yml`, 각 `Dockerfile`

## 3. core 구조

```
core/src/main/java/com/trupass/core/
├── domain/
│   ├── search/      세 문장 → 조건 → 항공 · 숙소 검색 → 규칙으로 추리기 → AI가 고른 조합
│   ├── place/       숙소 주변 장소 추천: 장소 DB · 웹 근거 · 점수 · AI 선정
│   ├── trip/        내 여행: 목록 · 일정 · 캘린더 · 공유 링크 · 출발 전 안내
│   ├── merchant/    판매자 연동: 상품 검색, 자리 잡기·대금 지급·예약 확정·취소
│   ├── checkout/    주문 진행: HOLD → COLLECT → PAY → CONFIRM, 실패 시 되돌리기
│   ├── autopayment/ AI 자동 결제: 검색이 끝나면 조합을 메일로 알리고 고른 시간 뒤 결제. 조건부 자동 결제: 목표가에 닿을 때까지 다시 검색
│   ├── payment/     사용자 결제: 승인·부분 취소·웹훅
│   ├── mandate/     사용자 서명 검증, 서명 원본·영수증 보관
│   ├── ledger/      원장: 돈이 어디서 어디로 얼마 움직였는지 기록
│   ├── reconciliation/ 결제사 기록과 원장을 하루 단위로 맞춰 보기
│   ├── document/    여행 문서(영수증 · 확정서 PDF)와 예약 확정 메일
│   ├── notification/ 화면 알림
│   ├── ops/         운영 알림: 확인이 필요한 일을 팀 메신저로 보내기
│   ├── user/        사용자 (Google 계정으로 가입)
│   ├── traveler/    여행자(탑승객 · 투숙객): 예약에 넘길 영문 이름 · 생년월일 · 여권
│   ├── passkey/     패스키 등록 · 삭제 · 초기화, 중요한 일 앞의 본인 재확인
│   └── auth/        Google 로그인, access/refresh token 발급
└── global/
    ├── apiPayload/  공통 응답(ApiResponse), 에러 코드, 전역 예외 처리
    ├── config/      외부 연동 구현체 선택, RestClient·CORS·Swagger 설정
    ├── common/      여러 도메인이 같이 쓰는 값 (Money, IdempotencyKey)
    ├── security/    Spring Security(Bearer JWT), access token 발급·검증, @LoginUserId
    └── web/         공통 필터 (요청마다 주문 번호를 로그에 붙임)
```

### 도메인 안의 폴더

필요한 것만 만든다.

| 폴더 | 들어가는 것 |
| --- | --- |
| `controller/` | API 엔드포인트. 요청 검증 → service 호출 → 응답 |
| `service/` | 비즈니스 로직, 트랜잭션 |
| `repository/` | DB 조회·저장 |
| `entity/` | DB 테이블 클래스, `enums/`. 상태 변경 메서드도 여기에 둔다 (`markAsPaid()` 등) |
| `dto/` | 요청·응답 형식 (`XxxReqDTO`, `XxxResDTO` 안에 record) |
| `exception/` | 도메인별 에러 코드 (`XxxErrorCode`) |
| `client/` | 외부 API 인터페이스 + 구현체 (아래 "왜 이 구조인가") |
| `scheduler/` | 재시도·재개 같은 주기 작업 |
| `event/` | 다른 도메인에 알리는 사건 (`UserWithdrawnEvent` 등). 받는 쪽은 자기 service에 `@EventListener`를 둔다. 다른 도메인을 직접 부르면 서로 기대게 될 때 쓴다 |

예시 (`payment`, 테이블이 생기면 `entity/`·`repository/`가 추가된다):

```
payment/
├── controller/   PaymentWebhookController
├── service/      PaymentService
├── exception/    PaymentErrorCode
└── client/
    ├── PaymentClient.java              ← 인터페이스 (service는 이것만 안다)
    ├── dto/PaymentClientReqDTO.java    ← client 요청·응답 형식
    ├── mock/MockPgClient.java          ← 개발·테스트용 가짜 결제
    └── toss/TossPaymentClient.java
```

### 지금 들어 있는 것

| 도메인 | 들어 있는 것 | 아직 없는 것 (담당자가 추가) |
| --- | --- | --- |
| `search` | `SearchController`(`POST·GET /searches`, `…/versions/{no}`와 그 아래 `progress` · `answers` · `cancel` · `offers` · `combination`), `SearchCommandService`(검색 · 수정 요청 시작), `SearchRunner`(조건 읽기 → 검색 → 순위 → 조합), `ResultSearcher` · `ResultRanker`(후보와 순위), `TripRecommendationService` · `StayTaste`(AI에게 고르게 하기), `SearchQuestionPlanner` · `UnansweredSearchExpirer`(되묻기, V44), `BudgetAlternativeFinder`(예산 대안, V46), `SearchActivityLog`(진행 과정, V47), `FlightSearchClient` · `StaySearchClient`(Duffel · Kiwi · 마이리얼트립 · Ignav / LiteAPI · 마이리얼트립 · SerpApi), `FxRateClient`, `TravelInfoClient`(외교부), `SearchErrorCode` | |
| `passkey` | `PasskeyController`(`/passkeys`, `/passkeys/reset`), `StepUpController`(`/step-up`: 본인 재확인), `PasskeyService`, `PasskeyResetService`(V29), `StepUpService`, `OldCardRemover`, `WebAuthnVerifier` → `Webauthn4jVerifier`, `PasskeyErrorCode` | |
| `trip` | `TripController`(`GET /trips`, `GET /trips/{tripId}`, `GET …/calendar`), `TripService`(내 여행: 목록 · 일정표 · 결제 요약), `DepartureReminder`(출발 전 안내, V34), `TripShareController`(`GET·POST·DELETE /trips/{tripId}/share`, 로그인 없는 `GET /shared-trips/{token}`) · `TripShareService`(V37), `AgentClient` → `HttpAgentClient`(agent), `TripErrorCode` | |
| `merchant` | `InternalToolController`(`/internal/tools/search-offers`), `MerchantService`, `MerchantClient` → `MockMerchantClient` / `SupplierMerchantClient`(`DuffelMerchantClient` 항공 · `LiteApiMerchantClient` 숙소), `MerchantErrorCode` | |
| `checkout` | `CheckoutController`(`POST /checkouts`, `POST /checkouts/{id}/approve`, `GET /checkouts/{id}`, `GET·POST /checkouts/{id}/cancellation`), `CheckoutDraftService`(조합 → 견적 · 결제 권한 · 여행자 → 초안), `CheckoutService`(승인 · 진행 조회), `CheckoutCancellationService`(취소 견적 · 취소 시작), 주문 진행 엔진(`CheckoutRunner` · `CheckoutResumer`), 주문 · 항목 · 단계 · 여행자 · 여행 엔티티(V21 · V22 · V25 · V27), `CheckoutTripService`(예약이 끝난 주문을 내 여행에 준다), `PaymentHistoryController`(`GET /payments`) · `PaymentHistoryService`(결제 내역) | |
| `autopayment` | `AutoPaymentController`(`GET /auto-payments/me`, `GET /searches/{id}/versions/{no}/auto-payment`, `POST /auto-payments/{id}/cancel`, `POST /auto-payments/cancel-by-token`), `AutoPaymentReservationService`(검색을 시작하며 켜기), `AutoPaymentPreparer`(검색 완료 → 견적과 조건 확인), `AutoPaymentNoticeSender`(조합 안내 메일), `AutoPaymentCancelService`(멈추기), `AutoPaymentWatcher`(기한이 지났거나 기능을 끈 것 끝내기), `AutoPaymentPayer`(예정 시각이 된 것 결제), `AutoPaymentResultMailer`(결제하지 못했다는 메일), `AutoPaymentOpsIssues`, `AutoPaymentStore`, `AutoPayment`(V39 ~ V41), `AutoPaymentPolicy`(여는 설정과 시간 규칙) | - |
| `payment` | `PaymentWebhookController`(`/webhooks/payments`), `PaymentService`(웹훅 → `PaymentStatusChangedEvent`), `PaymentMethodService`(카드 등록 · 삭제), `WithdrawnCardEraser`(탈퇴한 회원의 카드 지우기), `PaymentChargeService`(자동결제 · 취소), `PaymentClient` → `MockPgClient` / `TossPaymentClient`, `PaymentErrorCode` | Mock PG 웹훅 |
| `mandate` | `MandateController`(`/mandates`), `MandateSigningService` · `MandateRegisterService`(패스키 서명 요청 · 검증 · 등록. [ADR-0003](adr/0003-webauthn-library-candidates.md)), `MandateRevokeService`, `MandateQueryService`, `MandateService`, `MandateAuthorizationService`(주문 허락: 유효기간 · 허용 항목 · 1회 · 월 한도), `AuditClient` → `LocalFileAuditClient`(로컬 개발) / `S3AuditClient`(운영, S3 Object Lock), `MandateErrorCode` | |
| `ledger` | `LedgerEntry`(분개 한 줄, V24), `LedgerService`(기록 · 주문별 잔액 · 주문별 결제와 환불 합계) | |
| `reconciliation` | `PaymentReconciler`(결제사 기록과 원장을 하루 단위로 대사), `PaymentReconciliation` · `PaymentDifference`(V33) | 판매자 잔액과의 대사 |
| `notification` | `NotificationController`(`GET /notifications`, `GET /notifications/unread-count`, `POST /notifications/read`), `NotificationService`, `Notification`(V28) | 브라우저 푸시 |
| `document` | `DocumentController`(`GET /trips/{tripId}/documents`, `GET …/documents/pdf`, `POST …/documents/mail`), `DocumentService`, `TripDocumentWriter`(PDF), `MailSheet`(메일 모양), 메일 대기열 `DocumentMail`(V26) · `DocumentMailStore` · `DocumentMailSender`, `MailClient` → `MockMailClient` / `SesMailClient`, `DocumentErrorCode` | 반송 · 수신 거부 알림 받기 |
| `ops` | `OpsAlerter`(확인이 필요한 일 알리기), `OpsIssueSource`(checkout · reconciliation · document와 `BackupOpsIssues`가 구현), `OpsAlertStore`, `OpsAlert`(V35), `BackupStatus`(V38), `OpsAlertClient` → `WebhookOpsAlertClient` / `DisabledOpsAlertClient` | 배포 실패 알림 |
| `user` | `User` 엔티티(Google 계정 + 닉네임·출생 연도·성별·여행 관심사·약관 동의), `AgreementHistory`(약관 동의·철회 이력), `UserService`(추천용 `getTravelPreference` 포함), `UserController`(`GET /users/me`, `PUT /users/me/profile`, `DELETE /users/me`), `UserWithdrawnEvent` | |
| `auth` | `AuthController`(`/auth/google`, `/auth/refresh`, `/auth/logout`), `AuthService`, `RefreshTokenService`, `GoogleAuthClient` → `GoogleIdTokenClient` | |
| `traveler` | `Traveler` 엔티티(V19, 여권번호 암호화), `TravelerService`(등록 · 수정 · 여권 · 삭제, 탈퇴 시 삭제, 주문용 `snapshots`), `TravelerController`(`GET·POST /travelers`, `PUT·DELETE /travelers/{id}`, `PUT·DELETE /travelers/{id}/passport`) | |
| `place` | `Place` 엔티티(Overture 장소, 읽기 전용), `PlaceRepository`(숙소 좌표 주변 조회), `PlaceSearchService`(후보 · 근거 · 순위 · 선정), `PlaceRecommendationService`(공개 API `POST·GET /searches/{id}/versions/{no}/places`, V9 저장), `DevPlaceSearchController`(local 전용 `POST /internal/dev/place-search`), `PlaceWebSearchClient` → `Searxng…` / `Tavily…` / `Exa…` / `Mock…`, `PlaceSelectionClient` → `AgentPlaceSelectionClient` / `MockPlaceSelectionClient`, `ReviewLinkClient` → `KakaoReviewLinkClient` / `MockReviewLinkClient`, `PlaceImageClient` → `KakaoPlaceImageClient` / `MockPlaceImageClient`, `LinkPreviewClient` → `OpenGraphLinkPreviewClient` | |

아직 구현하지 않은 client 메서드는 `UnsupportedOperationException`을 던지고, 전역 예외 처리가 이를 `501 COMMON501`로 바꾼다.
테이블은 `V1__baseline.sql`이 비어 있고, 담당자가 `V2__*.sql`부터 추가한다(`ddl-auto: validate`).

### 공통 응답과 에러

모든 API는 `ApiResponse`로 감싼다.

```json
{ "isSuccess": true,  "code": "COMMON200",    "message": "성공했습니다.", "result": { ... } }
{ "isSuccess": false, "code": "MERCHANT409_1", "message": "품절된 상품입니다." }
```

- 성공: `return ApiResponse.onSuccess(result);`
- 실패: `throw new GeneralException(MerchantErrorCode.SOLD_OUT);` → `GlobalExceptionHandler`가 상태 코드와 응답을 만든다.
- 에러 코드는 `BaseErrorCode`를 구현한 도메인별 enum(`XxxErrorCode`)에 둔다. 코드 형식은 `{도메인}{HTTP 상태}_{번호}`(예: `PAYMENT422_1`).
- 검증 실패는 `COMMON400_1`이고, `result`에 `{필드: 메시지}`가 담긴다. 404·405 같은 Spring 기본 에러도 같은 형식으로 내려간다.

### 로그인 (Google)

```
FE ── Google Identity Services ──▶ ID 토큰(credential)
FE ── POST /auth/google {idToken} ──▶ core: Google 공개키로 서명·aud·iss·만료 검증
                                         → 사용자 찾기/가입 → access token(JWT 30분) + refresh token(미사용 3시간, 세션 최대 12시간)
                                         + user(profileCompleted 포함) + newUser
   user.profileCompleted = false → FE 회원 정보 입력(/signup)
FE ── PUT /users/me/profile {nickname, birthYear, gender, interests, agreements} ──▶ 저장, profileCompleted = true
FE ── Authorization: Bearer {accessToken} ──▶ 인증이 필요한 API
FE ── POST /auth/refresh {refreshToken} ──▶ 새 토큰 쌍 (refresh token은 1회용, 재사용되거나 동시에 쓰이면 그 사용자 것 전부 폐기)
                                         수명을 넘겼으면 AUTH401_4 → 다시 로그인
FE ── POST /auth/logout {refreshToken} ──▶ 그 세션의 refresh token 폐기 + 그 사용자의 access token 폐기
```

- 열린 경로: `/auth/**`, `/webhooks/**`, `/terms`, health, Swagger. `/internal/**`은 agent 전용이라 로그인 대신 `X-Internal-API-Key`를 요구한다(`InternalApiAccess`). 나머지는 모두 로그인이 필요하다.
- controller에서 로그인 사용자는 `@LoginUserId Long userId`로 받는다. OpenAPI 스펙에는 나오지 않는다(`SwaggerConfig`).
- 토큰이 없으면 `COMMON401`, 틀리거나 만료되거나 폐기됐으면 `COMMON401_1`.
- 설정: `GOOGLE_OAUTH_CLIENT_IDS`(Google OAuth 클라이언트 ID), `TRUPASS_JWT_SECRET`(32바이트 이상, prod 필수), `TRUPASS_ENCRYPTION_KEY`(DB 필드 암호화 키, base64 32바이트, prod 필수), 운영은 `TRUPASS_CORS_ALLOWED_ORIGINS`(FE 주소). 패스키 재확인은 `TRUPASS_PASSKEY_RP_ID`(스킴 · 포트 · 경로 없는 호스트), `TRUPASS_PASSKEY_ALLOWED_ORIGINS`(패스키를 받을 FE origin. CORS 허용 origin에도 있어야 하고 호스트가 RP ID와 같거나 그 하위여야 한다). 없으면 탈퇴 · 결제수단 변경 · 패스키 API가 `PASSKEY503_2`다.

#### 세션 수명

로그인 한 번으로 이어지는 세션은 두 한도 중 먼저 닿는 쪽에서 끝난다(#55). 둘 다 설정값이다.

| 한도 | 설정 (`trupass.auth.jwt.*`) | 기본 | 기준 |
| --- | --- | --- | --- |
| 미사용 만료 | `refresh-token-ttl` | 3시간 | 마지막 재발급(또는 로그인) 뒤 다시 재발급하지 않고 지난 시간 |
| 절대 만료 | `session-max-age` | 12시간 | 로그인한 뒤 지난 시간. 재발급해도 미뤄지지 않는다 |

- `refresh_tokens.session_started_at`이 세션 시작(로그인) 시각이다. 재발급하면 새 토큰이 이 값을 이어받는다. 값이 없는 옛 행은 `created_at`을 세션 시작으로 본다.
- `refresh_tokens.session_id`가 세션 식별자다. 로그인할 때마다 난수 16바이트(base64url 22자)로 새로 만들고, 재발급하면 새 토큰이 이어받는다. 값이 없는 옛 행은 재발급할 때 새 식별자를 받는다.
- 발급: refresh token의 `expires_at`은 `min(지금 + refresh-token-ttl, 세션 시작 + session-max-age)`, access token의 `exp`는 `min(지금 + access-token-ttl, 세션 끝)`이다. access token에는 `auth_time`(세션 시작, epoch 초)과 `sid`(세션 식별자) claim이 들어간다. "같은 세션인가"는 `sid`로만 가린다(`auth_time`은 초 단위라 같은 초에 한 두 로그인이 같은 값을 갖는다). `auth_time`은 세션이 얼마나 오래됐는지 잴 때만 쓴다.
- 미사용 만료는 재발급(refresh token)에만 걸린다. 이미 발급된 access token은 폐기되지 않는 한 자기 `exp`까지 쓸 수 있다. 기본값에서는 access token(30분)이 refresh token(3시간)보다 먼저 끝나 차이가 없고, `refresh-token-ttl`을 `access-token-ttl`보다 짧게 잡을 때만 미사용 만료 뒤에도 access token이 남는다.
- access token 검증은 `exp`에 시계 오차 60초를 허용한다(Spring Security `JwtTimestampValidator` 기본값, #55 전부터 같다). 그래서 세션 끝에 맞춰 잘린 access token도 세션 절대 만료 뒤 최대 60초까지 API를 통과한다. 재발급은 이 여유 없이 절대 만료 시각에 바로 거절한다.
- 응답(`tokens`)의 `accessTokenExpiresIn` · `refreshTokenExpiresIn` · `sessionExpiresIn`은 발급 시점에 실제로 남은 초(최소 1)다. `sessionExpiresIn`은 세션 절대 만료까지 남은 시간이다.
- 재발급 판정(`RefreshTokenService.consume`, 행을 잠근 뒤 이 순서):
  1. 이미 폐기된 토큰 → 재사용. 그 사용자 것 전부 폐기, `AUTH401_3`.
  2. 세션 절대 만료가 지났거나 60초 미만 남음(회전 하한) → `AUTH401_4`.
  3. 미사용 만료: `min(expires_at, created_at + refresh-token-ttl)`이 지남 → `AUTH401_4`.
- 한도는 저장된 `expires_at`만 믿지 않고 판정할 때 지금 설정으로 다시 계산한다. 그래서 이 기능 전에 발급된 14일짜리 토큰도 새 한도를 따르고, 마이그레이션(V13)은 기존 토큰을 폐기하지 않는다.
- 만료(`AUTH401_4`)로 거절할 때는 토큰을 폐기하지 않는다. 폐기하면 클라이언트가 같은 토큰으로 다시 시도했을 때 재사용 분기로 들어가 모든 기기가 로그아웃된다. `AUTH401_3`은 모르는 · 폐기된 · 재사용된 토큰에만 쓴다.
- `refresh-token-ttl` · `session-max-age`가 0 이하면 서버가 뜨지 않는다("0 = 무제한"이 아니다). `session-max-age`는 회전 하한(60초)보다 길어야 한다.
- 환경 변수로 바꾸려면 `TRUPASS_AUTH_JWT_REFRESH_TOKEN_TTL`, `TRUPASS_AUTH_JWT_SESSION_MAX_AGE`(예: `3h`, `12h`)를 쓴다.
- 테스트: `SessionLifetimeTest`(시계를 옮겨 가며 실제 DB로), `JwtPropertiesTest`(설정 검증).

#### access token 폐기 (Redis)

JWT는 서명·만료·발급자만 보므로, refresh token을 폐기해도 이미 발급한 access token은 만료(30분)까지 통과한다. 이를 막으려고 Redis에 사용자별 **기준 시각**을 둔다.

- 키 `auth:revoked-before:{userId}`, 값은 epoch 초, TTL은 access token 수명(30분). 이 시각 이하에 발급된(`iat <= 기준 시각`) access token은 `COMMON401_1`.
- 기록하는 때: 로그아웃(`RefreshTokenService.revoke`), refresh token 재사용 감지(`consume`), 회원 탈퇴(`onUserWithdrawn`). 사용자 단위라 로그아웃하면 다른 기기의 access token도 막히고, 그 기기는 자기 refresh token으로 재발급한다.
- 같은 초에 발급된 토큰도 거부한다(`<=`). `iat`가 초 단위라 폐기 전후를 가릴 수 없어서, 탈취자 토큰이 살아남는 쪽보다 정상 토큰이 401을 한 번 받고 재발급하는 쪽을 골랐다.
- 커밋 뒤에 쓴다(`AccessTokenRevokedEvent` → `@TransactionalEventListener(AFTER_COMMIT)`). 트랜잭션 안에서 쓰면 Redis 예외로 refresh token 폐기까지 롤백된다.
- Redis 장애 때는 통과시킨다(fail-open, WARN 로그). 도입 전과 같은 상태로 돌아갈 뿐 서비스는 멈추지 않는다. 그래서 타임아웃은 200ms로 짧게 두고, health에서 Redis는 뺐다(`management.health.redis.enabled: false`).
- Redis를 재시작하면 메모리가 비어 이미 폐기한 토큰이 다시 통과한다. 운영은 AOF(`--appendonly yes`, `redis-data` 볼륨)로 되살린다. 로컬은 저장하지 않는다.
- 검증 순서는 만료 → 발급자 → 폐기이고 `failOnError(true)`로 앞에서 실패하면 멈춘다. 기본값(`false`)은 끝까지 돌아서 만료된 토큰도 Redis를 읽는다.
- 구현: `global/security`의 `AccessTokenRevocationStore`(읽기·쓰기), `RevokedBeforeValidator`(JWT 검증 체인의 마지막).

#### refresh token 동시 재발급

같은 refresh token으로 `POST /auth/refresh`가 동시에 와도 한 건만 성공한다(#17).

- `consume`은 토큰 행을 `SELECT ... FOR UPDATE`(`findByTokenHashForUpdate`)로 읽는다. 뒤에 온 요청은 앞 요청이 커밋할 때까지 기다렸다가 "폐기됨"을 읽고 재사용 감지 분기로 간다.
- 재발급 · 재사용 감지 · 로그아웃은 토큰 행보다 회원 행을 먼저 잠근다(`UserService.lockUser`). 토큰 행만 잠그면 같은 회원의 다른 토큰으로 하는 재발급과 겹친다. 이미 쓴 토큰이 다시 와서 모두 폐기하는 동안 더 새 토큰으로 하던 재발급이 새 토큰을 커밋하면, 그 토큰은 폐기를 피해 살아남는다. 훔친 토큰으로 재발급을 되풀이하면 감지를 피할 수 있었다. 탈퇴도 회원 행을 먼저 잠그므로 순서가 같다.
- 동시에 온 두 번째 요청도 재사용(탈취)으로 본다. 그 사용자의 refresh token을 모두 폐기하고 기준 시각을 남기므로, 앞 요청이 받은 새 토큰 쌍까지 막힌다. 결제를 다루는 서비스라 탈취를 놓치는 쪽보다 정상 사용자가 다시 로그인하는 쪽을 골랐다. FE는 재발급을 한 번에 하나씩 보내므로 정상 사용자가 겪을 일은 드물다.
- 그래서 재발급(소비 → access token 생성 → refresh token 저장)은 `AuthService.refresh`의 한 트랜잭션이다. 새 refresh token이 따로 커밋되면 뒤 요청의 일괄 폐기를 피해 살아남는다. 외부 호출이 없어 규칙 6과 부딪히지 않는다. 로그인은 Google 검증 때문에 여전히 트랜잭션을 열지 않는다.
- 기준 시각(`now`)은 락을 잡은 뒤에 읽는다. 앞 요청의 access token은 커밋 전에 만들어지므로 그 발급 시각은 늘 기준 시각 이하가 된다.
- 기다리는 요청은 그동안 DB 커넥션을 쥐고 있다(Hikari 기본 10개). 재발급 트랜잭션은 수 ms라 지금은 문제 되지 않는다. 락 대기 시간 제한은 두지 않았다.
- 로그아웃(`revoke`)도 같은 토큰 행을 `findByTokenHashForUpdate`로 잠그고, 기준 시각을 잠금 뒤에 읽고, 그 토큰의 세션(`session_id`)에 남은 refresh token을 모두 폐기한다. 재발급이 먼저 잠그면 로그아웃은 재발급이 새 토큰 쌍을 커밋할 때까지 기다렸다가 그 새 refresh token까지 세션째 폐기하고, 그 access token도 기준 시각에 걸린다. 로그아웃이 먼저 잠그면 재발급은 폐기된 토큰을 읽고 재사용 분기(`AUTH401_3`)로 간다. 다른 기기(다른 세션)의 refresh token은 남는다.
- 세션 식별자가 없는 옛 행이 이미 회전된 상태로 로그아웃에 오면 이어진 토큰을 찾을 수 없어 그 사용자의 refresh token을 모두 폐기한다.
- 테스트: `RefreshTokenConcurrencyTest`(스레드 10개 동시 출발, 소비와 발급 사이를 일부러 늦춘 경우, 재발급과 로그아웃이 겹치는 경우, 다른 기기 세션 유지 포함).

### 회원 정보 입력 (가입 2단계)

Google 로그인 때 계정이 먼저 생기고(`newUser = true`), FE 회원 정보 입력 화면에서 `PUT /users/me/profile`을 보내면 가입을 마친다.
회원 정보 입력 화면으로 보낼지는 `newUser`가 아니라 **`user.profileCompleted`** 로 정한다. `newUser`는 처음 한 번만 true라서, 입력을 마치지 않고 나갔다가 다시 로그인한 사람을 놓친다.

| 칸 (FE 화면) | 필드 | 규칙 |
| --- | --- | --- |
| 이메일 | — | Google 계정의 것. 받지 않는다 |
| 닉네임 | `nickname` | 필수, 앞뒤 공백을 지우고 2~12자, 제어 문자 불가 |
| 출생 연도 | `birthYear` | 필수, 1900 ~ 올해 (올해보다 뒤면 `USER400_1`) |
| 성별 (선택) | `gender` | `FEMALE` · `MALE`, "선택 안 함"은 `null`(또는 생략) |
| 여행 관심사 (최대 3개) | `interests` | 0~3개. `FOOD` 미식·맛집, `SIGHTSEEING` 관광·명소, `SHOPPING` 쇼핑, `RELAXATION` 휴양·온천, `CULTURE` 문화·예술, `ARCHITECTURE` 건축·도시 산책, `NATURE` 자연·야외 활동, `THEME_PARK` 테마파크·체험 |
| 약관 | `agreements` | `termsOfService`(필수) · `privacyCollection`(필수)은 true, `marketing`(선택, 여행 혜택·알림 수신) |

- 칸이 틀리면 `COMMON400_1`이고 `result`에 `{칸: 메시지}`가 담긴다(예: `{"agreements.termsOfService": "필수 약관에 동의해야 합니다."}`).
- 같은 API로 설정에서 고친다(전체를 다시 보낸다). 같은 값을 다시 보내도 결과가 같고, `profileCompleted`는 처음 저장한 뒤로 계속 true다.
- 약관은 `user_agreements`에 동의한 시각 · 판(`version`)과 함께 남긴다. 같은 판에 이미 동의했으면 시각을 그대로 둔다. 선택 약관(`marketing`)을 false로 보내면 동의를 거둔 것으로 보고 지운다.
- `GET /users/me`와 로그인 응답의 `user`는 같은 형식(`Me`)이고, 위 값과 `agreements`(지금 유지 중인 마케팅 수신 동의 시각 `marketingAgreedAt` 포함), `profileCompleted`를 함께 준다.

### 약관 동의 이력

- `user_agreements`는 지금 상태, `user_agreement_histories`는 바뀐 기록이다. 동의하거나 거둘 때마다(회원 정보 입력·수정, 탈퇴) 한 줄씩 쌓고 지우거나 고치지 않는다. 같은 값을 다시 보내면 쌓지 않는다.
- 마케팅(여행 혜택·알림) 수신을 언제 동의하고 언제 거뒀는지 이것으로 증명한다. V4 이전에 받은 동의는 마이그레이션이 첫 기록으로 옮겼다.

### 약관 판(버전)

- 약관마다 지금 판을 `TermsType.currentVersion()`(지금은 모두 `v1`)에 둔다. 약관 내용을 바꾸면 FE 약관 화면과 함께 판을 올린다(코드 변경 · 배포).
- `user_agreements.version`은 회원이 동의한 판, `user_agreement_histories.version`은 그 줄에서 동의한 판(거둔 줄이면 거둔 동의의 판)이다(V20). V20 전에 받은 동의는 첫 판 `v1`로 채웠다.
- `GET /users/me`(와 로그인 응답의 `user`)의 `agreements.outdated`는 지금 판이 아닌 판에 동의한 약관, `agreements.reconsentRequired`는 회원 정보 입력을 마친 회원의 필수 약관 중 하나라도 `outdated`면 true다. 선택 약관만 바뀌면 재동의를 강제하지 않는다.
- 다시 동의하려면 `PUT /users/me/profile`로 그 약관을 true로 보낸다. 지금 판으로 바꾸고 동의 시각을 새로 남기며 이력에 한 줄을 더한다.
- `GET /terms`(로그인 없이 조회)는 약관마다 제목 · 필수 여부 · 지금 판을 준다. 약관 본문은 FE가 갖고 모달로 보여 준다.

### 회원 탈퇴 (`DELETE /users/me`)

- 행은 지우지 않는다(주문·서명 기록이 가리킬 수 있다). 개인정보(이메일·이름·사진·닉네임·출생 연도·성별·관심사)를 지우고 `withdrawn_at`을 채운다. 약관 동의는 모두 거둔 것으로 이력에 남긴다.
- `google_sub`를 `withdrawn:{id}`로 바꿔 Google 계정과의 연결을 끊는다. 같은 Google 계정으로 다시 로그인하면 새 회원으로 가입된다.
- `UserWithdrawnEvent`를 같은 트랜잭션에서 발행하고, auth(`RefreshTokenService`)가 받아 그 회원의 refresh token을 모두 폐기한다.
- 이미 발급한 access token은 인증 단계에서 `COMMON401_1`로 막힌다(위 "access token 폐기"). Redis 장애로 그 기록이 없을 때도 탈퇴한 회원으로 오는 요청은 서비스에서 `USER401_1`로 거절한다. FE는 401을 받으면 재발급을 시도하고, refresh token이 폐기돼 있어 로그아웃된다.
- 등록한 카드도 지운다. 결제사 호출은 탈퇴 트랜잭션에서 하지 않는다. 결제사가 멈춰 있어도 탈퇴는 끝난다.
  - 탈퇴할 때 `payment_customers.withdrawn_at`만 적고(`WithdrawnCardStore`), `WithdrawnCardEraser`가 1분마다(`trupass.payment.withdrawn-card-erase-interval`) 지울 카드를 찾는다. 카드가 아니라 고객에 적으므로, 탈퇴와 겹친 등록이 뒤늦게 저장한 카드도 지운다.
  - 결제사에서 결제 토큰(billing key)을 폐기한 뒤 토큰 · 카드사 · 끝 네 자리 · 유효기간을 비운다. 행은 남긴다(`mandates` · `checkouts`가 가리킨다). 탈퇴 전에 이미 삭제한 카드는 결제사를 부르지 않고 남은 정보만 비운다.
  - 결제사가 실패하면 1분 · 5분 · 30분 · 2시간 · 6시간 뒤에 다시 하고, 그 뒤로는 6시간마다 성공할 때까지 한다. 다섯 번째 실패부터 에러 로그(`withdrawn card token still not revoked`)를 남긴다.
  - 예약하거나 되돌리는 중인 주문(`IN_PROGRESS` · `COMPENSATING`)이 쓰는 카드는 주문이 끝난 뒤에 지운다. 주문 쪽이 `PaymentMethodUsage`를 구현해 답한다(결제 → 주문 의존을 만들지 않는다). 취소 · 환불은 결제 키로 하므로 기다리지 않는다.
  - 토큰을 발급한 결제사가 폐기했을 때만 지운다. Mock PG는 자기가 낸 모양이 아닌 토큰(토스 카드)의 폐기를 `PAYMENT502_1`로 거절한다. 결제사 설정을 토스로 되돌리면 이어서 지운다. 회원이 직접 카드를 지울 때도 같다.
  - 고객 키를 처음 만들 때는 회원 행을 잠근다(`UserService.lockActiveUser`). 탈퇴와 겹쳐도 탈퇴 표시가 없는 고객이 남지 않는다.
  - V31이 그 전에 탈퇴한 회원도 표시하므로, 배포한 뒤 첫 실행부터 그 카드도 한 번에 20장씩 지운다.
  - 결제 권한 서명 기록(`mandates`)과 결제 기록(`checkout_trips`)에 적힌 카드사 · 끝 네 자리는 거래 기록이라 남는다. 토큰은 없어 결제에 쓸 수 없다.

### 패스키 기기 이름

- `POST /passkeys/registration/verify`의 `deviceName`(선택, 100자 이하)을 `passkey_credentials.device_name`(V42)에 저장하고 `GET /passkeys`에 준다. 앞뒤 공백은 지우고, 비었으면 null이다.
- FE가 보낸 표시용 값이라 본인 확인이나 권한 판단에 쓰지 않는다. 동기화된 패스키는 다른 기기에서도 서명할 수 있으므로, 서명한 기기가 아니라 패스키를 등록한 기기의 이름이다.
- 결제 권한에 서명하면 그 패스키의 이름을 `mandates.passkey_device_name`에 복사한다. 패스키를 지워도 권한 증명서(`GET /mandates/{mandateId}`의 `passkeyDeviceName`)에 남는다. V42 전에 등록한 패스키와 결제 권한은 null이다.

### 패스키 초기화 (`/passkeys/reset`)

등록한 패스키를 모두 잃으면 탈퇴 · 카드 변경 · 승인을 할 수 없고, 새 패스키 등록에도 기존 패스키가 필요하다. 그때 쓰는 길이다.

1. `POST /passkeys/reset`: 방금(10분 이내) Google로 로그인한 세션만 받는다. 안내 메일을 발송 서비스가 받은 뒤에만 요청을 적고 앱 알림을 남긴다. 하루 3번까지다.
2. 72시간을 기다린다(`trupass.passkey.reset.wait-time`). 그동안 `DELETE /passkeys/reset`으로 취소할 수 있다. 등록한 패스키로 한 번이라도 서명하면 잃어버린 것이 아니므로 저절로 취소된다.
3. `POST /passkeys/reset/complete`: 7일 안에 다시 로그인해 끝낸다. 결제 권한 폐기 → 카드 삭제(결제사 포함) → 패스키 삭제 순이다. 결제사가 실패하면 패스키는 남고 다시 부르면 된다.

- 본인 확인은 Google 로그인뿐이다. Google 계정을 빼앗은 사람도 72시간 뒤에는 초기화할 수 있으므로, 예전 카드로 결제할 수 없게 카드와 결제 권한을 함께 없앤다. 예약 취소(환불은 원래 카드로 간다)와 탈퇴는 할 수 있게 된다.
- 마지막 패스키를 직접 지운 뒤 새로 등록할 때도 같은 규칙이다. 패스키가 하나도 없으면 방금 한 Google 로그인만으로 첫 패스키를 만들 수 있다. 그래서 저장하기 전에 남아 있는 결제 권한과 카드를 없애고 메일로 알린다(`OldCardRemover`). 결제사가 카드를 지우지 못하면 패스키도 만들지 않는다. 메일은 보내지 못해도 등록은 그대로 두고 다시 보내지 않는다.
- 같은 회원의 등록이 겹치면 하나만 된다(`PasskeyRegistrationStore`). 지울 카드를 고를 때와 저장할 때 회원 행을 잠그고 패스키 유무를 다시 본다. 결제사 호출은 잠금 밖에서 한다. 그사이 다른 등록이 끝났거나, 재확인에 쓴 패스키까지 모두 지워졌으면 `PASSKEY400_1`이다.
- 메일이 실제로 나가지 않는 설정(`clients.mail=mock`)에서는 주인이 알 길이 없어 닫혀 있다(`PASSKEY503_3`, `available=false`). local 프로필에서만 열고 1분만 기다린다.
- 요청 · 취소 · 완료는 `passkey_resets`(V29)에 남는다.

### 추천용 회원 성향

- `UserService.getTravelPreference(userId)`는 연령대(10살 단위, 연 나이 기준)와 여행 관심사만 준다. 출생 연도는 넘기지 않는다. 회원 정보 입력 전이면 비어 있다.
- 검색 조합 추천(`SearchRunner` → agent `POST /api/v1/trips/recommend`의 `trip.traveler_profile`)과 AI 장소 선정(`PlaceRecommendationService` → agent `POST /api/v1/places/select`의 `traveler_profile`)에 싣는다. 관심사는 enum 이름이 아니라 화면 문구(`TravelInterest.getLabel()`, 예: "건축 · 도시 산책")로 넘겨 AI가 코드표 없이 읽는다.
- 회원 정보 입력 전(연령대도 관심사도 없음)이면 필드를 빼고 보낸다. 읽지 못하면(검색 도중 탈퇴 등) 성향 없이 추천하고 검색 · 장소 추천을 실패시키지 않는다. 로컬 확인용 추천(`/internal/dev/*`)은 회원이 없어 싣지 않는다.
- AI에게 넘기는 후보는 1순위 항공과 일정이 같은 항공 최대 8건(추천 → 더보기 순)과 숙소 최대 15곳이다. 숙소는 1순위 항공의 추천 3곳, 더보기 7곳, 취향 숙소 최대 5곳이다.
- 취향 숙소(`StayTaste`)는 추천 · 더보기에 없는 숙소에서 고른다. 숙소 조건 문구의 조식 · 환불 · 성급 · 유형과 여행 목적의 유형을 먼저 보고, 그다음 관심사(지금은 "휴양 · 온천"만)를 본다. 유형은 공급사 데이터에 없어 숙소 이름으로 추정하고, "역 근처"처럼 확인할 수 없는 조건은 넘어간다. 예산을 말했으면 예산 안에서만 고른다. 회원별 가중치는 없다.
- 취향 숙소는 결과 화면 순위, 기본 조합, 자동 결제 대상을 바꾸지 않는다. AI가 조합에 쓴 곳만 `search_stay_offers`에 저장하고 `search_flight_stays`에는 넣지 않는다.
- AI 추천 조합은 `GET …/offers`의 `aiPicks`로 준다(FE의 "취향 반영" 탭). 조합마다 이유, 합계, 예산과의 차이(`budgetGap`)가 있다. 취향 숙소는 순위 목록에 없을 수 있어 숙소 정보를 조합 안에 모두 담는다. 탭을 바꾸는 것만으로는 선택한 조합이 바뀌지 않고, 고르면 `PUT …/combination`으로 바꾼다.
- `aiPicks.status`는 `READY`(조합 있음) · `FAILED`(만들지 못함) · `NO_TASTE`(숙소 조건 · 여행 목적 · 관심사가 모두 없음)다. `NO_TASTE`면 AI 조합 추천을 부르지 않는다. 연령대만 있어도 `NO_TASTE`다. 검색할 때 `search_versions.ai_pick_status`에 저장해, 나중에 관심사를 등록해도 예전 결과의 상태는 바뀌지 않는다.
- AI 조합 추천이 실패하거나 쓸 조합이 없어도 검색은 `COMPLETED`로 끝난다. 순위와 기본 조합은 core 규칙으로 정하고, `notices`에 AI 추천을 만들지 못했다는 안내를 넣는다. 자동 결제도 기본 조합으로 이어진다. 문장 해석(`/trips/plan`)이 실패하면 검색도 실패한다.
- 프롬프트 규칙: 문장 조건(체험 문장 · 수정 요청 · 숙소 선호 · 예산)과 부딪히면 문장 조건이 먼저다. 연령대는 이동 부담 · 숙소 성격을 가늠하는 데만 쓰고 추천 문구에 나이 · 연령대를 쓰지 않는다. 장소 선정의 `phrases`에는 관심사를 넣지 않는다(요청에 쓰인 말만).
- agent 모델은 모르는 칸을 422로 거절하므로(`extra='forbid'`), 필드를 바꿀 때는 core와 agent를 함께 배포한다.

### 검색 진행 과정

- 검색하는 동안 한 일을 `GET …/progress`의 `activities`로 준다(예: "하루 늦게 떠나는 일정을 찾는 중입니다."). 오래된 것부터이고, 화면은 `text`를 그대로 보여 준다. 끝난 검색에도 남는다.
- 문장은 core가 정한 틀로 만든다. AI가 쓴 글은 넣지 않는다.
- `SearchActivityLog`가 `search_activities`에 저장한다. 취소하거나 끝난 검색에는 적지 않고, 저장하지 못해도 검색은 계속한다. 읽지 못하면 `activities`만 빈 배열로 주고 상태는 그대로 준다.
- AI 조합 추천과 예산 대안 찾기는 동시에 돌아서, 두 일의 문장은 섞여 나올 수 있다.
- 화면의 4단계는 지금처럼 `progressStep`으로 나눈다. 과정 문장으로 단계나 상태를 판단하지 않는다.

### 부족한 조건 되묻기

- `POST /searches`에 `askBack: true`를 보내면, 목적지나 여행 날짜를 알 수 없을 때 실패로 끝내지 않고 `NEEDS_INPUT`으로 멈춘다. 보내지 않으면 지금처럼 `FAILED`(`SEARCH422_*`)다. 수정 요청(`POST /searches/{id}/versions`)은 처음 검색의 설정을 이어받는다.
- 묻는 경우: 목적지가 없거나 지원하지 않는 도시일 때, 출발일이 없거나 지났을 때, 돌아오는 날이 출발일보다 늦지 않을 때. 이때 돌아오는 날과 인원도 비어 있으면 함께 묻는다. 그 둘만 비어 있으면 묻지 않고 기본값(2박 3일 · 1명)으로 검색한다. 인원이 9명을 넘거나 출발지와 목적지가 같으면 묻지 않고 실패로 끝낸다.
- 질문은 `GET …/progress`의 `questions`로 준다. `DESTINATION` · `DATES` · `TRAVELERS` 순으로 최대 3개다. 문장과 선택지는 `SearchQuestionPlanner`가 규칙으로 만들고 AI를 부르지 않는다. 날짜 선택지는 금요일에 떠나는 2박 3일이고, 당일 출발은 권하지 않는다.
- AI가 해석한 조건은 `search_versions.pending_requirements`, 질문은 `pending_questions`에 JSON으로 저장한다.
- 답은 `POST /searches/{searchId}/versions/{versionNo}/answers`로 도시 코드, 날짜, 인원을 값으로 받는다. 저장해 둔 조건에 합쳐 같은 버전을 `IN_PROGRESS`로 되돌리므로, AI로 문장을 다시 해석하지 않고 하루 검색 횟수에도 세지 않는다. 돌아오는 날이나 인원을 비우면 기본값으로 검색한다.
- 답을 합쳐도 검색할 수 없으면 `SEARCH422_*`로 거절하고 계속 답을 기다린다. 답을 기다리는 검색이 아니면 `SEARCH409_3`, 다른 검색이 진행 중이면 `SEARCH409_1`이다.
- 답한 내용은 `answer_text`에 글로 남긴다. 수정 요청은 문장을 다시 해석하므로, 이 글을 문장이나 수정 요청 뒤에 덧붙여 답한 조건을 잃지 않게 한다.
- 질문하고 30분이 지나면 답할 수 없고(`SEARCH410_1`), `UnansweredSearchExpirer`가 1분마다 찾아 같은 코드로 `FAILED` 처리한다.
- `NEEDS_INPUT`은 진행 중으로 세지 않는다. 기다리는 동안 새 검색을 시작할 수 있고, 서버가 다시 떠도 그대로 남는다. `POST …/cancel`로 취소할 수 있고, 수정 요청을 보내면 기다리던 버전은 취소된다. 최근 검색(`GET /searches`)에서 다시 열 수 있다.
- 자동 결제를 켠 검색은 `askBack`을 보내도 되묻지 않는다.

### 예산을 넘으면 대안 찾기

- 결과(더보기 포함)에 예산 안 조합이 하나도 없으면 `BudgetAlternativeFinder`가 날짜를 바꿔 다시 찾는다. 예산을 말하지 않았거나 예산 안 조합이 있으면 찾지 않는다.
- 바꿀 수 있는 것은 하루 일찍 떠나기, 하루 늦게 떠나기, 1박 줄이기다. 오늘이나 지난 날 떠나는 일정과 숙박이 없어지는 일정은 뺀다.
- 무엇을 어떤 순서로 바꿀지는 AI가 문장(되묻기 답과 수정 요청 포함)을 보고 고른다(agent `POST /api/v1/trips/next-actions`). "연차라 날짜는 고정"처럼 바꾸면 안 된다고 하면 빈 목록이 오고, 대안을 찾지 않는다. AI는 고르기만 하고 검색과 금액 계산은 core가 한다.
- AI가 실패하거나 6초(`CHOICE_LIMIT`) 안에 고르지 못하면 하루 앞뒤로 옮기기 → 1박 줄이기 순서로 찾는다. 이때는 여행자가 바꾸면 안 된다고 한 날짜도 찾을 수 있다.
- 이어지는 하루 앞뒤는 동시에 찾고, 앞 차례에서 찾으면 멈춘다. AI가 고르는 시간까지 모두 합쳐 20초까지만 찾고, AI 조합 추천과 동시에 돈다.
- 원하는 출발 시간대와 숙소 평점 하한은 그대로 지킨다. 유료 공급사(Ignav, SerpApi)는 저장해 둔 결과만 쓴다(`requestedDates=false`).
- 실패하거나 시간이 지나면 그때까지 찾은 것만 준다. 대안을 못 찾아도 검색은 `COMPLETED`다.
- 요청한 날짜의 조합은 예산을 넘어도 `flights`로 그대로 준다. 항공과 합쳐 예산 안인 숙소가 하나도 없으면 평점 대신 싼 순서로 추천한다. 기본 조합과 자동 결제 대상도 이 순서를 따른다.
- 화면은 `flights` → `alternativesNotice` → `alternatives` 순서로 보여 준다. 대안이 없으면 `alternativesNotice`는 null이다.
- 대안은 `GET …/offers`의 `alternatives`로 싼 순서로 최대 2개 준다. 기본 조합은 바꾸지 않고, 사용자가 고르면 `PUT …/combination`으로 바꾼다. 하루 검색 횟수에 세지 않는다.
- `search_alternatives`에 저장한다. 항공과 숙소는 `search_flight_offers`(`result_rank` 없음)와 `search_stay_offers`에 key `AF1` · `AS1`부터 넣고, 순위 목록에는 넣지 않는다.
- 자동 결제를 켜고 시작한 검색은 찾지 않는다. 기본 조합으로 바로 결제를 준비하기 때문이다.

### 여행자 정보 (탑승객 · 투숙객)

결제 확인 화면(FE `/pay/checkout`)의 [탑승객 · 투숙객]에 쓴다. 회원이 본인과 동반자를 미리 등록해 두고, 결제할 때 검색 인원 수만큼 고른다.

| API | 하는 일 |
| --- | --- |
| `GET /travelers` | 목록(본인 먼저, 나머지는 등록 순)과 최대 인원 `maxCount` |
| `POST /travelers` | 등록(201). 여권 정보는 함께 보내도 되고 나중에 넣어도 된다 |
| `PUT /travelers/{travelerId}` | 기본 정보(본인 여부 · 한글 이름 · 영문 이름 · 생년월일 · 성별 · 국적) 전체 수정. 여권은 그대로 |
| `PUT /travelers/{travelerId}/passport` | 여권 정보(번호 · 만료일 · 발급 국가) 넣기 · 바꾸기 |
| `DELETE /travelers/{travelerId}/passport` | 여권 정보 지우기. 이미 없어도 성공 |
| `DELETE /travelers/{travelerId}` | 여행자 지우기 |

- 여권은 기본 정보와 따로 바꾼다. 응답은 여권번호를 끝 4자리만 보이므로(`*****5678`), 한 요청에 넣으면 FE가 수정할 때마다 번호를 다시 받아야 한다.
- 영문 이름 · 여권번호 · 국가 코드는 앞뒤 공백을 지우고 대문자로 바꿔 저장한다. 영문 이름은 영문 · 공백 · 하이픈만, 여권번호는 영문 · 숫자 6~20자, 국가는 두 글자 코드(ISO 3166-1 alpha-2, JDK 국가 목록과 대조해 `ZZ`처럼 없는 코드는 거절)다. 칸이 틀리면 `COMMON400_1`.
- 날짜는 한국 날짜로 본다. 생년월일은 1900-01-01부터 오늘까지(`TRAVELER400_1`), 여권은 만료일 당일까지 유효하다(`TRAVELER400_2`). 여행 날짜 기준 남은 유효기간은 주문을 만들 때 본다(`CHECKOUT400_4`).
- 여권번호는 `EncryptedStringConverter`(AES-GCM)로 암호화해 넣는다. 여권 세 칸은 함께 있거나 함께 비어 있다(`ck_travelers_passport`). 로그에 남지 않게 여권 요청 · 값 객체의 `toString()`도 번호를 가린다.
- 본인은 한 명만 둔다(`TRAVELER409_1`). 저장 전에 확인하고, 동시에 두 요청이 통과하면 부분 유니크 인덱스 `uk_travelers_user_self`가 하나를 막아 같은 코드로 바꾼다.
- 최대 10명(`TRAVELER409_2`). 저장 전에 세기만 해서 동시에 등록하면 한두 명 넘을 수 있다. 남용을 막는 한도라 잠그지 않았다.
- 남의 여행자는 없는 것으로 본다(`TRAVELER404_1`). 쓰기(등록 · 수정 · 여권)는 탈퇴한 회원이면 `USER401_1`이다.
- 쓰기(등록 · 수정 · 여권)는 `UserService.lockActiveUser`로 회원 행을 잠근 뒤 탈퇴 여부를 본다. 탈퇴(`UserService.withdraw`)도 같은 행을 먼저 잠근다. 그래서 등록이 먼저면 탈퇴가 기다렸다가 새 여행자까지 지우고, 탈퇴가 먼저면 등록이 기다렸다가 `USER401_1`로 거절된다(탈퇴 뒤에 개인정보가 남지 않는다).
- `@DynamicUpdate`로 바뀐 열만 UPDATE한다. 기본 정보 수정과 여권 변경이 동시에 와도 한쪽이 읽은 때의 값으로 다른 쪽 변경을 되돌리지 않는다.
- 탈퇴하면 `UserWithdrawnEvent`를 받아 그 회원의 여행자를 모두 지운다(사용자는 soft delete라 CASCADE가 돌지 않는다).
- 지우면 행을 지운다(soft delete가 아니다). 주문(checkout)은 예약할 때의 이름 · 여권 값을 자기 행에 복사해 두고 `travelers`를 참조하지 않는다. 주문 쪽을 만들 때 이 규칙을 지킨다.
- 패스키 재확인은 걸지 않았다. 번호 전체를 내려주지 않고, 결제는 어차피 패스키로 승인한다.

### 장소 추천 검색 (숙소 위치와 추천 장소 화면)

조합을 고른 다음 화면(FE `/places`)에 쓸 장소 검색의 기반이다. 유료 검색 없이 세 층을 쌓는다.

| 층 | 무엇 | 쓰는 범위 |
| --- | --- | --- |
| 장소 DB | Overture Maps Places를 도시 범위로 적재한 `places`(V8). [`tools/place-ingest`](../tools/place-ingest/README.md)로 넣는다 | 저장·가공·AI 입력 모두 가능(CDLA-Permissive-2.0 · Apache-2.0 · CC0). 화면에 출처 표기 |
| 웹 근거 | `PlaceWebSearchClient`(searxng · tavily · exa · mock). 검색 API가 준 제목·발췌·링크 | 이름 대조(언급 수)에 쓴다. LLM에는 `usage = AI_INPUT`만 넘긴다(타베로그·레딧·네이버·SNS는 `LINK_ONLY`) |
| 표시 전용 후기 | `ReviewLinkClient`(kakao · mock). 블로그 제목·썸네일·링크 | 화면에만 그대로 보여 준다. LLM 입력·순위 계산·오래 저장하기에 쓰지 않는다(카카오 데브톡 답변). 같은 검색어의 결과는 DB가 아니라 서버 메모리에만 두고 다시 쓴다(`review-cache-ttl`, 기본 48시간). 저장한 후기를 `review-ttl`(24시간) 뒤 다시 찾을 때도 메모리에 남아 있으면 검색 API를 다시 부르지 않으므로, 화면의 후기·사진은 최대 `review-ttl + review-cache-ttl` 전 결과일 수 있다 |
| 표시 전용 대표 사진 | `PlaceImageClient`(kakao · mock, `review-link`를 따른다). 이미지 검색 첫 결과의 사진·썸네일·문서 링크(V12) | 후기와 같이 화면에만 보여 주고 후기를 다시 찾을 때 함께 바꾼다. 검색이 실패하면 지운다(오래된 사진을 남기지 않는다). 같은 검색어의 결과는 후기처럼 서버 메모리에만 둔다(`review-cache-ttl`) |
| 사진 없는 장소의 지도 사진 | `PlaceMapPhotoClient`(google, `GOOGLE_PLACES_API_KEY`가 있을 때만). 이미지 검색도 후기 썸네일도 없는 장소만, 응답을 만들 때 `PlaceMapPhotoFinder`가 장소 ID → 첫 사진 → 사진 주소 순서로 찾는다 | 사진 주소는 DB에 저장하지 않고 서버 메모리에 10분만 둔다(장소 ID만 DB에 30일). 유료 호출은 월 900 · 일 100회 한도(`google_place_photos`)를 넘지 않고, 화면에는 "Google Maps" 출처를 보인다(`photoSource = GOOGLE_MAPS`). 실패하거나 3초를 넘기면 사진 없이 응답한다 |

`PlaceSearchService`의 흐름:

1. 숙소 좌표 주변 후보를 묶음별로 읽는다(명소 3km, 음식점 도보 10분, 쇼핑 2km 안에서 기본 점수 순). 후보 주소에서 숙소 동네 이름(上野, 天神, 難波)을 뽑는다.
2. 웹 검색어를 만든다: 요청 문장(한국어), 요청 낱말의 일본어(東京 上野 美術館 建築), 동네 명소·음식 추천(東京 上野 観光 おすすめ). 일본어 글에는 일본어 장소 이름이 나와서 이름 대조가 된다.
3. 근거 제목·발췌에 후보 이름이 나오는지 문자열로 대조한다(NFKC, 공백·문장부호 제거, 짧은 이름·일반 명사 제외).
4. 점수 = 기본(신뢰도·출처 수·웹사이트) + 분류 가중치 + 거리 + 웹 근거(1건 0.5, 최대 3건) + 요청 낱말(0.5). 같은 이름이 300m 안에 또 있거나, 같은 분류의 명소가 60m 안에 또 있으면 하나만 남긴다(음식점·쇼핑은 한 건물에 여러 곳이 붙어 있어 이름으로만 본다). 멀리 떨어진 여러 지점이 함께 쓰는 체인 이름은 대조에 쓰지 않는다.
5. 요청 맞춤(요청 낱말과 맞는 분류) · 많이 찾는 명소(2km) · 주변 음식점(도보 5분) · 쇼핑(1.5km)으로 나눈다. 웹 근거에 이름이 나온 곳은 넓힌 범위(3km · 10분 · 2km)까지 넣고, 묶음 설명에 넓힌 범위를 적는다.
6. 묶음마다 점수 상위 12곳을 agent(LLM)에 보내 고르게 한다(`PlaceLlmSelector`, 아래). 실패하면 5의 점수 순 결과를 쓴다.
7. 고른 장소마다 "도시 한국어 이름"(LLM이 붙인 이름, 없으면 현지 이름)으로 후기를 찾고, 썸네일이 없으면 원문 `og:image`를 읽는다. 이미지는 내려받지 않고 주소만 넘긴다.

- 웹 검색·AI 선정·후기 검색이 실패해도 장소 데이터만으로 결과를 내고 `notices`에 적는다. 외부 호출은 트랜잭션 밖에서 한다(규칙 6).
- `OpenGraphLinkPreviewClient`는 검색 결과가 준 임의의 주소를 서버가 여는 것이라 SSRF를 막는다(http·https와 기본 포트만, 사설·루프백·링크 로컬 주소로 풀리는 호스트 거부, 리다이렉트를 직접 따라가며 다시 검사, HTML 앞 256KB만).
- 로컬 확인용 `POST /internal/dev/place-search`는 `engine`을 바꿔 가며 같은 입력으로 엔진을 비교한다(`"llm": false`면 점수 순만).

#### AI 장소 선정 (agent `POST /api/v1/places/select`)

LLM은 장소를 지어내지 않고 core가 보낸 후보 안에서만 고른다.

| 보내는 것 | 받는 것 |
| --- | --- |
| 도시 · 동네 이름, 체험 문장, 장소 수정 요청(최근 5개를 번호를 붙여 오래된 것부터, 1,000자를 넘으면 오래된 것부터 뺀다), 묶음별 후보(`P1`, `P2` …, 이름 · 분류 · 거리 · 이름이 나온 근거 번호), `AI_INPUT` 근거의 제목 · 발췌(최대 30건), 묶음당 고를 수, 회원 성향(연령대 · 관심사 문구, 있을 때만) | 요청 구절(`phrases`), 동네 한국어 이름, 고른 장소(`key` · 묶음 · 한국어 이름 · 종류 · 한 줄 이유 · 맞는 구절 · 이유에 쓴 근거 번호) |

- 좌표 · 주소 · 점수 · `LINK_ONLY` 근거(제목 포함) · 카카오 후기는 보내지 않는다.
- agent(`keep_valid`)와 core(`PlaceLlmSelector.validate`)가 같은 규칙으로 한 번씩 거른다: 보낸 적 없는 key · 묶음, 앞 묶음에서 이미 고른 장소, 묶음 한도 초과, 보낸 적 없는 근거 번호, `phrases`에 없는 구절을 버리고 글자 수를 자른다. 남는 장소가 없으면 실패로 보고 점수 순으로 고른다.
- 요청 맞춤은 맞는 곳이 없으면 비워 둔다(LLM 판단). 명소 · 음식점 · 쇼핑 중 LLM이 한 곳도 고르지 않은 묶음은 점수 순으로 채운다. LLM이 비운 종류 · 이유는 분류 표(`PlaceKinds`)와 규칙 문장("웹 검색 결과 2건에 나온 미술관", "숙소에서 도보 5분 거리의 라멘집")으로 채운다.
- 요청 · 응답 JSON은 `core/src/test/resources/fixtures/place/agent_place_select_*.json`에 고정해 두고 core(`AgentPlaceSelectionClientTest`)와 agent(`test_places.py`) 테스트가 같은 파일을 읽는다.
- agent 설정(LLM 순서 · 키 · 캐시)은 검색 추천과 같다. core는 `trupass.places.selection-timeout`(20초)을 넘으면 점수 순으로 고른다.

#### 공개 API와 저장 (V9)

- `POST /searches/{searchId}/versions/{versionNo}/places`: 검색 쪽 `SelectedStayFinder`로 지금 고른 조합의 숙소(이름 · 좌표)와 체험 문장을 읽는다(장소 도메인이 검색 리포지토리를 직접 쓰지 않는다, 규칙 4). 숙소 좌표가 없으면 `PLACE422_2`, 장소 데이터가 없는 도시면 `PLACE422_1` · `PLACE404_1`이다. 그다음 순서로 진행한다.
  1. 같은 검색 버전을 이미 만들고 있으면 `PLACE409_1`(Redis `place:busy:{searchVersionId}`, 2분 뒤 저절로 풀림, 요청마다 다른 토큰으로 내가 건 잠금만 푼다, 장애 때 통과). 두 번 누르거나 탭 두 개에서 보내도 웹 검색 · AI가 두 번 돌지 않는다. Redis가 늦어 잠금 응답을 못 받고 통과시킨 경우에도 같은 토큰으로 풀어서, 실제로는 걸렸던 잠금이 다음 요청을 막지 않는다.
  2. 하루 횟수(`trupass.places.daily-limit`, Redis `place:rate:{userId}:{yyyyMMdd}`, 장애 때 통과)를 센다. 위의 거절은 세지 않는다.
  3. 수정 요청을 앞서 보낸 수정 요청에 이어 붙여(항공 · 숙소 선택은 그대로) 위 흐름을 돌리고 저장한다. 실제로 쓴 수정 요청(최근 5개, 1,000자 안)을 행에 남기고 응답 `revisions`로 보여 준다.
- `GET …/places`: 마지막 추천. 그 뒤 조합의 숙소를 바꿨으면 `hotel.current = false`다.
- `GET …/places/map-info`: 마지막 추천의 장소마다 Google Maps 평점(Place Details)과 숙소에서 실제 길로 걸어가는 시간(Routes API)을 준다.
  - 유료이고 약관상 저장할 수 없어 추천 응답과 나눴다. 화면이 장소를 보여 줄 때 한 번 부르고, 서버는 DB에도 메모리에도 두지 않는다. 오래 두는 것은 장소 ID뿐이다(사진과 같은 30일 캐시).
  - 응답은 언제나 성공이다. 키가 없거나 한도(`trupass.places.google-map-info`)가 찼거나 3초 안에 못 받은 값은 비우고, 화면은 추천 응답의 어림값("도보 약 8분", 직선거리 × 1.3)을 그대로 쓴다. 후보 고르기 · 순위도 어림값으로 한다.
  - 화면은 `attribution`("Google Maps")과 도보 시간을 보여 줄 때의 `walkNotice`(베타 안내)를 함께 보여야 하고, Google이 아닌 지도와 같이 쓰지 않는다(약관).
- 저장: `place_recommendations`(검색 버전마다 `recommendation_no` 1, 2, 3 …, 기준 숙소 · 동네 · 적용한 수정 요청 · 구절 · 선정 방식 · 안내. 숙소 좌표는 공급사가 준 것만 적고 Google Places로 찾은 좌표는 `null`로 두어 응답할 때 위치 검색 캐시에서 채운다, V11) → `place_recommendation_groups` · `place_recommendation_items`(고른 때의 이름 · 좌표 · 이유를 그대로, `places`를 참조하지 않는다) · `place_recommendation_sources`(근거 제목 · 링크, 발췌는 두지 않는다) · `place_recommendation_reviews`.
- 표시 전용 후기는 `reviews_expire_at`이 지나면 `GET`에서 지우고 다시 찾는다. 다시 찾을 시각은 모두 찾았으면 `trupass.places.review-ttl`(24시간) 뒤, 실패한 장소가 있으면 10분 뒤다(실패한 장소는 오래된 후기를 남기지 않고 비운다). 동시에 여러 `GET`이 와도 `UPDATE … WHERE reviews_expire_at <= now`로 차례를 잡은 요청 하나만 다시 찾고, 나머지는 저장된 후기를 그대로 보여 준다. 후기를 바꿀 때는 추천 행을 잠근다.
- "후기 검색에 실패한 장소가 N곳 있습니다" 안내는 저장하지 않고 마지막으로 찾았을 때의 실패 수(`review_failures`)로 그때그때 만든다. 다시 찾아 성공하면 사라진다. `GET`은 추천 행 · 항목 · 후기를 한 스냅샷(REPEATABLE READ, 읽기 전용)에서 읽어 안내와 후기가 어긋나지 않는다.
- 수정 요청에 제어 문자(줄바꿈 · 탭 제외)가 있으면 잠금 · 횟수 전에 400이다. 웹 검색 결과 · LLM 출력에 섞인 NUL은 저장 전에 뺀다(PostgreSQL 글 칸에 넣을 수 없다).
- 같은 버전에 동시에 저장해 추천 번호가 겹치면(잠금을 못 건 Redis 장애 때) 한 번 더 시도하고, 또 겹치면 `PLACE409_1`이다. 번호 말고 다른 무결성 오류는 그대로 둔다(제약 이름 `uk_place_recommendations_no`로 가린다).

## 4. 왜 이 구조인가

| Trupass의 특징 | 구조에서 해결하는 방법 |
| --- | --- |
| 외부 상대가 바뀐다 (Mock 판매자 → Duffel, Mock PG → 토스, 로컬 파일 → S3) | `client/` 인터페이스. 설정만 바꾸면 구현체가 바뀌고 service 코드는 그대로 |
| 품절·타임아웃 같은 실패 경로를 테스트해야 한다 | 일부러 실패하는 Mock 구현체를 끼워서, 실제 API 없이 되돌리기 로직을 검증 |
| 사용자 결제와 판매자 정산은 상대도, 실패 방식도 다르다 | `payment`(사용자 ↔ Trupass)와 `merchant`(Trupass ↔ 판매자)로 분리 |
| AI 응답은 느리고 불안정하다 | `search`와 `place`에서만 AI를 부르고, 결제 흐름(`checkout`)과 분리 |

### client 설정

```yaml
trupass:
  clients:
    merchant: mock          # mock | supplier (항공 Duffel · 숙소 LiteAPI)
    payment: mock           # mock | toss
    audit: localfile        # localfile | s3 (s3면 trupass.audit.s3.bucket 필요)
    mail: mock              # mock | ses (ses면 trupass.documents.mail.from 필요)
    place-web-search: mock  # mock | searxng | tavily | exa
    review-link: mock       # mock | kakao (장소 대표 사진도 같이 고른다)
    place-selection: agent  # agent | mock
```

환경 변수로는 `TRUPASS_CLIENTS_MERCHANT=supplier`처럼 바꾼다. 값은 enum이라 오타가 있으면 애플리케이션이 뜨지 않는다.
구현체 연결은 `global/config/ClientConfig` 한 곳에서만 한다.

## 5. agent 구조

```
agent/
├── pyproject.toml         의존성 (uv로 관리)
├── src/trupass_agent/     실행 입구 (`trupass_agent.main:app`), 문장을 읽는 ADK 에이전트, 환경 변수
├── trupass-ai/app/        실제로 일하는 코드
│   ├── api/               HTTP 입구 (여행 문장 · 조합 추천 · 바꿀 조건 고르기 · 장소 선정)
│   ├── services/          모델 호출(Gemini · Claude), 넘기기, 추천, 예산 계산
│   ├── prompts/           모델에 주는 지시문 (Markdown)
│   ├── domain/            입출력 형식과 검증 규칙
│   └── core/              설정, 캐시, 제한 시간, 문장 보관
├── trupass-ai/evals/      추천 품질 평가 (손으로 실행한다. CI에서는 모델을 부르지 않는다)
└── tests/                 (`trupass-ai/tests`에도 있다)
```

### core와 agent가 주고받는 것

부르는 쪽은 언제나 core다. agent는 core를 부르지 않는다.

| core가 부르는 곳 | 하는 일 | 실패하면 |
| --- | --- | --- |
| `POST /api/v1/trips/plan` (`search`) | 세 문장을 검색 조건으로 바꾼다 | 검색을 실패로 끝낸다 |
| `POST /api/v1/trips/recommend` (`search`) | core가 추린 후보 안에서 취향에 맞는 조합을 고르고 이유를 적는다 | 추천 조합 없이 검색을 끝낸다. 순위와 기본 조합은 core 규칙으로 정한다 |
| `POST /api/v1/trips/next-actions` (`search`) | 예산 안 조합이 없을 때 바꿔도 되는 조건(하루 일찍 · 하루 늦게 · 1박 줄이기)을 고른다 | 하루 앞뒤로 옮기기 → 1박 줄이기 순서로 찾는다 |
| `POST /api/v1/places/select` (`place`) | core가 추린 장소 가운데 고르고 한 줄 이유를 적는다 | 점수 순으로 고른다 |

- agent는 **외부 상품 · 결제 API(Duffel, 토스 등)를 부르지 않는다.** 모델(Gemini · Claude)만 부르고, 상품은 core가 찾아서 넘긴다.
- agent는 **금액을 만들거나 바꾸지 않는다.** 후보의 번호를 고르고, 금액은 core가 확정한다.
- 두 서버는 같은 키(`INTERNAL_API_KEY`)를 `X-Internal-API-Key` 헤더로 확인한다. core의 `/internal/**`도 이 키가 있어야 하고, 서버에 키가 없으면 모두 거절한다. local만 키 없이 연다. 운영 환경에서는 외부에 열지 않는다(`infra/caddy/Caddyfile`).
- agent의 `CoreClient`(`src/trupass_agent/tools`)와 core의 `/internal/tools/*`는 agent가 상품을 직접 찾게 할 때를 위해 남겨 둔 것이다. 지금은 테스트에서만 쓴다.
- agent가 주고받는 JSON 필드는 snake_case다. core는 `AgentClientReqDTO` · `AgentClientResDTO` · `PlaceClientReqDTO` · `PlaceClientResDTO`의 `@JsonProperty`로 맞춘다. core가 화면에 주는 응답은 camelCase다.

## 6. 규칙

1. controller는 service만 부른다. repository와 client를 직접 부르지 않는다.
2. 외부 API는 `client/` 인터페이스로만 부른다. service에서 `RestClient`를 직접 쓰지 않는다.
3. client 구현체(`TossPaymentClient` 등)는 `global/config`에서만 연결한다. 다른 곳에서 직접 import하지 않는다.
4. 다른 도메인의 기능이 필요하면 그 도메인의 service를 부른다. 남의 repository는 쓰지 않는다.
5. 상태를 바꾸는 외부 호출에는 멱등키(`{주문번호}:{판매자}:{단계}`)를 붙인다. 재시도할 때도 같은 키를 쓴다.
6. DB 트랜잭션 안에서 외부 API를 부르지 않는다. 순서는 "상태 저장 → 외부 호출 → 결과 저장"이다.

1~3번은 ArchUnit 테스트(`core/src/test/java/com/trupass/core/ArchitectureTest.java`)로 빌드할 때 자동 검사한다.

## 돈의 흐름: 사용자 → Trupass → 판매자

```
HOLD × 판매자 수     (재고만 잡는다. 돈은 움직이지 않는다)
→ COLLECT × 1        (사용자 → Trupass. 토스페이먼츠 결제 1건)
→ PAY × 판매자 수     (Trupass → 판매자. Duffel 잔액 결제 / Mock 정산)
→ CONFIRM × 판매자 수 (예약 확정)
```

- 실패하면 성공한 단계를 **역순으로 되돌린다**. 판매자 hold는 release하고, 사용자 결제는 토스 부분 취소로 돌려준다.
- 자동 되돌리기는 **1회 재시도**까지만 한다. 그래도 실패하면 `NEEDS_MANUAL_REVIEW` 상태로 멈춘다.
- 주문 진행 상태는 메모리가 아니라 DB(`checkouts`, `checkout_items`, `checkout_steps`, V21)에 저장한다.
- 멱등키는 `IdempotencyKey.of(checkoutId, merchantId, step)`으로 만든다. COLLECT처럼 판매자가 없는 단계는 `IdempotencyKey.PLATFORM`(`trupass`)을 쓴다.

### 주문 진행 엔진 (`checkout/service`)

- `CheckoutService.start`: 항목(판매자마다 하나, 1~5개)과 내 ACTIVE 카드를 확인하고, 주문 · 항목 · **모든 단계(PENDING)** 를 한 트랜잭션으로 만든다. 단계를 미리 만들어 두므로 멱등키(`{publicId}:{판매자}:{단계}`)가 재개해도 바뀌지 않는다. 진행은 커밋 뒤 가상 스레드에서 시작하고, 바로 `IN_PROGRESS`를 돌려준다. 사용자당 진행 중(`IN_PROGRESS` · `COMPENSATING`) 주문은 하나다(부분 유니크 인덱스 `uk_checkouts_user_running`, 겹치면 `CHECKOUT409_3`).
- `CheckoutRunner`: 단계마다 "시도 기록(트랜잭션) → 판매자 · PG 호출(트랜잭션 밖) → 결과 기록(트랜잭션)"을 한다(규칙 6). 시간 초과 · 상대 서버 오류는 같은 키로 한 번 더 부르고, 그래도 안 되면 `outcome_unknown`(처리됐는지 모르는 실패)으로 남긴다.
- 되돌리기(역순):
  1. 대금을 보낸 판매자: 예약을 확정한 뒤 취소해 돌려받는다(mock-merchant의 환불 경로가 예약 취소뿐이다). 확정되지 않았으면 CONFIRM의 키로 다시 확정해 예약 번호를 얻는다.
  2. 사용자 결제: 돌려받지 못한 판매자 몫을 뺀 금액만 취소한다(전부면 전체 취소). 결제됐는지 모르면 COLLECT의 키로 다시 불러 PG의 첫 결과를 확인한다.
  3. 잡아 둔 자리: 해제한다. 잡았는지 모르면 HOLD의 키로 다시 물어 hold id를 얻는다. 해제 실패는 돈이 걸리지 않고 판매자가 만료 시각에 풀어 주므로 수동 확인으로 보내지 않는다.
  - 각각 1회 재시도. 돈이 돌아오지 않은 곳이 남으면 `NEEDS_MANUAL_REVIEW`, 아니면 `COMPENSATED`.
- 실행자 하나만 진행한다: `checkouts.lease_until`을 조건부 UPDATE로 잡고(`claim`), 단계마다 늘린다(`trupass.checkout.lease`, 2분). 서버가 꺼져 lease가 끝난 주문은 `CheckoutResumer`가 시작할 때와 30초마다(`trupass.checkout.resume-interval`) 이어서 진행한다. 같은 키로 다시 부르므로 판매자 · PG에 두 번 처리되지 않는다.
- 펜싱: `claim`은 실행자 토큰(`checkouts.lease_owner`)도 새로 남긴다. 단계 시도 · 성공 · 실패, 되돌리기 전환 · 결과, 주문 종료는 모두 주문 행을 `SELECT ... FOR UPDATE`로 잠근 뒤 토큰이 같을 때만 적고, lease 연장 · 해제도 토큰이 같을 때만 바꾼다. 호출이 lease보다 오래 걸려 다른 실행자가 넘겨받으면, 돌아온 이전 실행자는 `LeaseLostException`으로 기록 · 보상 없이 멈춘다. 보장하는 것은 DB 기록이다. 외부 호출은 시도 기록(토큰 확인) 뒤에 하고, 기록 없이 이어서 부르는 호출(같은 키 재시도, 확정 뒤 취소, 해제)도 직전에 토큰을 확인한다(`requireOwner`). 그래도 이미 나간 호출이나 확인 직후 넘겨받힌 경우의 호출은 상대에게 닿을 수 있으므로, 그 중복은 멱등키로 상대가 한 번만 처리하는 데 맡긴다.
- 같은 실행 안에서 첫 호출이 결과를 모르는 실패(시간 초과 등)였는데 다시 부른 호출이 다른 이유로 실패해도, 결과를 모르는 실패로 적는다.
- 앞선 실행이 부르고 결과를 적지 못한 단계(시도 수 > 0)를 다시 부를 때 실패하면, 우리 쪽 사전 검사(예: 그사이 지운 카드)에서 막혔더라도 결과를 모르는 실패로 적는다. 되돌리기가 같은 키로 다시 확인하고, 확인할 수 없으면 `NEEDS_MANUAL_REVIEW`로 멈춘다(승인된 결제를 두고 `COMPENSATED`로 닫지 않는다).
- HOLD 금액이 주문 항목보다 높거나 통화가 다르면, hold id와 되돌리기 전환을 한 트랜잭션에 적고 결제(COLLECT) 전에 멈춘다(`CHECKOUT409_2`).
- 설정된 결제사가 결제 취소를 못 하면(`PaymentClient.supportsCancel`. Mock PG와 토스는 모두 한다) 주문을 시작하지 않고(`CHECKOUT503_1`) 재개도 하지 않는다. 실패했을 때 사용자 결제를 되돌릴 수 없는 주문을 만들지 않기 위해서다.
- 결제는 payment 도메인의 `PaymentChargeService`(billing key 자동결제 · 취소)를 거친다. checkout이 결제수단 리포지토리를 직접 쓰지 않는다(규칙 4).
- 판매자는 Mock 판매자(`MockMerchantClient`, mock-merchant HTTP) 또는 실제 공급사(`SupplierMerchantClient`, 아래)로, 결제는 Mock PG 또는 토스(`TRUPASS_CLIENTS_PAYMENT=toss`, 테스트 키만)로 돈다.
- 주문은 결제한 결제사(`checkouts.payment_provider`)와 같은 설정일 때만 진행 · 재개한다. 다른 결제사는 그 결제를 몰라 "승인되지 않았다"고 답하고, 그러면 승인된 결제를 두고 되돌림 완료로 닫을 수 있다. 설정이 다른 주문이 있으면 `CheckoutResumer`가 에러 로그를 남기고, 설정을 되돌리면 이어 간다.
- 토스 취소(`TossPaymentClient.cancel`): `POST /v1/payments/{paymentKey}/cancel`에 단계와 같은 규칙의 멱등키를 보낸다(토스는 15일 동안 처음 결과를 돌려준다).
  - 취소 거절은 `PAYMENT422_5`다. 엔진이 `PAYMENT422_1`을 "승인되지 않았다"로 읽어 되돌림 완료로 닫으므로 그 코드를 쓰지 않는다.
  - 전액 취소인데 이미 전부 취소된 결제면 조회한 결과로 성공 처리한다. 부분 취소인데 이미 전부 취소됐으면 의도보다 많이 돌려준 것이라 거절로 보고 수동 확인으로 멈춘다.
- 결제 웹훅(`POST /webhooks/payments`, 토스 `PAYMENT_STATUS_CHANGED`): 본문은 결제 키를 알려 주는 신호로만 쓰고 `GET /v1/payments/{paymentKey}`로 다시 조회한 상태를 쓴다. 그래서 본문을 꾸며 보내도 상태를 바꿀 수 없다. 웹훅 서명은 검증하지 않는다.
  - `PaymentService`가 `PaymentStatusChangedEvent`를 발행하고 `CheckoutPaymentListener`가 받는다(결제 → 주문 의존을 만들지 않는다).
  - 원장에 적힌 환불보다 많이 취소됐으면 그 차이를 원장에 적는다. 결제사 화면에서 취소했거나, 우리가 부른 취소의 응답을 잃은 경우다. 완료된 주문이면 `NEEDS_MANUAL_REVIEW`(실패 코드 `CHECKOUT409_6`)로 돌린다. 예약은 자동으로 취소하지 않는다.
  - 승인 응답을 잃어 결제 키를 끝내 확인하지 못한 주문도, 토스가 그 주문번호의 취소라고 알려 오면 결제와 취소를 함께 적는다. 원장이 맞아도 수동 확인 상태는 사람이 푼다.
  - 진행 중이거나 되돌리는 중인 주문이면 `CHECKOUT409_1`로 답해 토스가 나중에 다시 보내게 한다(실행자가 맡고 있는 주문을 밖에서 바꾸지 않는다).
  - 주문은 결제 키가 아니라 토스가 돌려준 주문번호(`orderId` = `public_id`)로 찾는다. 승인 직후 결제 키를 저장하기 전에 온 취소도 놓치지 않는다.
  - 토스는 자동결제 승인 때는 웹훅을 보내지 않는다. 승인 결과는 엔진이 결제를 부른 응답으로 안다.
- Mock PG와 mock-merchant는 상태를 메모리에만 둔다(개발용 한계. 토스 · 실제 판매자는 상태를 그쪽이 가진다).
  - 그래도 다시 띄운 뒤에 카드를 쓰고 결제 · 예약을 취소할 수 있다. Mock PG는 자기가 낸 모양의 billing key를 받아 주고, 결제 키에 금액을 담아 두었다가 되살린다. 결제 키는 멱등키로 만들어 같은 키로 다시 승인하면 같은 결제가 나온다. mock-merchant는 예약번호에 금액과 확정 시각을 담는다.
  - 다시 띄우기 전에 일부를 취소한 것과 폐기한 billing key는 잊는다. 폐기한 카드는 DB에서 지워져 있어 결제에 쓰이지 않는다.
  - mock-merchant를 다시 띄우면 확정하지 않은 hold와 견적은 잃는다. core는 DB에 성공으로 적힌 단계를 판매자에게 다시 확인하지 않는다.

### 실제 판매자 예약 (`merchant/client/supplier` · `duffel` · `liteapi`)

`trupass.clients.merchant=supplier`면 항공은 Duffel, 숙소는 LiteAPI로 예약한다. 테스트 키만 받는다. 주문 항목의 `merchant_id`로 나눠 부르고, `DUFFEL` · `LITEAPI`가 아니면 mock-merchant를 부른다. 설정을 바꾸기 전에 만든 주문도 이어 가고 취소할 수 있다.

| 단계 | Duffel | LiteAPI |
| --- | --- | --- |
| 견적 | `GET /air/offers/{id}` | `POST /rates/prebook` |
| HOLD | 나중에 결제할 수 있는 표면 결제 없는 주문(`type=hold`). 아니면 값만 다시 확인 | `GET /prebooks/{id}`로 값만 다시 확인 |
| PAY | 잡아 둔 주문은 `POST /air/payments`, 아니면 결제와 함께 주문(`type=instant`). Duffel 잔액 | `POST /rates/book`(`ACC_CREDIT_CARD`) |
| CONFIRM | 결제된 주문 조회. PNR을 예약번호로 | `clientReference`로 예약 조회. 호텔 확인번호가 있으면 예약번호로 |
| 취소 견적 | 취소를 만들기만 한다(확정하지 않으면 예약은 그대로) | 견적 API가 없어 예약의 취소 규정으로 계산 |
| 취소 | 취소를 만들고 확정 | `PUT /bookings/{id}` |

- **다시 부를 때 새로 만들지 않는다.** Duffel은 멱등키를 받지 않고, 응답을 잃은 주문을 다시 보내지 말라고 한다. 엔진은 앞서 불렀을 수 있는 HOLD · PAY에 `again`을 넘기고, 공급사 구현체는 그때 만들어진 것을 찾기만 한다(Duffel은 `offer_id`, LiteAPI는 `clientReference`). 못 찾으면 결과를 모르는 실패로 남아 수동 확인으로 간다. 두 번 예약하는 것보다 사람이 보는 쪽을 골랐다.
- **CONFIRM은 거절(`MERCHANT422_1`)로 답하지 않는다.** 되돌리기가 CONFIRM 거절을 "대금이 가지 않았다"로 읽기 때문이다. 주문이 없거나 결제 전으로 보이면 모르는 결과로 답한다.
- 예약 · 결제를 보내기 전의 조회는 두 번 실패하면 확실한 실패로 끝낸다. 돈이 움직이지 않았으므로 되돌리고 닫는다.
- 금액: Duffel 테스트 계정은 USD다. 견적 번호(`checkout_items.offer_id`)에 공급사 금액과 그때의 원화 금액을 함께 적는다(`off_1|USD|40140|561960`). 공급사 금액이 그대로면 환율이 달라져도 견적 금액을 쓴다. 환불은 결제한 원화 금액에 공급사 환불 비율을 곱한다.
- Duffel이 돈이 아닌 것(크레딧 · 바우처)으로 돌려주는 취소는 확정하지 않고 거절한다.
- 여행자의 여권 정보는 판매자를 부르기 직전에 읽어 넘기고 로그에 남기지 않는다(`Traveler.toString`에서 뺀다). 연락처는 여행자 것이 아니라 Trupass 것을 쓴다.
- 여행자가 쓰는 예약번호(PNR)는 `checkout_items.booking_reference`(V30)에 적는다. 비어 있으면 CONFIRM 단계의 번호를 보여 준다. 취소할 때는 언제나 CONFIRM 단계의 번호를 쓴다.
- 예약 응답을 130초까지 기다리므로 `trupass.checkout.lease`가 그보다 넉넉해야 한다(예약 호출 두 번 + 조회 네 번, 기본값으로 380초). 짧으면 기동하지 않는다. 7분을 권한다.
- 실제 테스트 키로 부른 적은 아직 없다. 요청 · 응답은 두 공급사 문서를 보고 맞췄다.

### 원장 (`ledger`)

돈이 움직일 때마다 `ledger_entries`에 분개 한 줄을 남긴다. 한 줄이 차변 · 대변 계정과 금액을 모두 가져 늘 균형이 맞는다. 고치거나 지우지 않는다.

| 종류 | 언제 | 차변 → 대변 |
| --- | --- | --- |
| `CUSTOMER_PAYMENT` | COLLECT 성공 | `PG_RECEIVABLE` → `CUSTOMER_DEPOSIT` |
| `MERCHANT_PAYMENT` | PAY 성공 | `CUSTOMER_DEPOSIT` → `MERCHANT_BALANCE` |
| `MERCHANT_REFUND` | 예약 취소로 돌려받음 | `MERCHANT_BALANCE` → `CUSTOMER_DEPOSIT` |
| `CUSTOMER_REFUND` | 결제 취소 | `CUSTOMER_DEPOSIT` → `PG_RECEIVABLE` |

- `CheckoutStore`가 단계 상태를 적는 트랜잭션에서 함께 적는다. 그래서 단계는 성공인데 원장에 없는 경우가 생기지 않는다. 키는 외부 호출 멱등키와 같은 규칙이라 재개 · 재시도해도 한 번만 남는다. 같은 키에 다른 금액이 오면 던진다.
- 환불은 요청한 금액이 아니라 판매자 · 결제사가 실제로 돌려준 금액을 적는다. 사용자 환불은 이번 취소액이 아니라 그 결제에서 지금까지 취소된 전부에서 이미 적은 환불을 뺀 값이라, 되돌리기 전에 결제사 화면에서 일부를 취소했어도 맞는다.
- 원장이 생기기 전에 결제된 주문: 주문을 닫거나 취소를 적기 전에, 성공한 COLLECT · PAY가 원장에 없으면 단계 기록으로 채운다. 그래서 빈 원장의 잔액 0으로 정산이 맞다고 닫지 않는다. 이미 끝난 주문은 취소 웹훅이 올 때까지 원장에 줄이 없다.
- 주문이 끝나면 그 주문의 `CUSTOMER_DEPOSIT` 잔액은 0이어야 한다. 완료 · 되돌림 완료로 닫을 때 0이 아니면 `NEEDS_MANUAL_REVIEW`(`CHECKOUT500_2`, 앞서 실패한 단계가 있으면 그 코드)로 닫는다. 판매자가 수수료를 떼고 돌려준 경우가 여기 걸린다.
- 정산이 남은 주문 찾기: `CUSTOMER_DEPOSIT` 잔액이 양수면 돌려주거나 지급할 돈이 남았고, 음수면 받은 것보다 많이 내보냈다.

```sql
SELECT checkout_id, SUM(CASE WHEN credit_account = 'CUSTOMER_DEPOSIT' THEN amount ELSE -amount END) AS deposit
FROM ledger_entries
WHERE 'CUSTOMER_DEPOSIT' IN (credit_account, debit_account)
GROUP BY checkout_id
HAVING SUM(CASE WHEN credit_account = 'CUSTOMER_DEPOSIT' THEN amount ELSE -amount END) <> 0;
```

### 결제 대사 (`reconciliation`)

결제사에 남은 결제 · 취소와 원장의 `CUSTOMER_PAYMENT` · `CUSTOMER_REFUND`를 맞춰 본다. 응답을 잃어 적지 못한 결제, 두 번 된 결제, 웹훅이 오지 않은 외부 취소처럼 주문 진행 중에는 드러나지 않는 어긋남을 찾는다.

- `PaymentReconciler`가 1시간마다(`trupass.payment.reconcile-interval`) 지난 7일 가운데 아직 보지 않은 날을 본다. 하루(한국 시간)가 끝나고 3시간 뒤부터 그 날을 본다. 결제사 호출이 실패하면 그 날을 적지 않고 다음 주기에 다시 본다. 끄려면 `trupass.payment.reconcile-enabled=false`.
- 그 날 결제사 거래(`GET /v1/transactions`)가 있었던 주문과 원장에 결제 · 환불이 적힌 주문을 모으고, 주문마다 지금까지 낸 돈과 돌려받은 돈의 합을 양쪽에서 읽어 비교한다. 하루치 합이 아니라 누적이라, 자정을 넘긴 기록이나 나눠 한 취소를 다르게 세지 않는다.
- 다르면 `payment_differences`에 적고 오류 로그(`payment difference`)를 남긴다. 원장이나 결제를 고치지는 않는다. 1시간마다 다시 보고, 맞으면 `resolved_at`을 적는다.
- 결제사에는 있지만 주문번호가 우리 것이 아닌 결제는 `unknown_payments`에 세기만 한다. 같은 상점 키를 로컬과 운영에서 함께 쓰면 생긴다.
- Mock PG는 재시작하면 지난 결제를 잊으므로 대사하지 않는다(`PaymentClient.supportsRecords`).

```sql
-- 아직 풀리지 않은 차이
SELECT d.checkout_id, c.public_id, c.status, d.day, d.payment_ids,
       d.pg_paid, d.ledger_paid, d.pg_refunded, d.ledger_refunded
FROM payment_differences d JOIN checkouts c ON c.id = d.checkout_id
WHERE d.resolved_at IS NULL
ORDER BY d.found_at;
```

### 주문 공개 API (`checkout/controller`)

검색에서 고른 조합을 사용자가 한 번 승인하면 판매자별로 예약 · 결제가 진행된다(노션 "결제·정산 흐름" Case 1 · 3).

1. `POST /checkouts` → `CheckoutDraftService.create`: 초안(DRAFT)을 만든다. 돈은 움직이지 않는다.
   - 검색 버전의 지금 조합(`SearchQueryService.combination`)을 항공 · 숙소 항목으로 바꾼다. 어느 판매자에게 맡길지는 `MerchantClient.merchantFor`가 정한다(Mock은 A · B, 실제 공급사는 `DUFFEL` · `LITEAPI`).
   - 여행자는 검색 인원과 같은 수(`CHECKOUT400_2`), 모두 여권 정보가 있어야 한다(`CHECKOUT400_3`). 해외 여행이면 여권이 여행이 끝나는 날(오는 편 도착일, 편도면 체크아웃 날)까지 유효해야 한다(`CHECKOUT400_4`). 입국일부터 6개월 안에 만료되면 막지 않고 `travelers[].passportExpiresSoon`으로 알린다(6개월을 요구하는지는 나라마다 다르다). 국내 여행(출발 · 도착 도시가 같은 나라)은 만료일을 보지 않는다. 판매자 개인정보 제공 동의가 없으면 `COMMON400_1`. 고른 여행자를 `checkout_travelers`에 복사한다(여권번호 암호화). 여행자를 고치거나 지워도 주문은 그대로다.
   - 판매자 견적(`MerchantClient.quote`, 멱등키 `{publicId}:{판매자}:QUOTE`)으로 금액을 확정한다. 견적이 검색 금액과 달라도 초안을 만들고 `priceChanged`와 항목별 `amount`(견적) · `searchedAmount`(검색)로 알린다. 사용자는 바뀐 금액을 보고 승인한다.
   - 결제 권한(`MandateAuthorizationService.authorize`)이 허락해야 한다: 유효한 권한(`MANDATE404_2`), 허용 항목(`MANDATE422_1`), 원화(`MANDATE422_4`), 1회 한도(`MANDATE422_2`), 월 한도(`MANDATE422_3`, 이번 달 한국 시간으로 승인한 주문 금액 합 + 이 주문). 견적 전에 검색 금액으로 한 번, 견적 뒤 견적 금액으로 한 번 본다. 결제 카드는 결제 권한에 연결된 카드다.
   - 승인 기한(`expiresAt`)은 가장 이른 견적 만료와 `trupass.checkout.draft-ttl`(10분) 중 이른 쪽이다.
   - 승인하지 않은 초안은 기한이 지나고 `trupass.checkout.draft-retention`(24시간) 뒤에 `CheckoutDraftCleaner`가 지운다(1시간마다). 초안에 복사한 여권번호 · 생년월일을 남겨 두지 않기 위해서다. 지운 초안은 `CHECKOUT404_1`이다.
2. `POST /checkouts/{id}/approve` → `CheckoutService.approve`: 초안을 승인하고(DRAFT → IN_PROGRESS) 엔진을 뒤에서 시작한다.
   - 결제 권한을 다시 본다(그사이 폐기 · 한도 사용). 초안을 만든 권한 · 카드가 아니면 `CHECKOUT409_5`.
   - 승인 방식이 결제마다 패스키(`PASSKEY_EVERY_PAYMENT`)면 재확인 토큰(`CHECKOUT_APPROVE`, 대상 = 주문 ID)을 확인한다. 메일로 알린 뒤 자동(`AUTO_AFTER_NOTICE`)인 권한도 직접 결제할 때는 확인한다. 한도 안 자동(`AUTO_WITHIN_LIMIT`)이면 받지 않는다. 토큰은 Redis라 트랜잭션 밖에서 먼저 확인한다.
   - 전환 트랜잭션은 회원 행과 주문 행을 잠그고 월 한도를 다시 센다. 같은 회원의 승인이 한 줄로 서서 함께 한도를 넘지 못한다. 견적 만료 `CHECKOUT409_4`, 이미 승인 `CHECKOUT409_1`, 진행 중 주문 `CHECKOUT409_3`. 만료는 잠금을 얻은 뒤의 시각으로 보고, 진행 중 주문은 다른 확인보다 먼저 본다(자동 결제가 같은 날짜의 확정된 여행을 볼 때, 방금까지 진행하던 주문이 빠지지 않는다).
3. `GET /checkouts/{id}` → `CheckoutService.progress`: 결제 진행 화면이 끝날 때까지 다시 읽는다(판매자별 단계 상태와 항목 이름 · 금액 `items`).
   - 승인 전(`DRAFT`)이면 `draft`에 `POST /checkouts` 응답과 같은 초안을 준다(`CheckoutDraftService.restore`). 승인 화면을 새로고침해도 이어진다. 저장한 값(`checkouts` · `checkout_items` · `checkout_travelers` · `checkout_trips`)으로만 만들고 판매자 견적 · 검색 · 한도를 다시 보지 않는다. 만료됐거나 결제 권한이 바뀐 초안도 조회되고, 승인할 때 거절한다.
   - 여권 만료 알림을 처음과 같게 계산하려고 국내 여행인지(`checkout_trips.domestic`, V36)를 초안을 만들 때 적어 둔다.

### AI 자동 결제 (`autopayment`)

검색을 시작할 때 패스키로 서명해 켜면(`POST /searches`의 `autoPayment`) 1순위 조합을 메일로 알리고 고른 시간(3~7분, 기본 3분)만큼 기다린 뒤 등록된 카드로 결제한다. AI는 조합만 고르고, 결제할지는 서버가 정한 규칙으로 판단한다. 확실하지 않으면 결제하지 않는다. 요청 · 응답 · 까닭 코드는 [auto-payment-api.md](auto-payment-api.md)에 있다.

- **기본은 꺼짐이고, 운영은 `infra/docker-compose.prod.yml`이 켠다.** 결제는 테스트로만 된다(토스는 테스트 키만 받고, 라이브 키면 core가 뜨지 않는다). `trupass.auto-payment.enabled`(`TRUPASS_AUTO_PAYMENT_ENABLED`)로 켜고 끄며, `user-ids`(`TRUPASS_AUTO_PAYMENT_USER_IDS`)에 적은 회원에게만 열 수 있다. 켜도 화면 주소(`documents.app-url`)가 없거나 메일이 실제로 나가지 않으면 열지 않는다. 끄면 기다리던 것도 결제하지 않고 끝낸다(`FEATURE_OFF`).
- **동의는 결제 권한의 승인 방식 `AUTO_AFTER_NOTICE`로 받는다.** `AUTO_WITHIN_LIMIT`는 자동 결제에 동의한 것으로 보지 않는다. 승인 방식은 서명한 내용이라 바꿀 수 없고, 폐기한 뒤 새로 등록한다.
- **켤 때마다 조건 전체에 패스키로 서명받는다.** 결제 권한의 서명만으로 켜면, 로그인된 기기를 쥔 사람이 한도 안에서 결제까지 갈 수 있다. 직접 결제할 때 받는 확인을 자동 결제에서도 뺄 수 없다.
  - `POST /auto-payments/signing-options`가 검색 문장 3개 · 여행자 · 최대 금액 · 기다리는 시간을 원문(`AutoPaymentPayload`)으로 만들고, 그 SHA-256을 challenge로 준다. 서명 요청은 Redis에 5분 두고 꺼낼 때 지운다. 같은 로그인 세션에서만 쓴다. 조건부 자동 결제와 같은 코드(`TermsSigner`)를 쓰고, 종류(`SignedKind`)가 다르면 서로의 서명을 쓰지 못한다.
  - `POST /searches`는 서명을 검증하고, 시작할 문장이 서명한 문장과 같은지 보고, 원본을 감사 보관소에 남긴 다음에만 검색을 저장한다. 외부 호출이라 모두 트랜잭션 밖에서 한다. 서명 하나로 두 번 켜지 못하게 DB도 막는다(`uk_auto_payments_signing_request`).
  - 최대 금액은 따로 입력받지 않고 결제 권한의 1회 한도를 쓴다. 켠 뒤 더 큰 한도로 권한을 다시 등록해도 서명한 한도까지만 결제한다(`OVER_PAYMENT_LIMIT`). 월 한도는 확정 금액을 알 때 본다.
  - 결제 직전에(`AutoPaymentStore.refusal`, 승인 트랜잭션 안) 저장된 값으로 원문을 다시 만들어 서명한 원문과 비교하고, 금액 · 통화 · 기다린 시간이 그 조건 안인지 본다. 다르거나 서명한 기록이 없으면 승인을 되돌리고 `TERMS_NOT_SIGNED`로 끝낸다.
- **켤 수 있는지**: 회원 행을 잠그고 결제 권한 · 카드 · 여행자(여권 정보)를 본다. 하나라도 안 되면 검색도 시작하지 않는다. 한 사람에 하나만 기다린다(`uk_auto_payments_user_active`). 검색을 저장하는 트랜잭션에 `PREPARING`으로 함께 적는다. `search`는 `SearchAutoPayment` 인터페이스만 알고 `autopayment`가 구현한다.
- **검색이 끝나면**: 검색 결과를 적는 트랜잭션에서 `SearchFinishedEvent`를 받아 메일 기한(2분 뒤)을 적는다. 실패했거나 취소했으면 거기서 끝낸다. 커밋된 뒤 `AutoPaymentPreparer`가 뒤에서 같은 날짜의 확정된 여행 → 견적(`CheckoutDraftService.createForAutoPayment`: 인원 · 여권 · 한도) → 최대 금액 → 적은 예산 → 견적 만료까지 남은 시간(기다리는 시간 + 30초) 순서로 본다. 결제하지 않더라도 확정 금액은 남긴다.
- **조합 안내 메일**: `AutoPaymentNoticeSender`가 멈추기 링크의 해시를 먼저 적고(`cancel_token_hash`) `AutoPaymentMailService`로 보낸다. 확정된 예약이 없을 때 보내므로 여행 메일 대기열(`DocumentMailSender`)을 쓰지 않는다. 발송 서비스가 받은 시각부터 고른 시간을 세고 `SCHEDULED`로 바꾼다. 한때의 오류면 10초마다 다시 보내고, 거절당했거나 2분이 지나면 `NOTICE_NOT_SENT`로 끝낸다. 보낸 뒤 적기 전에 서버가 꺼지면 3분을 세지 않으므로 결제하지 않는다.
- **멈추기**: 줄을 잠그고 `PREPARING` · `SCHEDULED`일 때만 `CANCELLED`로 바꾼다. 결제를 시작했으면 `AUTOPAY409_2`다. 기능을 꺼도 멈출 수 있다.
  - 메일 링크는 `{화면 주소}/auto-payment/stop#token=…`이다. 토큰은 난수 32바이트이고 메일에만 적는다. DB에는 SHA-256만 두고 로그에 남기지 않는다. `POST`로만 멈추고 상태만 돌려준다.
  - 조합을 다른 것으로 바꾸거나 수정 요청을 보내면 같은 트랜잭션에서 멈춘다(`SearchChangedEvent`). 직접 주문을 만들거나 승인하려 하면 그 전에 멈춘다(`DirectCheckoutEvent`). 탈퇴하면 멈추고 여행자 번호와 링크를 지운다.
- **기다린 뒤 결제**: `AutoPaymentPayer`가 5초마다 예정 시각이 된 것을 `CheckoutService.approveAuto`로 승인한다. 패스키 대신 승인 방식이 `AUTO_AFTER_NOTICE`인지 보고, 견적 기한 · 한도 · 카드는 직접 승인할 때와 똑같이 다시 본다. 그사이 같은 날짜의 여행이 확정됐는지도 본다.
  - **한 번만 결제한다.** 주문의 `DRAFT → IN_PROGRESS`와 자동 결제의 `SCHEDULED → PAYING`을 한 트랜잭션에 적는다. 둘 다 남거나 둘 다 남지 않는다. 승인한 뒤에 꺼지면 `CheckoutResumer`가 같은 멱등키로 이어 간다. 멈추기와 겹치면 줄을 먼저 잠근 쪽만 통과한다.
  - 막히면 `FAILED`와 까닭을 남기고 끝낸다. 주문은 초안으로 남고 돈은 움직이지 않는다.
  - 결제를 시작한 뒤의 결과는 주문이 정해지는 트랜잭션에서 `CheckoutNoticeEvent`를 받아 적는다. 확정이면 `COMPLETED`, 카드 거절 · 예약 실패면 `FAILED`와 돈이 어떻게 됐는지(`charge`), 자동으로 끝내지 못했으면 `UNDER_REVIEW`다. 확정한 뒤 사용자가 예약을 취소해도 `COMPLETED`로 둔다.
- **결과를 알린다.** 확정은 지금 있는 확정 메일이 알린다. `SKIPPED` · `FAILED`는 `auto_payments`의 메일 칸(V41)에 보낼 차례를 적고 `AutoPaymentResultMailer`가 10초마다 보낸다. 실패하면 1분 · 5분 · 30분 · 2시간 뒤 다시 보내고, 끝내 보내지 못하면 운영 알림에 뜬다. 사용자가 멈춘 것은 알리지 않는다. 결제를 시작하기 전에 끝났으면 화면 알림(`AUTO_PAYMENT_NOT_PAID`)도 남긴다.
- **끝난 까닭은 `reason`에 남긴다.** 실패해도 자동으로 다시 결제하지 않는다.
- **서버가 다시 떠도** 저장된 기한만 본다. 견적을 받거나 메일을 보내던 중에 꺼졌으면 이어서 하지 않고, `AutoPaymentWatcher`(5초마다)가 기한이 지난 것을 끝낸다. 결제를 기다리던 중에 꺼졌으면 저장된 예정 시각을 보고 이어 가고, 그사이 견적이 만료됐으면 결제하지 않는다(`QUOTE_EXPIRED`). 검색하던 중에 꺼졌으면 `StaleSearchCleaner`가 검색을 실패로 바꾸며 함께 끝낸다.

### 조건부 자동 결제 (`autopayment`의 `PriceWatch`)

끝난 검색의 조건에 목표가와 기한을 정해 두면(`POST /price-watches`), 사용자가 고른 시각에 다시 검색해 항공 + 숙소 합계가 목표가 이하일 때 위의 AI 자동 결제로 넘긴다. 메일 안내 · 대기 · 결제 · 환불은 새로 만들지 않고 그대로 쓴다.

```
WATCHING ─차례가 됨→ SEARCHING ─목표가 이하→ BUYING ─→ COMPLETED | FAILED | CANCELLED
   ↑                     │                      │
   └──── 목표가 초과 ────┴── 이번 회차만 안 됨 ─┘        기한이 지나면 EXPIRED
```

- **조건 전체에 서명받는다**(`PriceWatchRegisterService`). 나중에 사용자 없이 결제하므로 무엇에 동의했는지 증명할 수 있어야 한다. `POST /price-watches/signing-options`가 목표가 · 기한 · 여행자 · 재검색 시각 · 대기 시간 · 밤 결제 동의를 적은 원문을 만들고, 그 SHA-256을 패스키 challenge로 쓴다. 결제 권한 등록과 같은 방식이다.
  - 서명 요청은 Redis에 5분만 두고 한 번 꺼내면 지운다. 같은 서명을 여러 번 보내도 하나만 걸린다(`uk_price_watches_signing_request`).
  - 서명 원본을 감사 보관소에 남긴 다음에만 저장한다. 그 기록만으로 서명을 다시 검증할 수 있다.
  - 결제 직전에(`PriceWatchStore.refusal`, 승인 트랜잭션 안) 저장된 조건으로 원문을 다시 만들어 서명한 원문과 비교하고, 금액 · 여행자 · 기다린 시간이 그 조건 안인지 본다. 다르면 승인을 되돌리고 `TERMS_NOT_SIGNED`로 끝낸다. 서명 값 자체는 걸 때 검증했으므로 다시 검증하지 않는다.
- **걸 때 확인하는 것**: 회원 행을 잠그고 결제 권한 · 카드 · 한도 · 인원 · 여권을 모두 본다. 기한은 내일부터 30일 안, 출발일 전날까지이고 결제 권한의 유효기간도 넘지 못한다. 한 사람에 하나만 걸 수 있다(`uk_price_watches_user_active`).
- **같은 조건으로 다시 검색한다.** 검색에 쓴 조건을 `search_versions.fixed_criteria`(V49)에 남긴다. AI가 문장을 다시 해석하지 않으므로 회차마다 날짜나 도시가 달라지지 않는다. 이 검색은 `origin = WATCH`라 사용자가 직접 하는 검색을 막지 않고 최근 검색에도 나오지 않는다. 결과 화면과 달리 조건을 풀어 준 후보(다른 날짜 등)는 고르지 않는다.
- **회차는 한 대만 맡는다.** `PriceWatchRunner`가 1분마다 차례가 된 것을 찾고, `PriceWatchStore.advance`가 줄을 잠근 뒤 차례를 다시 본다. 검색을 만드는 것과 `SEARCHING`을 한 트랜잭션에 적는다. 30분 안에 끝나지 않은 회차는 포기하고, 늦게 온 결과는 쓰지 않는다.
- **회차 시각**은 사용자가 간격(12 · 24시간)과 시간대(한국 시간)를 고르고, 분은 서버가 예약마다 무작위로 정한다. 같은 시간대를 고른 예약이 한꺼번에 검색하지 않게 하려는 것이다. 서버를 통틀어 동시에 5건까지만 검색하고(세고 시작하는 동안 DB 잠금) 나머지는 다음 주기(1분)로 미루므로 정각보다 늦을 수 있다. 실행기가 거절했거나 서버가 꺼져 끊긴 검색은 5분 뒤에 다시 한다. 사용자가 직접 하는 검색과 실행 자리를 나눠, 다시 하는 검색이 몰려도 사용자 검색을 막지 않는다. 유료 공급사가 이번 회차의 시각보다 먼저 저장한 응답은 다시 쓰지 않아, 앞 회차가 늦게 돌았어도 그때의 가격을 보지 않는다. 같은 회차를 다시 할 때는 저장한 응답을 쓴다.
- **대기 시간**은 3~7분이고 기본은 3분이다. 주문 초안이 10분이면 만료되고 그 안에 메일(최대 2분)과 결제 시작 여유(30초)가 들어가야 해서 7분이 최대다. 검색할 때 켠 자동 결제도 같다.
- **밤(23시~8시)에는 동의한 예약만 결제한다.** 검색하는 시각이 밤에 걸리면 동의해야 걸 수 있다. 동의하지 않은 예약은 회차가 밤으로 밀리면 검색하지 않고, 결제할 때가 밤이면 다음 회차를 기다린다(`NIGHT_NOT_AGREED`). 넘길 때 · 메일을 보내기 전 · 결제 직전에 본다. 22시대를 고르고 동의하지 않았으면 22시 29분까지만 검색해, 기다리는 사이 밤이 되지 않게 한다.
- **유료 검색을 하기 전에** 결제 권한 · 카드 · 같은 날짜의 확정된 여행을 본다. 결제할 수 없으면 검색하지 않고 `FAILED`로 끝낸다. 직접 켠 자동 결제가 기다리는 중이면 끝날 때까지 미룬다.
- **두 번 결제하지 않는다.**
  - 검색 결과, 가격 기록, 자동 결제 만들기, `BUYING`을 한 트랜잭션에 적는다(`onSearchFinished`가 `AutoPaymentStore`보다 먼저 돈다).
  - 결제를 시도한 자동 결제는 예약 하나에 하나뿐이다(`uk_auto_payments_price_watch`, 결제하지 않고 끝난 `SKIPPED`는 뺀다). 코드가 틀려도 DB가 막는다.
  - 자동 결제가 끝나는 트랜잭션에 예약의 결과도 적는다(`PriceWatchStore.settle`). 자동 결제 줄을 먼저, 예약 줄을 나중에 잠근다.
- **목표가는 확정 금액으로 다시 본다.** 검색 가격은 캐시라 오래됐을 수 있다. 판매자 견적이 목표가를 넘으면 `OVER_TARGET`으로 이번 회차만 건너뛴다.
- **다음 회차를 기다리는 까닭**은 돈이 움직이기 전이고 다시 하면 될 수 있는 것뿐이다: `OVER_TARGET` · `OVER_BUDGET` · `OVER_MONTHLY_LIMIT` · `QUOTE_FAILED` · `QUOTE_TOO_SHORT` · `NOTICE_NOT_SENT` · `NIGHT_NOT_AGREED`. 회차마다 알리지 않는다. 그 밖에는 끝낸다. 결제 단계에서 실패하면 환불하고 끝내며 다시 결제하지 않는다.
- **기한**은 목표가에 닿은 때를 기준으로 본다. 기한 직전에 닿으면 결제는 몇 분 뒤에 할 수 있다.
- **알림**: `BUYING`부터는 AI 자동 결제의 메일과 알림을 그대로 쓴다. 그 전에 `EXPIRED` · `FAILED`로 끝나면 화면 알림(`PRICE_WATCH_ENDED`)만 남긴다.

### 예약 취소와 환불 (`checkout`)

완료된 예약을 사용자가 취소한다. 항공과 숙소를 함께, 출발 전날(한국 날짜)까지다. 환불 금액은 판매자가 정하고, Trupass는 판매자가 돌려준 돈을 그대로 돌려준다(수수료를 더 떼지 않는다).

1. `GET /checkouts/{id}/cancellation` → `CheckoutCancellationService.quote`: 판매자마다 지금 돌려줄 금액을 물어(`MerchantClient.quoteCancellation`) 합계와 항목별 수수료를 준다. 아무것도 바꾸지 않는다. 출발일이 됐으면 `CHECKOUT409_7`, 결제한 결제사가 지금 설정과 다르면 `CHECKOUT503_2`.
2. `POST /checkouts/{id}/cancellation` → `cancel`: 사용자가 확인한 환불 금액(`refundAmount`)을 받는다. 견적을 다시 받아 그보다 적으면 `CHECKOUT409_8`로 멈춘다. 그다음 패스키 재확인(`BOOKING_CANCEL`, 대상 = 주문 ID)을 언제나 받고, 주문을 `CANCELLING`으로 바꾼 뒤 엔진을 뒤에서 시작한다.
3. `CheckoutRunner.cancel`: 판매자 예약을 항공 → 숙소 순서로 취소하고(멱등키 `{publicId}:{판매자}:CANCEL_{요청 번째}`), 모든 결과가 정해지면 돌려받은 합계를 한 번에 환불한다(`{publicId}:trupass:CANCEL_REFUND`). 돌려받은 돈과 환불은 원장에 `MERCHANT_REFUND` · `CUSTOMER_REFUND`로 적는다.

| 결과 | 주문 상태 |
| --- | --- |
| 모두 취소됐고, 확인한 금액 이상을 돌려줬고, 맡은 돈이 0 | `CANCELLED`, 취소 메일 |
| 첫 예약부터 거절(바뀐 것이 없다) | `COMPLETED`로 돌아가고 `cancel_error`에 까닭. 다시 요청할 수 있다 |
| 상대가 답하지 않음(취소됐는지 모른다) | `CANCELLING`인 채 놓는다. `CheckoutResumer`가 30초마다 같은 키로 이어 가고, 20번을 넘으면 수동 확인 |
| 일부만 취소됨, 환불 거절, 확인한 금액보다 적게 돌려받음 | 돌려받은 몫은 환불하고 `NEEDS_MANUAL_REVIEW`(`CHECKOUT500_3`) |

- 항공을 먼저 취소한다. 항공이 거절하면 숙소를 건드리지 않고 멈출 수 있다.
- 결과를 모르던 예약이 나중에 거절되면, 앞선 호출이 처리됐을 수 있어 완료로 돌아가지 않는다.
- 단계(`checkout_steps`)는 바꾸지 않는다. 취소 결과는 `checkouts` · `checkout_items`의 취소 칸(V27)에 적는다. 단계의 `updated_at`이 결제 시각으로 쓰이고, `COMPENSATED`는 예약하다 실패해 되돌린 것을 뜻하기 때문이다.
- 취소하는 중에도 새 주문을 할 수 있다(`uk_checkouts_user_running`에 넣지 않는다). 결제 권한 월 한도는 결제 금액에서 돌려준 돈을 뺀 값으로 센다.
- 취소하는 중에 온 결제 취소 웹훅은 진행 중인 주문과 같이 `CHECKOUT409_1`로 답해 나중에 다시 받는다.
- 정하지 않은 것: 항공이나 숙소만 따로 취소하기, 출발한 뒤의 환불, Trupass 취소 수수료.

회원이 탈퇴하면 여행자의 여권 세 칸을 지운다(이름 · 금액은 거래 기록으로 남는다). 예약하거나 되돌리는 중(`IN_PROGRESS` · `COMPENSATING`)이던 주문은 판매자에게 여권 정보를 넘겨야 해서 그때는 남기고, 주문이 끝나면 `WithdrawnPassportCleaner`가 10분마다(`trupass.checkout.withdrawn-passport-purge-interval`) 찾아 지운다.

### 내 여행 (`trip`)

예약이 끝난 주문을 여행으로 보여 준다. `GET /trips`는 다가오는 여행(여행 중 포함)과 지난 여행, `GET /trips/{tripId}`는 날짜별 일정과 결제 요약이다. `tripId`는 주문 ID다.

- 여행 내용은 검색 결과가 아니라 `checkout_trips`(V25)를 읽는다. 검색에서 고른 조합은 주문한 뒤에도 바꿀 수 있어, 초안을 만들 때 견적을 받은 바로 그 조합의 항공 · 숙소 · 날짜 · 카드를 같은 트랜잭션에서 복사해 둔다(`SearchQueryService.selectedTrip`이 한 번에 읽는다).
- 항공사 이름은 검색 결과를 저장할 때 코드로 한국어 이름에 맞춘다(`AirlineNames`, 프론트의 `airlines.json`과 같은 이름). 모르는 항공사는 공급사가 준 이름 그대로다. 결제 · 내 여행 · PDF · 메일 · 캘린더는 이 이름을 복사해 쓴다.
- 숙소 좌표는 공급사가 준 것만 복사한다. Google Places로 찾은 좌표는 30일까지만 저장할 수 있다.
- 나오는 주문: `COMPLETED`(`CONFIRMED`), 취소하는 중(`CANCELLING`), 취소한 주문(`CANCELLED`), 완료된 뒤 결제가 밖에서 취소됐거나 취소를 끝내지 못해 확인 중인 주문(`UNDER_REVIEW`). 취소한 여행은 날짜와 상관없이 `cancelled`에 따로 준다. 진행 중 · 되돌린 주문은 `TRIP404_1`이다.
- 다가오는 · 지난 여행과 남은 날은 한국 날짜로 센다. 끝나는 날은 오는 편 도착일(편도면 체크아웃 날)이다.
- 일정(`TripSchedule`): 가는 편 → 체크인 → 자유 일정 → 체크아웃 → 오는 편. 자유 일정은 체크인 다음 날부터 체크아웃 전날까지를 하나로 묶는다. 체크인 · 체크아웃 시각은 숙소 공급사가 주지 않아 날짜만 준다.
- 예약번호는 판매자별 CONFIRM 단계의 번호, 주문번호는 `Checkout.orderNo`(`TP-20261110-0417`)다.
- V25 전에 만든 주문은 복사본이 없어 내 여행에 나오지 않는다.

**캘린더 파일:** `GET /trips/{tripId}/calendar`가 가는 편 · 오는 편과 숙소(종일)를 iCalendar로 준다. 확정된 여행만 준다(`TRIP409_1`). 공급사가 준 공항 현지 시각을 공항 시간대(`AirportZones`)로 UTC로 바꿔 적고, 출발 공항의 시간대를 모르면 현지 시각 그대로 적는다. 캘린더는 함께 보는 일이 많아 예약번호 · 이름 · 금액은 넣지 않고, 테스트 예약이면 제목과 설명에 적는다(`trupass.documents.test-notice`). UID는 여행마다 같다. 다시 담을 때 일정이 바뀌는지 하나 더 생기는지는 캘린더 앱에 달렸다.

**일정 공유 링크:** `POST /trips/{tripId}/share`가 만든 token으로, 링크를 아는 사람은 로그인하지 않고 `GET /shared-trips/{token}`에서 일정을 본다.

- 항공편 · 숙소 · 날짜만 준다. 여행자 이름 · 인원 · 예약번호 · 금액 · 카드는 주지 않는다. 테스트 예약이면 `testBooking`이 true다(`trupass.documents.test-notice`).
- 여행마다 링크는 하나다(`trip_shares`, V37). 다시 만들기를 눌러도 같은 token이라 먼저 보낸 링크가 살아 있다. `DELETE`로 끊으면 바로 닫히고, 다시 만들면 token이 바뀐다.
- 여행이 끝나고 7일 뒤까지 열린다. 취소했거나 취소하는 중이거나 확인 중인 여행은 열리지 않고, 탈퇴하면 모두 끊는다. 없는 링크와 닫힌 링크는 모두 `TRIP404_2`다.
- token은 256비트 난수다. 해시하지 않고 둔다. 이 DB를 읽을 수 있으면 token 없이도 일정을 볼 수 있고, 주인에게 같은 링크를 다시 보여 줘야 한다.

**출발 전 안내:** `DepartureReminder`가 10분마다(`trupass.trip.reminder-interval`) 곧 떠나는 여행을 찾아 출발 일주일 전과 하루 전에 한 번씩 알린다.

- `TripReminderStore`가 `trip_reminders`(V34, 여행마다 종류별로 한 줄)를 적는 트랜잭션에서 `DepartureReminderEvent`를 발행하고, 알림(`DEPARTURE_SOON` · `DEPARTURE_TOMORROW`)과 안내 메일이 같은 트랜잭션에 적힌다. 여러 서버가 함께 돌아도 한 번만 보낸다.
- 확정된 여행만 알린다. 취소했거나 취소하는 중이거나 확인 중인 여행, 탈퇴한 회원에게는 알리지 않는다. 안내할 날이 된 뒤에 예약했으면 그 안내는 건너뛴다.
- 한국 시간 9시부터 21시 전까지만 보낸다. 일주일 전 안내는 그날 서버가 멈춰 있었으면 닷새 전까지 늦게라도 보낸다.

### 여행 문서와 확정 메일 (`document`)

예약이 확정되면 결제 영수증 · 항공 예약 확정서 · 숙소 예약 확정서를 PDF로 붙인 메일 한 통을 가입 이메일로 보낸다. 같은 문서를 내 여행에서 내려받고, 메일을 다시 보낼 수 있다.

- **문서:** 저장하지 않고 부를 때마다 주문의 복사본(`checkout_trips` · 항목 · 여행자)으로 만든다. 취소하기 전까지 내용이 같다. 취소한 여행은 영수증만 주고, 거기에 수수료와 환불 금액을 함께 적는다. 이름만 읽고 여권 정보는 복호화하지 않는다. 판매자가 항공권 번호를 주지 않아 "e-티켓"이라고 부르지 않는다.
- **테스트 안내:** 지금은 판매자가 Mock이고 토스도 테스트 키만 받으므로, 문서와 메일에 실제 예약이 아니라고 적는다(`trupass.documents.test-notice`). 판매자와 결제가 모두 실제로 바뀐 뒤에만 끈다. 문서를 만들 때의 설정을 따르므로, 끄면 예전 테스트 주문의 문서에서도 안내가 사라진다. 끄기 전에 테스트 주문을 주문마다 구분하게 바꿔야 한다.
- **글꼴:** 나눔고딕(OFL)을 앱에 넣고 쓴 글자만 PDF에 담는다. 글꼴에 없는 글자는 악센트를 떼고, 그래도 없으면 `?`로 적는다. 한자 · 태국어로만 된 주소는 읽을 수 없게 나올 수 있다.
- **메일 모양:** 모든 메일(확정 · 취소 · 출발 전 안내 · 자동 결제 · 계정 보안)을 `MailSheet` 한 틀로 만든다. 적은 순서대로 글과 HTML이 함께 나와 둘의 내용이 어긋나지 않는다.
  - 메일 앱이 `<style>` · 웹 글꼴 · flex를 지우는 곳이 많아 표와 인라인 스타일만 쓴다. 색은 프론트의 `tokens.css`와 같다.
  - 머리 그림(`core/src/main/resources/mail/header.jpg`, 1200×336)은 주소로 부르지 않고 메일에 넣는다(`cid:`). 바깥 그림을 막는 앱에서도 보인다. 로고를 사진에 얹어 두어 어두운 화면에서 색이 뒤집히지 않는다.
  - 자동 결제 안내는 기다리는 시간(기본 3분) 안에 정해야 하므로 금액과 멈추기 버튼을 일정보다 먼저 적는다.
- **발송 대기열(`document_mails`, V26):** 주문을 `COMPLETED`로 닫는 트랜잭션에서 `CheckoutCompletedEvent`를 받아 한 줄을 함께 적는다. 서버가 바로 꺼져도 메일이 빠지지 않는다. 확정 메일은 주문마다 한 줄뿐이다(부분 unique index). 취소가 끝나면 `CheckoutCancelledEvent`로 취소 메일을 같은 방식으로 적는다. 확정 메일이 나가기 전에 취소했으면 확정 메일은 포기하고 취소 메일만 보낸다.
- **출발 전 안내 메일:** 출발 일주일 전 · 하루 전에 항공 · 숙소 확정서를 붙여 보낸다(`REMIND_WEEK` · `REMIND_DAY`). 해외여행이고 입국일부터 6개월 안에 만료되는 여권이 있으면 확인하라고 적는다(누구인지는 쓰지 않는다). 문서함의 메일 상태와 다시 보내기는 안내 메일을 세지 않는다. 보내지 못한 채 출발일이 되면 포기한다.
- **보내기:** `DocumentMailSender`가 10초마다 보낼 차례인 줄을 맡아(2분) 트랜잭션 밖에서 보내고 결과를 적는다. 맡은 시간이 지나면 다른 서버가 다시 맡고, 늦게 온 결과는 적지 않는다.
  - `fixedRate`로 돌린다. `fixedDelay` 작업은 서버마다 스레드 하나를 나눠 써서, 발송이 느리면 멈춘 주문을 이어 가는 작업까지 밀린다.
  - 닿지 못했으면 1분 · 5분 · 30분 · 2시간 뒤 다시 보내고, 그래도 안 되면 `FAILED`다. 메일 자체를 거절하면 바로 `FAILED`다.
  - 읽지 못하는 메일(새 버전이 적은 종류 등)은 그 메일만 10분 미루고 나머지를 보낸다.
  - 발송 서비스가 받은 뒤 결과를 적기 전에 서버가 꺼지면 같은 메일이 두 통 갈 수 있다. SES에 멱등 키가 없어 빠지는 쪽보다 겹치는 쪽을 골랐다.
  - 받는 주소는 저장하지 않고 보낼 때 회원에서 읽는다. 탈퇴한 회원과 확인 중(`UNDER_REVIEW`)인 예약에는 보내지 않는다.
- **상태:** `SENT`는 SES가 받았다는 뜻이고 받은편지함에 닿았다는 뜻은 아니다. Mock이면 `SIMULATED`라 화면이 보냈다고 쓰지 않게 한다.
- **다시 보내기:** 여행마다 24시간에 5번(`DOCUMENT429_1`). 보낼 메일이 이미 있으면 늘리지 않는다.
- 확인 중인 예약은 결제가 취소됐을 수 있어 문서를 주지 않는다(목록은 빈 배열, 내려받기 · 다시 보내기는 `DOCUMENT409_1`). 취소하는 중에도 같다(`DOCUMENT409_2`).

### 결제 내역 (`checkout`)

`GET /payments`는 결제한 주문을 최근 순으로 준다. 내 여행과 달리 예약에 실패해 돌려준 결제도 나온다. 금액과 시각은 원장(`CUSTOMER_PAYMENT` · `CUSTOMER_REFUND`)에서 읽는다.

- 나오는 주문: 결제 키를 받은 주문과, 결제됐는지 몰라 확인 중인 주문. 결제하기 전에 끝난 주문은 나오지 않는다.
- `tripId`가 있으면 내 여행에 있는 주문이라 상세와 영수증을 볼 수 있다. 예약에 실패한 주문은 영수증이 없다.
- 주문 ID로 나눠 읽는다(`before` · `nextBefore`). 읽는 사이 새 주문이 생겨도 같은 줄이 두 번 나오지 않는다.

### 알림 (`notification`)

화면 위 종에 보이는 알림이다. 예약 확정 · 실패 · 확인 중 · 취소 완료 · 취소 거절과 출발 전 안내(일주일 전 · 하루 전)를 알린다.

- 주문 결과를 적는 트랜잭션에서 `CheckoutNoticeEvent`를 받아 한 줄을 함께 적는다. 결과가 되돌려지면 알림도 남지 않는다.
- 종류(`type`)와 주문 이름(`subject`)만 준다. 문장과 이동할 곳은 화면이 정한다.
- 목록을 읽는 것만으로는 읽음이 되지 않는다. 화면이 보여 준 가장 최근 알림까지 `POST /notifications/read`로 알린다. 그사이 새로 온 알림은 읽지 않은 채 남는다.
- 실시간으로 밀어 주지 않는다. 화면이 옮겨질 때 읽지 않은 수를 다시 읽는다. 탈퇴하면 모두 지운다.

### 운영 알림 (`ops`)

사람이 확인해야 하는 일을 5분마다(`trupass.ops.alert-interval`) 찾아 팀 메신저로 보낸다. `TRUPASS_OPS_WEBHOOK_URL`에 Slack 수신 웹훅 주소를 넣으면 켜진다. Discord면 웹훅 주소 끝에 `/slack`을 붙인다. 비어 있으면 보내지 않는다.

- **알리는 일:** 자동으로 되돌리지 못해 멈춘 주문(`NEEDS_MANUAL_REVIEW`), 1시간 넘게 끝나지 않는 주문, 결제사와 원장이 다른 주문(`payment_differences`. 취소하는 중이면 잠깐 다를 수 있어 한 번 더 봐도 다른 것만), 끝내 보내지 못한 메일, 26시간 넘게 성공하지 못했거나 멈춘 하루 백업. 취소 · 탈퇴처럼 보내지 않기로 한 메일은 뺀다.
- 백업은 서버의 `db-backup` 컨테이너가 한다. 10분마다 상태를 `backup_status`(V38)에 적고, core는 읽기만 한다. 적힌 상태가 없으면(로컬) 알리지 않는다.
- 도메인마다 `OpsIssueSource`로 열려 있는 일을 준다. `ops`는 다른 도메인을 모른다. 최근 몇 건만 보면 쌓인 일이 나머지를 가리므로, 번호 순으로 500건씩 끝까지 읽고 이미 알린 것을 뺀다. 메일은 알림에 쓰는 칸만 글자로 읽어, 이 버전이 모르는 종류가 적힌 행 하나가 나머지 알림을 막지 않는다.
- 새로 생긴 일만 한 글로 묶어 보낸다. 보낸 다음에 `ops_alerts`(V35)에 적으므로, 보내지 못하면 다음 차례에 다시 보내고 드물게 두 번 갈 수 있다. 풀렸다가 다시 생긴 일은 다시 알린다.
- 급한 것부터 한 글에 15건까지 적는다(`OpsIssue.Level`): 돈(멈춘 주문 · 끝나지 않는 주문 · 결제 차이) → 데이터(백업) → 메일. 돈 · 데이터 문제가 15건을 넘으면 적은 것만 알린 것으로 하고 나머지는 다음 차례에 이어 적는다. 메일만 넘치면 수만 적고("외 N건") 모두 알린 것으로 한다.
- 한 도메인을 읽다 실패하면 앞에서 찾은 일까지만 알리고, 나머지는 다음 차례에 다시 찾는다.
- 주문번호 · 오류 코드 · 금액만 보낸다. 이름 · 이메일 · 카드 정보는 넣지 않는다.
- 웹훅 주소는 비밀이다. 호출 로그를 남기는 공통 HTTP 클라이언트를 쓰지 않고, 실패해도 상태 코드나 예외 종류만 남긴다.

자세한 결정 배경은 [ADR-0002](adr/0002-money-flow-user-trupass-merchant.md).

## 공통 HTTP 클라이언트와 로그

외부 호출은 Spring `RestClient`로 하고, client 구현체는 `ClientConfig`에서 `RestClient.Builder`에 `clone().baseUrl(...)`만 붙여 받는다.

- 연결·읽기 타임아웃 기본값: `trupass.http.connect-timeout`(2s), `trupass.http.read-timeout`(5s)
- `global/web/CheckoutContextInterceptor`: MDC `checkout_id`를 `X-Checkout-Id` 헤더로 전파하고 호출 결과를 구조화 로그로 남긴다.
- `global/web/CheckoutIdMdcFilter`: 들어오는 요청의 `X-Checkout-Id`를 MDC에 넣는다.
- `Idempotency-Key`: `restClient.post()...headers(key.asHeader())`

로그는 Spring Boot 기본 structured logging(ECS JSON)으로 남기고, MDC `checkout_id`가 필드로 함께 찍힌다.

## 배포 단계

| 단계 | 형태 | 상태 |
| --- | --- | --- |
| 0 | 로컬 `docker compose` (`infra/docker-compose.yml`) | ✅ |
| 1 | EC2 한 대 + docker compose + Caddy 자동 TLS (`infra/docker-compose.prod.yml`), 메일은 Amazon SES. FE는 Vercel | ✅ 운영 중. [운영 안내](operations.md) |
| 2~3 | ECS/EKS | ❌ |
