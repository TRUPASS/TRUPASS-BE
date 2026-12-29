# 자동 결제 API

검색할 때 패스키로 서명해 자동 결제를 켜면, 서버가 1순위 조합을 메일로 알리고 고른 시간(기본 3분)만큼 기다린 뒤 등록된 카드로 결제한다. 이 문서는 프론트와 백엔드가 맞춘 요청 · 응답 모양이다.

- 응답은 다른 API처럼 `{"isSuccess", "code", "message", "result"}`로 감싼다. 아래 예시는 `result` 안쪽이다.
- 시각은 모두 UTC(ISO 8601)이고, 금액은 원 단위 정수다.
- 기능은 서버 설정으로 켠다. 기본은 꺼짐이다.

## 한눈에

| 호출 | 로그인 | 하는 일 |
| --- | --- | --- |
| `GET /auto-payments/me` | 필요 | 스위치를 보여 줄지, 지금 켤 수 있는지, 기다리는 자동 결제가 있는지 |
| `POST /auto-payments/signing-options` | 필요 | 자동 결제를 켤 조건에 서명할 준비를 한다(2장) |
| `POST /searches` | 필요 + 패스키 | 요청에 서명한 `autoPayment`를 더하면 자동 결제를 켠 검색을 시작한다 |
| `GET /searches/{searchId}/versions/{versionNo}/auto-payment` | 필요 | 그 검색의 자동 결제 상태 |
| `POST /auto-payments/{autoPaymentId}/cancel` | 필요 | 화면에서 멈춘다 |
| `POST /auto-payments/cancel-by-token` | 없음 | 메일 링크의 토큰으로 멈춘다 |
| `POST /price-watches` | 필요 + 패스키 | 조건부 자동 결제를 건다(9장) |
| `GET /price-watches` | 필요 | 내 조건부 자동 결제 목록 |
| `POST /price-watches/{priceWatchId}/cancel` | 필요 | 조건부 자동 결제를 멈춘다 |
| `POST /mandates/signing-options` | 필요 | `approvalMode`에 `AUTO_AFTER_NOTICE`를 받는다 |
| `GET /checkouts/{checkoutId}` | 필요 | 응답에 `autoPaid`가 더해진다 |

## 자동 결제 한 건 (`AutoPayment`)

여러 응답에 같은 모양으로 들어간다.

```json
{
  "autoPaymentId": 31,
  "searchId": 12,
  "versionNo": 1,
  "status": "SCHEDULED",
  "reason": null,
  "charge": "NONE",
  "checkoutId": 88,
  "orderName": "대한항공 항공권 · 도쿄 신주쿠 호텔 2박",
  "amount": 412000,
  "searchedAmount": 405000,
  "currency": "KRW",
  "card": { "cardCompany": "현대카드", "cardLast4": "1234" },
  "noticeSentAt": "2026-12-26T03:00:12Z",
  "scheduledAt": "2026-12-26T03:03:12Z",
  "cancellable": true,
  "maxAmount": 500000,
  "createdAt": "2026-12-26T02:59:20Z",
  "finishedAt": null
}
```

| 칸 | 뜻 |
| --- | --- |
| `status` | 아래 표 |
| `reason` | `SKIPPED` · `CANCELLED` · `FAILED`일 때 까닭. 그 밖에는 null. 모르는 값이면 "자동 결제하지 않았습니다"로 보여 준다 |
| `charge` | 돈이 어떻게 됐는지. `NONE` 빠지지 않음 · `PENDING` 결제하는 중 · `PAID` 결제함 · `REFUNDED` 결제했다가 모두 돌려줌 · `UNDER_REVIEW` 운영자가 확인 중 |
| `checkoutId` · `orderName` · `amount` · `searchedAmount` · `card` | 견적을 받기 전에는 모두 null이다. `amount`가 확정 금액(판매자 견적)이고 이 금액으로 결제한다. `searchedAmount`와 다르면 금액이 바뀐 것이다 |
| `noticeSentAt` · `scheduledAt` | 조합 안내 메일을 보낸 시각과 결제 예정 시각(보낸 시각 + 고른 대기 시간). 메일을 보내기 전에는 null이다 |
| `cancellable` | 지금 멈출 수 있는지(`PREPARING` · `SCHEDULED`) |
| `maxAmount` | 확정 금액이 이 금액을 넘으면 결제하지 않는다. 켤 때 고른 최대 금액이거나 조건부 자동 결제의 목표가다. 서명을 받기 전에 켠 옛것은 null |

### 상태와 화면

| `status` | 뜻 | 화면 |
| --- | --- | --- |
| `PREPARING` | 검색 중이거나, 견적을 확인하거나, 메일을 보내는 중 | 아직 시간을 세지 않는다고 적는다. `amount`가 null이면 "조건 확인 중", 있으면 "메일 보내는 중"이다 |
| `SCHEDULED` | 메일을 보냈고 결제할 때까지 세는 중 | `scheduledAt - serverTime`으로 남은 시간을 보여 준다 |
| `PAYING` | 결제와 예약을 진행하는 중 | 결제 진행 화면(`GET /checkouts/{checkoutId}`)으로 간다 |
| `COMPLETED` | 예약 확정 | 결제 완료 화면으로 간다 |
| `SKIPPED` | 조건이 맞지 않아 결제하지 않음 | 까닭과 직접 결제 버튼 |
| `CANCELLED` | 사용자가 멈춤 | 멈췄다는 안내와 직접 결제 버튼 |
| `FAILED` | 결제 직전 확인, 결제, 예약 가운데 하나가 실패 | 까닭, `charge`에 따른 돈 안내, 직접 결제 버튼. `charge`가 `UNDER_REVIEW`면 결제가 끝났는지 아직 모르므로 직접 결제 버튼을 두지 않고, 같은 여행을 다시 결제하지 말라고 적고 결제 진행 화면으로 보낸다 |

0초가 되면 화면이 결제를 요청하지 않는다. 상태만 다시 읽는다. 서버가 5초마다 확인하므로 `PAYING`으로 바뀌기까지 몇 초 걸린다.

### `reason`

`SKIPPED` — 결제하지 않고 직접 결제로 넘긴다. `charge`는 늘 `NONE`이다.

| 값 | 뜻 |
| --- | --- |
| `SEARCH_FAILED` | 검색이 실패했다 |
| `TRAVELER_COUNT_MISMATCH` | 문장에서 읽은 인원과 고른 여행자 수가 다르다 |
| `TRAVELER_CHANGED` | 고른 여행자를 지웠거나 여권 정보를 지웠다 |
| `PASSPORT_EXPIRES` | 여행이 끝나기 전에 만료되는 여권이 있다 |
| `OVER_BUDGET` | 확정 금액이 적은 예산을 넘는다 |
| `OVER_MAX_AMOUNT` | 확정 금액이 켤 때 고른 최대 금액을 넘는다 |
| `OVER_TARGET` | 확정 금액이 조건부 자동 결제의 목표가를 넘는다 |
| `NIGHT_NOT_AGREED` | 밤에 결제하게 되는데 동의하지 않았다(조건부 자동 결제) |
| `TERMS_NOT_SIGNED` | 결제할 내용이 서명한 조건과 맞지 않거나 서명한 기록이 없다. 결제 직전에 걸리므로 `FAILED`로 끝난다 |
| `OVER_PAYMENT_LIMIT` | 결제 권한의 1회 한도를 넘는다 |
| `OVER_MONTHLY_LIMIT` | 결제 권한의 월 한도를 넘는다 |
| `MANDATE_UNAVAILABLE` | 결제 권한이 폐기 · 만료됐거나 자동 결제를 허락하지 않는다 |
| `CARD_UNAVAILABLE` | 결제할 카드를 쓸 수 없다 |
| `DATE_CONFLICT` | 같은 날짜에 이미 확정된 여행이 있다 |
| `QUOTE_FAILED` | 판매자 견적을 받지 못했다 |
| `QUOTE_TOO_SHORT` | 견적이 결제할 시각 전에 만료된다 |
| `NOTICE_NOT_SENT` | 검색이 끝나고 2분 안에 조합 안내 메일을 보내지 못했다 |
| `FEATURE_OFF` | 서버에서 자동 결제를 껐다 |

`CANCELLED` — 사용자가 한 일로 멈췄다. `charge`는 늘 `NONE`이다.

| 값 | 뜻 |
| --- | --- |
| `USER` | 화면에서 멈췄다 |
| `MAIL_LINK` | 메일 링크로 멈췄다 |
| `SEARCH_CANCELED` | 검색을 취소했다 |
| `COMBINATION_CHANGED` | 조합을 바꿨다 |
| `REVISION_REQUESTED` | 수정 요청을 보냈다 |
| `DIRECT_PAYMENT` | 직접 결제를 시작했다 |
| `WITHDRAWN` | 탈퇴했다 |

`FAILED` — 다시 결제하지 않는다.

| 값 | 뜻 | `charge` |
| --- | --- | --- |
| `QUOTE_EXPIRED` | 결제하기 전에 견적이 만료됐다 | `NONE` |
| `OVER_PAYMENT_LIMIT` · `OVER_MONTHLY_LIMIT` · `MANDATE_UNAVAILABLE` · `CARD_UNAVAILABLE` | 기다리는 사이에 한도를 다 썼거나 권한 · 카드가 바뀌었다 | `NONE` |
| `DATE_CONFLICT` | 기다리는 사이에 같은 날짜의 다른 여행이 확정됐다 | `NONE` |
| `OTHER_PAYMENT_RUNNING` | 다른 주문을 결제하는 중이었다 | `NONE` |
| `CARD_DECLINED` | 카드 결제가 승인되지 않았다 | `NONE` |
| `BOOKING_FAILED` | 항공이나 숙소를 예약하지 못했다 | `NONE`(결제 전) 또는 `REFUNDED` |
| `UNDER_REVIEW` | 자동으로 끝내지 못해 운영자가 확인하고 있다 | `UNDER_REVIEW` |
| `PAYMENT_FAILED` | 그 밖의 까닭으로 결제하지 못했다 | `NONE` |

## 1. 켤 수 있는지 — `GET /auto-payments/me`

새 검색 화면을 열 때, 그리고 내 여행 · 알림 화면에 기다리는 자동 결제를 보여 줄 때 부른다.

```json
{
  "serverTime": "2026-12-26T03:01:00Z",
  "available": true,
  "blocked": { "code": "MANDATE404_2", "message": "사용할 수 있는 결제 권한이 없습니다. 결제 권한을 먼저 등록해 주세요." },
  "pending": null
}
```

- `available`이 false면 스위치를 숨긴다. 기능이 꺼져 있거나 이 회원에게 열지 않았다는 뜻이다.
- `blocked`는 지금 켜면 서명 준비가 돌려줄 오류다. 켤 수 있으면 null이다. `available`이 false면 `AUTOPAY503_1`이다.
  - `MANDATE404_2`: 결제 권한 등록 화면으로 안내한다.
  - `MANDATE409_2`: 권한은 있지만 자동 결제를 허락하지 않았다. 폐기하고 새로 등록하라고 안내한다.
  - `MANDATE422_1`: 권한이 항공과 숙소를 모두 허락하지 않는다.
  - `PAYMENT404_2`: 연결된 카드를 쓸 수 없다.
  - `AUTOPAY409_1`: 기다리는 자동 결제가 있다. `pending`을 보여 준다.
- `pending`은 기다리거나 결제하는 중인 자동 결제(`AutoPayment`)다. 한 사람에 하나뿐이고, 없으면 null이다.
- 결제할 카드와 한도는 지금 있는 결제 권한 조회로 보여 준다.

## 2. 켜고 검색하기

켜지 않은 검색은 `autoPayment` 없이 `POST /searches`만 부른다. 켤 때는 두 단계다. 켤 때마다 한 번 서명한다.

### 켜기 1 · 서명 준비 — `POST /auto-payments/signing-options`

```json
{
  "flightSentence": "1월 9일부터 2박 3일 도쿄, 2명, 100만 원",
  "staySentence": "",
  "experienceSentence": "",
  "travelerIds": [3, 4],
  "maxAmount": 1000000,
  "waitMinutes": 3,
  "personalInfoAgreed": true
}
```

- 문장 3개는 곧 시작할 검색의 문장이다.
- `travelerIds`는 1~10명이고 중복 없이 보낸다. `personalInfoAgreed`는 true여야 한다(항공사와 숙소에 여행자 정보를 제공하는 데 동의).
- `maxAmount`는 필수다. 확정 금액(항공 + 숙소)이 이 금액을 넘으면 결제하지 않는다. 결제 권한의 1회 한도까지 정할 수 있으므로 그 한도를 함께 보여 준다.
- `waitMinutes`는 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간이다. 3~7분이고 없으면 3이다.

응답의 `terms`를 화면에 그대로 보여 주고 `publicKey`를 `startAuthentication()`에 넘긴다. 조건 전체에 서명하므로 하나라도 바꾸면 서명 준비부터 다시 한다. 검색은 아직 시작하지 않고 하루 검색 횟수도 줄지 않는다.

```json
{
  "signingRequestId": "aps_…",
  "terms": {
    "flightSentence": "1월 9일부터 2박 3일 도쿄, 2명, 100만 원",
    "staySentence": "",
    "experienceSentence": "",
    "travelerIds": [3, 4],
    "maxAmount": 1000000,
    "currency": "KRW",
    "waitMinutes": 3
  },
  "signedPayload": "{…}",
  "publicKey": { "challenge": "…" },
  "expiresAt": "2026-12-26T03:04:20Z"
}
```

### 켜기 2 — `POST /searches`

```json
{
  "flightSentence": "1월 9일부터 2박 3일 도쿄, 2명, 100만 원",
  "staySentence": "",
  "experienceSentence": "",
  "autoPayment": {
    "signingRequestId": "aps_…",
    "credential": { "…": "startAuthentication()이 돌려준 값 그대로" }
  }
}
```

- 문장은 서명한 문장과 같아야 한다(앞뒤 공백은 보지 않는다).
- 같은 로그인 세션에서 `expiresAt` 전에 한 번만 보낼 수 있다. 응답을 받지 못했으면 다시 보내지 말고 `GET /auto-payments/me`의 `pending`을 본다. 없으면 서명 준비부터 다시 한다.
- 서명 없이 `travelerIds`만 보내던 예전 모양은 `COMMON400_1`로 거절한다.
- 응답은 지금의 응답에 `autoPaymentId`가 더해진다. 켜지 않았으면 null이다.

```json
{
  "searchId": 12,
  "versionNo": 1,
  "status": "IN_PROGRESS",
  "progressStep": "PARSING",
  "startedAt": "2026-12-26T02:59:20Z",
  "autoPaymentId": 31
}
```

자동 결제를 켤 수 없으면 **검색도 시작하지 않는다.** 화면이 까닭을 보여 주고, 사용자가 끄거나 고친 뒤 다시 시작한다. 하루 검색 횟수도 줄지 않는다. 서명한 뒤 바뀌었을 수 있어 두 단계 모두 조건을 본다.

| 코드 | HTTP | 뜻 |
| --- | --- | --- |
| `COMMON400_1` | 400 | 여행자가 없거나 10명을 넘거나 겹친다. 동의하지 않았다. 최대 금액이나 대기 시간이 틀렸다. 서명이 없다 |
| `AUTOPAY400_1` | 400 | 서명을 확인하지 못했거나 서명한 문장과 다르다. 서명 준비부터 다시 한다 |
| `AUTOPAY410_1` | 410 | 서명 요청이 없다(만료 · 이미 씀 · 새 요청으로 바뀜 · 다른 로그인 세션) |
| `AUTOPAY503_1` | 503 | 자동 결제를 켤 수 없는 서버이거나 이 회원에게 열지 않았다 |
| `AUTOPAY503_2` | 503 | 서명 요청 저장소 장애. 잠시 뒤 다시 한다 |
| `AUTOPAY409_1` | 409 | 이미 기다리는 자동 결제가 있다. 먼저 멈추면 켤 수 있다 |
| `MANDATE404_2` | 404 | 유효한 결제 권한이 없다 |
| `MANDATE409_2` | 409 | 지금 결제 권한은 자동 결제를 허락하지 않는다(승인 방식이 `AUTO_AFTER_NOTICE`가 아니다) |
| `MANDATE422_1` | 422 | 결제 권한이 항공과 숙소를 모두 허락하지 않는다 |
| `MANDATE422_2` · `MANDATE422_3` | 422 | 최대 금액이 결제 권한의 1회 · 월 한도를 넘는다 |
| `MANDATE500_1` | 500 | 서명 원본을 보관하지 못했다. 서명 준비부터 다시 한다 |
| `PASSKEY403_1` | 403 | 등록한 패스키가 없다 |
| `PAYMENT404_2` | 404 | 결제 권한에 연결된 카드를 쓸 수 없다 |
| `TRAVELER404_1` | 404 | 내 여행자가 아니다 |
| `CHECKOUT400_3` | 400 | 여권 정보가 없는 여행자가 있다 |
| `CHECKOUT503_1` | 503 | 결제사 설정 때문에 주문을 시작할 수 없다 |
| `SEARCH409_1` · `SEARCH429_1` | 409 · 429 | 지금과 같다 |

여권은 국내 여행도 있어야 한다. 지금의 주문 만들기(`POST /checkouts`)와 같은 조건이다.

## 3. 상태 읽기 — `GET /searches/{searchId}/versions/{versionNo}/auto-payment`

```json
{
  "serverTime": "2026-12-26T03:01:00Z",
  "autoPayment": { "autoPaymentId": 31, "status": "SCHEDULED", "scheduledAt": "2026-12-26T03:03:12Z" }
}
```

(예시는 `AutoPayment`의 칸을 줄여 적었다. 실제로는 모두 온다.)

- 자동 결제를 켜지 않은 검색이면 `autoPayment`가 null이다. 오류가 아니다. 수정 요청으로 만든 새 버전도 null이다.
- 남은 시간은 `scheduledAt - serverTime`으로 계산한다. 기기의 시계를 쓰지 않는다.
- 다시 읽는 간격은 `PREPARING`과 0초가 된 뒤에는 2초, 결제를 기다리는 동안에는 10초를 권한다. `PAYING`부터는 `GET /checkouts/{checkoutId}`를 읽는다.
- 조합 그림은 `GET …/combination`으로, 항목별 금액은 `GET /checkouts/{checkoutId}`의 `items`로 그린다.
- 검색이 없으면 `SEARCH404_1`, 버전이 없으면 `SEARCH404_2`다.

## 4. 화면에서 멈추기 — `POST /auto-payments/{autoPaymentId}/cancel`

본문은 없다. 응답은 3번과 같은 모양이다.

- `PREPARING` · `SCHEDULED`면 `CANCELLED`(`reason = USER`)로 바뀐다. 검색하는 중에도 멈출 수 있고, 검색은 계속된다.
- 이미 `CANCELLED` · `SKIPPED`면 바꾸지 않고 지금 상태를 200으로 준다. 두 번 눌러도 된다.

| 코드 | HTTP | 뜻 |
| --- | --- | --- |
| `AUTOPAY404_1` | 404 | 없거나 내 것이 아니다 |
| `AUTOPAY409_2` | 409 | 결제가 이미 시작돼 멈출 수 없다(`PAYING` · `COMPLETED` · `FAILED`). 예약이 끝나면 내 여행에서 취소하라고 안내한다 |

## 5. 메일에서 멈추기 — `POST /auto-payments/cancel-by-token`

`Authorization` 헤더 없이 부른다.

```json
{ "token": "Zk3v…43글자" }
```

```json
{ "status": "CANCELLED" }
```

- 메일 링크는 `{프론트 주소}/auto-payment/stop#token=…`이다. 토큰을 `#` 뒤에 두어 서버 · 프록시 · 분석 도구의 기록에 남지 않게 한다.
- 화면은 `location.hash`에서 토큰을 꺼내고, 바로 주소에서 지운다(`history.replaceState`). 저장소에 두지 않는다.
- 화면을 여는 것만으로는 멈추지 않는다. 버튼을 눌렀을 때만 보낸다. 조합이나 금액은 주지 않으므로 화면에 보여 줄 수 없다.
- 이미 멈췄거나 결제하지 않고 끝났으면 200으로 그 상태(`CANCELLED` · `SKIPPED`)를 준다. 버튼을 두 번 눌러도 실패로 보이지 않는다.

| 코드 | HTTP | 뜻 |
| --- | --- | --- |
| `COMMON400_1` | 400 | 토큰이 비었거나 너무 길다 |
| `AUTOPAY404_2` | 404 | 쓸 수 없는 링크다 |
| `AUTOPAY409_2` | 409 | 결제가 이미 시작돼 멈출 수 없다 |

## 6. 결제 권한 — `AUTO_AFTER_NOTICE`

`POST /mandates/signing-options`의 `approvalMode`에 `AUTO_AFTER_NOTICE`(조합을 메일로 알리고 3분 뒤 자동 결제)를 더한다. 결제 권한을 돌려주는 응답에도 이 값이 온다.

- `AUTO_WITHIN_LIMIT`는 자동 결제에 동의한 것으로 보지 않는다. 승인 방식은 서명한 뒤 바꿀 수 없으므로 폐기하고 새로 등록한다.
- `AUTO_AFTER_NOTICE` 권한으로 **직접 결제할 때는 패스키 확인을 받는다**(`passkeyRequired = true`). 메일로 알리지 않고 바로 결제하는 데 동의한 것은 아니기 때문이다.
- 기능이 꺼져 있어도 이 값으로 등록할 수 있다. 등록 화면에 선택지를 보여 줄지는 `GET /auto-payments/me`의 `available`로 정한다.

## 7. 직접 결제와 함께 쓸 때

- 자동 결제가 기다리는 동안 `POST /checkouts`나 `POST /checkouts/{checkoutId}/approve`를 부르면 자동 결제를 먼저 멈춘다(`DIRECT_PAYMENT`). 다른 검색의 주문이어도 같다. 결제 확인 화면을 열기 전에 알려 준다.
- `PUT …/combination`으로 다른 조합을 고르거나 `POST /searches/{searchId}/versions`로 수정 요청을 보내면 그 검색의 자동 결제를 멈춘다. 같은 조합을 다시 보낸 것은 바꾼 것이 아니다.
- `GET /checkouts/{checkoutId}`의 `autoPaid`가 true면 자동 결제로 승인된 주문이다. 결제 진행 · 완료 화면의 "자동 결제" 표시에 쓴다.

## 8. 메일과 알림

| 메일 | 보내는 때 |
| --- | --- |
| 조합 안내 | 견적과 조건 확인이 끝난 직후. 검색이 끝나고 2분 안에 보내지 못하면 결제하지 않는다 |
| 예약 확정 | 지금과 같다 |
| 결제하지 못함 | `SKIPPED` · `FAILED`로 끝난 직후. 까닭, 돈이 빠졌는지, 결과 화면 링크를 적는다 |

사용자가 멈춘 경우(`CANCELLED`)에는 메일을 보내지 않는다. 메일에 여권 정보와 여행자 이름은 넣지 않는다.

`SKIPPED`이거나 결제를 시작하지 못한 `FAILED`면 화면 알림(`GET /notifications`)에 새 종류 `AUTO_PAYMENT_NOT_PAID`가 온다. 이 알림은 `checkoutId`가 null이고 새 칸 `searchId`가 있다(다른 알림은 `searchId`가 null). 누르면 그 검색의 결과 화면으로 보낸다. `subject`는 주문 이름이고, 견적을 받기 전에 끝났으면 "AI 자동 결제"다. 결제를 시작한 뒤의 결과는 지금 있는 `BOOKING_CONFIRMED` · `BOOKING_FAILED` · `BOOKING_UNDER_REVIEW`로 온다.

## 9. 조건부 자동 결제 — `/price-watches`

끝난 검색의 조건으로 고른 시각에 다시 검색하고, 항공 + 숙소 합계가 목표가 이하가 되면 조합을 메일로 알리고 고른 시간만큼 기다린 뒤 결제한다. 한 사람에 하나만 걸 수 있다. 조건을 바꾸려면 멈추고 다시 건다.

### 걸기 1 · 서명 준비 — `POST /price-watches/signing-options`

```json
{
  "searchId": 120,
  "versionNo": 1,
  "targetAmount": 500000,
  "deadline": "2026-12-10",
  "travelerIds": [7, 8],
  "intervalHours": 12,
  "checkHour": 9,
  "waitMinutes": 3,
  "nightPaymentAgreed": false,
  "personalInfoAgreed": true
}
```

| 값 | 뜻 | 없으면 |
| --- | --- | --- |
| `deadline` | 한국 날짜. 그날까지 찾는다 | 필수 |
| `intervalHours` | 다시 검색하는 간격. `12` 또는 `24` | `12` |
| `checkHour` | 검색할 시간대(한국 시간, 0~23). 간격이 12시간이면 12시간 뒤에도 검색하므로 9와 21은 같다 | `9` |
| `waitMinutes` | 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간. 3~7분 | `3` |
| `nightPaymentAgreed` | 밤(23시~8시)에도 결제하는 데 동의 | `false` |

검색하는 시각이 밤에 걸리면(간격이 24시간이면 23시대와 0~7시대, 12시간이면 8 · 9 · 10시대(20 · 21 · 22시대)를 뺀 모두) "자는 동안 결제될 수 있다"고 알리고 `nightPaymentAgreed`를 받는다.

응답의 `terms`를 화면에 그대로 보여 주고 `publicKey`를 `startAuthentication()`에 넘긴다. 이 조건 전체에 서명하므로 하나라도 바꾸면 서명 준비부터 다시 한다. `checkTimes`의 분은 서버가 정한다.

```json
{
  "signingRequestId": "pws_…",
  "terms": {
    "searchId": 120,
    "versionNo": 1,
    "destination": "도쿄",
    "departureDate": "2026-12-18",
    "returnDate": "2026-12-20",
    "targetAmount": 500000,
    "currency": "KRW",
    "deadline": "2026-12-10",
    "travelerIds": [7, 8],
    "intervalHours": 12,
    "checkTimes": ["09:17", "21:17"],
    "waitMinutes": 3,
    "nightPaymentAgreed": false
  },
  "signedPayload": "{…}",
  "publicKey": { "challenge": "…" },
  "expiresAt": "2026-12-01T00:05:00Z"
}
```

### 걸기 2 — `POST /price-watches`

```json
{ "signingRequestId": "pws_…", "credential": { "…": "startAuthentication()이 돌려준 값 그대로" } }
```

같은 로그인 세션에서 `expiresAt` 전에 한 번만 보낼 수 있다. 응답은 아래 한 건이다.

```json
{
  "priceWatchId": 3,
  "status": "WATCHING",
  "reason": null,
  "sourceSearchId": 120,
  "sourceVersionNo": 1,
  "destination": "도쿄",
  "departureDate": "2026-12-18",
  "returnDate": "2026-12-20",
  "targetAmount": 500000,
  "currency": "KRW",
  "deadline": "2026-12-10",
  "intervalHours": 12,
  "checkTimes": ["09:17", "21:17"],
  "waitMinutes": 3,
  "nightPaymentAgreed": false,
  "roundCount": 0,
  "lastAmount": null,
  "lowestAmount": null,
  "lastCheckedAt": null,
  "nextCheckAt": "2026-12-01T00:17:00Z",
  "roundSearchId": null,
  "active": true,
  "createdAt": "2026-12-01T00:00:00Z",
  "finishedAt": null
}
```

| 코드 | 뜻 |
| --- | --- |
| `AUTOPAY400_1` | 서명을 확인하지 못했다. 서명 준비부터 다시 한다 |
| `AUTOPAY409_3` | 이미 건 것이 있다 |
| `AUTOPAY410_1` | 서명 요청이 없다(만료 · 이미 씀 · 새 요청으로 바뀜 · 다른 로그인 세션) |
| `AUTOPAY422_1` | 지금 가격이 이미 목표가 이하다. 바로 결제하게 안내한다 |
| `AUTOPAY422_2` | 기한이 내일부터 30일 안, 출발일 전날까지가 아니다 |
| `AUTOPAY422_3` | 결제 권한이 기한 전에 끝난다 |
| `AUTOPAY422_4` | 검색하는 시각이 밤에 걸리는데 동의하지 않았다 |
| `AUTOPAY503_2` | 서명 요청 저장소 장애. 잠시 뒤 다시 한다 |
| `MANDATE422_2` · `MANDATE422_3` | 목표가가 결제 권한의 1회 · 월 한도를 넘는다 |
| `COMBINATION409_1` · `SEARCH409_4` | 끝나지 않은 검색이거나, 이 기능이 생기기 전에 한 검색이다 |

결제 권한 · 카드 · 여행자 오류는 자동 결제를 켤 때와 같다.

### 상태

| `status` | 뜻 |
| --- | --- |
| `WATCHING` | 다음 회차(`nextCheckAt`)를 기다린다 |
| `SEARCHING` | 다시 검색하는 중 |
| `BUYING` | 목표가에 닿아 자동 결제로 넘겼다. `GET /searches/{roundSearchId}/versions/1/auto-payment`로 남은 시간과 결제 상태를 읽는다 |
| `COMPLETED` | 예약을 확정했다 |
| `EXPIRED` | 기한까지 목표가에 닿지 않았다 |
| `CANCELLED` | 사용자가 멈췄다(`reason`은 자동 결제와 같다) |
| `FAILED` | 결제할 수 없게 됐거나 결제에 실패했다(`reason`은 자동 결제와 같다) |

`lastAmount`가 null이면 조건을 지킨 조합이 없었거나 아직 확인하지 않았다.

### 목록 · 멈추기

- `GET /price-watches` → `{"serverTime": …, "priceWatches": [ … ]}`. 최근에 건 것부터 20개이고, `active`가 true인 것은 많아야 하나다.
- `POST /price-watches/{priceWatchId}/cancel` → 한 건. 결제를 기다리는 중이면 자동 결제도 함께 멈춘다. 이미 끝났으면 그대로 준다. 내 것이 아니면 `AUTOPAY404_3`, 결제를 시작했으면 `AUTOPAY409_2`.

### 알림

`BUYING`부터의 결과는 8장과 같다. 그 전에 `EXPIRED`나 `FAILED`로 끝나면 화면 알림 `PRICE_WATCH_ENDED`가 온다. `searchId`는 조건을 가져온 검색이고 `subject`는 "도쿄 조건부 자동 결제"다. 메일은 보내지 않는다.
