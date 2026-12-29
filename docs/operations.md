# 운영 안내

운영 서버(EC2 한 대)를 준비하고, 배포하고, 되돌리고, 복구하는 방법이다. 전체 그림은 [README의 "운영 아키텍처"](../README.md#운영-아키텍처), 로컬 개발은 [개발 안내](development.md)에 있다.

- [배포](#배포): [패스키 설정](#패스키를-처음-켤-때) · [감사 보관소 볼륨](#감사-보관소-볼륨이-이미-있을-때) · [감사 보관소를 S3로](#감사-보관소를-s3로-바꿀-때) · [AI 자동 결제 끄기](#ai-자동-결제를-끌-때) · [패스키 초기화](#패스키를-모두-잃은-사용자의-초기화) · [수동 배포와 롤백](#수동-배포와-롤백)
- [감사 보관소 S3 (운영)](#감사-보관소-s3-운영)
- [예약 확정 메일 SES (운영)](#예약-확정-메일-ses-운영)
- [유료 검색 공급사 · 환율 · 여행 정보 (운영)](#유료-검색-공급사--환율--여행-정보-운영)
- [DB 백업과 복구](#db-백업과-복구)

## 배포

![main에 머지하면 이미지를 만들어 GHCR에 올리고, EC2에서 DB 백업, 컨테이너 교체, 상태 확인을 거치는 순서](diagrams/deploy.png)

main에 머지하면 바로 운영에 올라가고 자동 롤백은 없다. Flyway는 DB를 되돌리지 않으므로, 되돌리기 전에 [수동 배포와 롤백](#수동-배포와-롤백)을 먼저 읽는다.

- **0단계:** 로컬 `infra/docker-compose.yml`
- **1단계:** EC2 한 대 + `infra/docker-compose.prod.yml` + Caddy 자동 TLS(`infra/caddy/Caddyfile`). 이미지는 main 머지 시 `ghcr.io/trupass/trupass-{core,mock-merchant,agent}`로 push된다. FE는 Vercel.
- 운영 주소: API `https://api.trupass.online`(EC2, Caddy), FE `https://www.trupass.online`(Vercel).
- main에 머지되면 `docker-publish.yml`이 이미지를 push한 뒤 `deploy` job이 EC2에 SSH로 접속해 `infra/` 파일을 맞추고 `docker compose pull` → `up -d --wait`로 배포한다.
  - core가 다시 뜨는 40초쯤 동안 조회(GET)는 Caddy가 최대 60초 기다렸다가 보낸다. 결제 승인 같은 쓰기는 바로 502로 끝난다. 사용자가 떠난 뒤에 실행되지 않게 하려는 것이다.
  - repository secrets: `EC2_HOST`, `EC2_USER`, `EC2_SSH_KEY`(배포 전용 키)
  - 서버에 미리 해 둘 것: `/opt/trupass/.env`(`.env.example`의 운영 키 포함), `docker login ghcr.io`(`read:packages` PAT)

### 패스키를 처음 켤 때

설정이 없어도 서버는 뜨지만 탈퇴 · 결제수단 등록 · 삭제 · 패스키 API가 `PASSKEY503_2`로 닫힌다(로그인 · 검색은 그대로다).

1. 운영 서버 `/opt/trupass/.env`에 `TRUPASS_PASSKEY_RP_ID`(예: `trupass.online`)와 `TRUPASS_PASSKEY_ALLOWED_ORIGINS`(예: `https://www.trupass.online`)를 넣는다. RP ID는 한 번 정하면 바꾸기 어렵다. 바꾸면 등록된 패스키를 모두 쓸 수 없게 된다.
2. `TRUPASS_PASSKEY_ALLOWED_ORIGINS`의 각 origin이 `TRUPASS_CORS_ALLOWED_ORIGINS`에도 그대로 있는지, 호스트가 RP ID와 같거나 그 하위인지 확인한다.
3. `infra/caddy/Caddyfile`(로그에서 `X-Step-Up-Token` 헤더와 일정 공유 링크의 token을 지운다)은 `deploy` job이 서버에 복사하고 `caddy reload`까지 한다. 손으로 배포할 때는 이 파일도 함께 반영한다.
4. 배포 뒤 core 로그에 `패스키 설정 확인` INFO 한 줄이 있고 패스키 설정 ERROR가 없는지 본다.

### 감사 보관소 볼륨이 이미 있을 때

감사 보관소 볼륨(`audit-data`)이 이미 있으면 root 소유라 core(`ubuntu`)가 쓰지 못하고 결제 권한 등록이 `MANDATE500_1`로 실패한다. 새 이미지는 마운트 지점을 `ubuntu` 소유로 만들지만, 이미 만들어진 볼륨에는 적용되지 않는다. 서버(`/opt/trupass`)와 로컬에서 한 번 소유권을 바꾼다.

- 운영: `docker compose -f docker-compose.prod.yml run --rm --no-deps --user root --entrypoint chown core -R ubuntu:ubuntu /app/data/audit`
- 로컬: `docker compose -f infra/docker-compose.yml run --rm --no-deps --user root --entrypoint chown core -R ubuntu:ubuntu /app/data/audit`

### 감사 보관소를 S3로 바꿀 때

아래 ["감사 보관소 S3"](#감사-보관소-s3-운영)의 1~8단계를 **모두** 먼저 끝낸다(콘솔 1~4, EC2 방화벽 설치 5, 역할 연결 6, 홉 제한 7, 확인 8). S3 구현이 들어간 이미지가 main에 배포된 뒤에 바꾼다.

- `deploy` job은 방화벽 파일을 `/opt/trupass/imds-guard/`로 복사만 하고 설치 · 실행하지 않는다. 5단계는 EC2에서 손으로 한다. 이것을 건너뛰고 6 · 7단계만 하면 이 호스트의 모든 컨테이너가 감사 버킷 쓰기 자격 증명을 받는다.
- 8단계에서 core는 `core-ok`, mock-merchant는 `blocked`가 나와야 넘어간다. `NOT blocked`나 `확인 실패`면 바꾸지 않는다.

1. `/opt/trupass/.env`에 `TRUPASS_CLIENTS_AUDIT=s3`, `TRUPASS_AUDIT_S3_BUCKET=<운영 버킷>`, `TRUPASS_AUDIT_S3_REGION=<리전>`을 넣는다. 버킷이 비어 있으면 core가 뜨지 않는다.
2. 지금 떠 있는 core와 **같은 이미지 태그**로 core만 다시 만든다. 태그를 주지 않으면 Compose가 `latest`를 써서, 그사이 main에 올라간 다른 이미지가 뜰 수 있다.

   ```bash
   cd /opt/trupass && TAG=$(docker inspect -f '{{.Config.Image}}' "$(docker compose -f docker-compose.prod.yml ps -q core)" | sed 's/.*://') && echo "IMAGE_TAG=$TAG"
   ```

   `IMAGE_TAG=sha-…`가 나오면 이어서 실행한다(`latest`나 빈 값이면 멈추고 마지막 배포 job 로그의 `IMAGE_TAG`를 쓴다).

   ```bash
   IMAGE_TAG=$TAG docker compose -f docker-compose.prod.yml up -d --force-recreate --wait core
   ```
3. 결제 권한을 하나 등록해 보고, DB `mandates.audit_location`이 `s3://`로 시작하는지, 버킷에 객체가 생겼는지 본다. `MANDATE500_1`이면 core 로그의 `감사 기록을 S3에 올리지 못했다`를 본다(자격 증명 오류면 6 · 7단계와 8단계 `core-ok`, AccessDenied면 4단계 정책).

- 이미 `audit-data` 볼륨에 쌓인 기록은 옮기지 않는다. 그 행의 `audit_location`은 볼륨의 파일을 가리키므로 볼륨을 지우지 않는다.
- S3 구현 이전 이미지로 되돌릴 때는 먼저 `TRUPASS_CLIENTS_AUDIT=localfile`로 바꾼다. 이전 이미지의 `s3`는 모든 기록을 거절해 결제 권한을 등록할 수 없다.

### AI 자동 결제를 끌 때

`/opt/trupass/.env`에 `TRUPASS_AUTO_PAYMENT_ENABLED=false`를 넣고, 위 "감사 보관소를 S3로 바꿀 때" 2번처럼 **같은 이미지 태그**로 core만 다시 만든다(`up -d --force-recreate --wait core`). `docker compose restart`로는 바뀐 `.env`가 반영되지 않아 계속 켜져 있다. 끄면 새로 켤 수 없고, 기다리던 자동 결제는 결제하지 않고 끝낸다. 이미 시작한 결제는 끝까지 간다.

### 패스키를 모두 잃은 사용자의 초기화

사용자가 화면에서 직접 한다(`/passkeys/reset`). 요청하면 메일과 알림으로 알리고 72시간을 기다린 뒤 초기화한다. 카드와 결제 권한도 함께 없앤다. 자세한 내용은 [architecture.md의 "패스키 초기화"](architecture.md#패스키-초기화-passkeysreset).

- **메일이 실제로 나가는 서버(`TRUPASS_CLIENTS_MAIL=ses`)에서만 열린다.** `mock`이면 주인이 요청을 알 길이 없어 `PASSKEY503_3`으로 닫혀 있고, 화면에도 버튼이 나오지 않는다.
- 처리 기록은 `passkey_resets`에 남는다. 누가 언제 요청했고 왜 닫혔는지 볼 수 있다.
- 메일을 켜기 전이라 손으로 해야 하면, 가입한 Google 계정 메일로 온 요청인지 확인하고 며칠 기다린 뒤 한다. 카드와 결제 권한은 새 패스키를 등록할 때 서버가 없애지만, 한도 안 자동 결제 권한은 그 전까지 패스키 없이 쓸 수 있다. 결제 권한을 먼저 폐기하고 카드를 지운 다음 `DELETE FROM passkey_credentials WHERE user_id = <사용자 ID>;`를 실행한다.

### 수동 배포와 롤백

EC2에서 실행한다. 태그는 `sha-<커밋 전체 해시>`다.

```bash
cd /opt/trupass && IMAGE_TAG=sha-<커밋 전체 해시> docker compose -f docker-compose.prod.yml up -d --wait
```

**Flyway는 DB를 되돌리지 않는다.** 아래에 적은 버전보다 이전 이미지로 되돌리면 그 항목도 함께 한다. 되돌리기 전에 할 것과 다시 올린 뒤에 할 것이 있으니 제목을 본다.

#### 좌표가 빈 추천(V11) 이전 이미지로 되돌릴 때

V11(`place_recommendations.latitude/longitude` nullable) 이전 이미지로 되돌리지 않는다. 그 이미지는 좌표가 `null`인 추천 행을 읽다가 실패한다. 꼭 되돌려야 하면 `/opt/trupass`에서 core를 먼저 멈추고(`docker compose -f docker-compose.prod.yml stop core`), `DELETE FROM place_recommendations WHERE latitude IS NULL OR longitude IS NULL;`로 그 행을 지운 뒤(하위 행도 함께 지워진다) 위 수동 배포 명령으로 이전 이미지를 띄운다(`IMAGE_TAG=sha-<이전 커밋 전체 해시> docker compose -f docker-compose.prod.yml up -d --wait`). 새 이미지가 떠 있는 동안 지우면 그사이 null 행이 다시 생길 수 있다. Google 좌표 캐시를 넣기 전 이미지는 `google_places` 행을 저장도 정리도 하지 않아 30일이 지나도 남으므로, 그런 이미지로 되돌릴 때는 core를 멈춘 같은 때에 `DELETE FROM search_provider_responses WHERE provider='google_places';`도 실행한다.

#### 패스키(#56) 이전 이미지로 되돌렸다가 다시 올릴 때

이전 이미지는 탈퇴한 사용자의 패스키를 지우지 않는다. 그사이 탈퇴한 사용자의 행이 남으므로, 다시 올린 뒤 `DELETE FROM passkey_credentials WHERE user_id IN (SELECT id FROM users WHERE withdrawn_at IS NOT NULL);`을 한 번 실행한다.

#### 여행자 정보(V19) 이전 이미지로 되돌렸다가 다시 올릴 때

이전 이미지는 `travelers`를 모르므로 탈퇴한 사용자의 여행자(이름 · 생년월일 · 여권)를 지우지 않는다. 다시 올려도 이미 끝난 탈퇴는 다시 처리되지 않으므로, 다시 올린 뒤 `DELETE FROM travelers WHERE user_id IN (SELECT id FROM users WHERE withdrawn_at IS NOT NULL);`을 한 번 실행한다. 되돌려 둔 동안에는 새 여행자가 생기지 않는다(API가 없다).

#### 탈퇴한 회원의 카드 지우기(V31) 이전 이미지로 되돌렸다가 다시 올릴 때

이전 이미지는 탈퇴를 `payment_customers`에 적지 않는다. 다시 올린 뒤 `UPDATE payment_customers c SET withdrawn_at = u.withdrawn_at FROM users u WHERE u.id = c.user_id AND u.withdrawn_at IS NOT NULL AND c.withdrawn_at IS NULL;`을 한 번 실행한다. 그러면 1분마다 도는 작업의 대상에 들어가 한 번에 20장씩 지운다(주문이 쓰는 카드는 주문이 끝난 뒤에, 결제사가 실패한 카드는 나중에 다시). 이전 이미지는 V31이 비운 카드 행을 읽어도 문제가 없다(삭제한 카드라 쓰지 않는다).

#### 자동 결제 서명(V51) 이전 이미지로 되돌릴 때

이전 이미지는 새 까닭 `OVER_MAX_AMOUNT`를 몰라 그 자동 결제의 상태를 읽다가 실패한다. 서명과 대조하지도 않는다. V48보다 이전으로 되돌리면 아래를 먼저 한 뒤 다음 항목도 한다.

1. `/opt/trupass/.env`에서 `TRUPASS_AUTO_PAYMENT_ENABLED=false`로 바꿔 core를 다시 만든다(위 "AI 자동 결제를 끌 때"). 기다리던 것은 결제하지 않고 끝나고, 이미 승인한 결제는 끝까지 간다.
2. core를 멈추고(`docker compose -f docker-compose.prod.yml stop core`) `UPDATE auto_payments SET reason = 'OVER_BUDGET' WHERE reason = 'OVER_MAX_AMOUNT';`를 실행한 다음 이전 이미지를 띄운다.

V51을 올려도 기다리던 자동 결제가 바로 끝나지는 않는다.

- 검색하면서 켠 것: 조합 안내 메일을 보내고 예정 시각까지 기다릴 수 있다. 결제 직전에 서명한 기록이 없는 것을 확인하고 `TERMS_NOT_SIGNED`로 끝낸다. 돈은 움직이지 않고, 회원은 직접 결제할 수 있다.
- 조건부 자동 결제가 넘긴 것: 서명한 기록이 `price_watches`에 따로 있어 영향이 없다. 조건이 맞으면 그대로 결제한다.

#### 조건부 자동 결제(V48) 이전 이미지로 되돌릴 때

이전 이미지는 `price_watches`와 새 값(`PRICE_WATCH_ENDED`, `OVER_TARGET`, `NIGHT_NOT_AGREED`, `TERMS_NOT_SIGNED`)을 모른다. 그대로 되돌리면 예약이 끝나지 않고, 탈퇴한 회원의 여행자 번호가 남고, 알림과 자동 결제 상태를 읽다가 실패한다. 아래 순서대로 한다.

1. **새 결제를 막는다.** `/opt/trupass/.env`에서 `TRUPASS_AUTO_PAYMENT_ENABLED=false`로 바꿔 core를 다시 만든다(위 "AI 자동 결제를 끌 때"). 이미 승인한 결제는 끝까지 간다.
2. `SELECT count(*) FROM auto_payments WHERE status = 'PAYING' AND price_watch_id IS NOT NULL;`이 0이 될 때까지 기다린다.
3. core를 멈추고(`docker compose -f docker-compose.prod.yml stop core`) 2번을 다시 확인한다. **0이 아니면 아래를 실행하지 않는다.** 지금 이미지를 다시 띄워 결제가 끝나기를 기다린 뒤 2번부터 다시 한다.
4. 아래를 실행한 다음 이전 이미지를 띄운다.

```sql
BEGIN;
UPDATE auto_payments SET status = 'SKIPPED', reason = 'FEATURE_OFF', updated_at = now(), finished_at = now()
WHERE status IN ('PREPARING', 'SCHEDULED') AND price_watch_id IS NOT NULL;
UPDATE price_watches SET status = 'FAILED', reason = 'FEATURE_OFF', next_check_at = NULL, updated_at = now(), finished_at = now()
WHERE status IN ('WATCHING', 'SEARCHING', 'BUYING');
UPDATE price_watches SET traveler_ids = '{}';
UPDATE auto_payments SET reason = 'OVER_BUDGET' WHERE reason = 'OVER_TARGET';
UPDATE auto_payments SET reason = 'PAYMENT_FAILED' WHERE reason IN ('NIGHT_NOT_AGREED', 'TERMS_NOT_SIGNED');
DELETE FROM notifications WHERE notification_type = 'PRICE_WATCH_ENDED';
COMMIT;
```

#### 출발 전 안내(V34) 이전 이미지로 되돌릴 때

이전 이미지는 새 알림 · 메일 종류를 읽지 못한다. 그대로 두면 안내를 받은 회원의 알림 목록이 500이 되고, 보내지 못한 안내 메일이 하나라도 있으면 예약 확정 메일까지 모두 멈춘다. `/opt/trupass`에서 core를 먼저 멈추고(`docker compose -f docker-compose.prod.yml stop core`) 아래를 실행한 뒤 이전 이미지를 띄운다. 이미 보낸 안내는 `trip_reminders`에 남아 있어, 다시 올려도 두 번 가지 않는다.

```bash
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' <<'SQL'
DELETE FROM notifications WHERE notification_type IN ('DEPARTURE_SOON', 'DEPARTURE_TOMORROW');
DELETE FROM document_mails WHERE reason IN ('REMIND_WEEK', 'REMIND_DAY');
SQL
```

#### 일정 공유 링크(V37) 이전 이미지로 되돌렸다가 다시 올릴 때

이전 이미지는 탈퇴한 회원의 공유 링크를 지우지 않는다. 다시 올린 뒤 `DELETE FROM trip_shares WHERE user_id IN (SELECT id FROM users WHERE withdrawn_at IS NOT NULL);`을 한 번 실행한다. 되돌려 둔 동안에는 공유 링크가 열리지 않는다(API가 없다).

#### AI 자동 결제(V39~V41) 이전 이미지로 되돌릴 때

세 버전은 함께 배포하므로 그 사이의 이미지로는 되돌리지 않는다. **먼저 지금 이미지에서 진행 중인 결제를 끝낸다.** `/opt/trupass/.env`에서 `TRUPASS_AUTO_PAYMENT_ENABLED=false`로 바꿔 core를 다시 만들고(위 "AI 자동 결제를 끌 때"), 아래 두 수가 모두 0이 될 때까지 기다린다. `paying`은 이미 승인한 결제라 손으로 `SKIPPED`로 바꾸지 않는다. `mails`는 결제하지 못했다고 알리는 메일로, 이전 이미지는 보내지 못한다(다시 올리면 나가므로, 급하면 `paying`만 기다린다).

```bash
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' <<'SQL'
SELECT count(*) FILTER (WHERE status = 'PAYING') AS paying, count(*) FILTER (WHERE result_mail_status = 'PENDING') AS mails FROM auto_payments;
SQL
```

그다음 데이터를 정리한다. 이전 이미지는 새 승인 방식 `AUTO_AFTER_NOTICE`를 읽지 못해, 그 방식으로 등록한 회원의 결제 권한 화면과 결제가 500이 된다. 자동 결제 알림도 읽지 못해, 그 알림을 받은 회원의 알림 목록도 500이 된다. `/opt/trupass`에서 core를 먼저 멈추고(`docker compose -f docker-compose.prod.yml stop core`. 떠 있으면 그사이 다시 등록될 수 있다) 아래를 실행한 뒤 이전 이미지를 띄운다. 권한은 결제마다 패스키를 받는 더 엄격한 방식으로 바뀌고(서명한 원본은 `signed_payload`에 그대로 있다), 기다리던 자동 결제는 결제하지 않고 끝난다(이전 이미지는 끝내지 못해, 남겨 두면 다시 올린 뒤 그 회원이 새로 켤 수 없다). 다시 올린 뒤 자동 결제를 켜려면 그 회원이 결제 권한을 폐기하고 새로 등록해야 한다.

```bash
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' <<'SQL'
UPDATE mandates SET approval_mode = 'PASSKEY_EVERY_PAYMENT' WHERE approval_mode = 'AUTO_AFTER_NOTICE';
UPDATE auto_payments SET status = 'SKIPPED', reason = 'FEATURE_OFF', updated_at = now(), finished_at = now() WHERE status IN ('PREPARING', 'SCHEDULED');
DELETE FROM notifications WHERE notification_type = 'AUTO_PAYMENT_NOT_PAID';
SQL
```

지금 이미지가 뜨지 않아 기다릴 수 없으면 `paying`이 남은 채로 정리하고 되돌린다. 주문은 이전 이미지가 이어서 끝내지만 자동 결제에는 결과가 남지 않아, 다시 올린 뒤 아래를 한 번 실행한다. 실행하지 않으면 그 회원은 자동 결제를 새로 켤 수 없다.

```bash
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' <<'SQL'
UPDATE auto_payments a
SET status = CASE WHEN c.status IN ('COMPLETED', 'CANCELLING', 'CANCELLED') THEN 'COMPLETED' ELSE 'FAILED' END,
    reason = CASE c.status WHEN 'COMPENSATED' THEN 'PAYMENT_FAILED' WHEN 'NEEDS_MANUAL_REVIEW' THEN 'UNDER_REVIEW' END,
    charge = CASE WHEN c.status IN ('COMPLETED', 'CANCELLING', 'CANCELLED') THEN 'PAID'
                  WHEN c.status = 'NEEDS_MANUAL_REVIEW' THEN 'UNDER_REVIEW'
                  WHEN EXISTS (SELECT 1 FROM ledger_entries l WHERE l.checkout_id = c.id AND l.entry_type = 'CUSTOMER_REFUND') THEN 'REFUNDED'
                  ELSE 'NONE' END,
    updated_at = now(), finished_at = now()
FROM checkouts c
WHERE c.id = a.checkout_id AND a.status = 'PAYING' AND c.status NOT IN ('IN_PROGRESS', 'COMPENSATING');
SQL
```

#### 되묻기(V44) 이전 이미지로 되돌릴 때

이전 이미지는 답을 기다리는 검색의 상태 `NEEDS_INPUT`을 읽지 못한다. 그대로 두면 그 검색의 기록 · 진행 상태 · 수정 요청이 500이 된다(최근 검색 목록과 이미 나온 결과는 열린다). `/opt/trupass`에서 core를 먼저 멈추고(`docker compose -f docker-compose.prod.yml stop core`. 떠 있으면 그사이 새로 생길 수 있다) 아래를 실행한 뒤 이전 이미지를 띄운다. 30분 동안 답이 없을 때 서버가 하는 것과 똑같이 실패로 끝낸다. 다시 올린 뒤에 할 것은 없다.

```bash
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' <<'SQL'
UPDATE search_versions
SET status = 'FAILED', failure_code = 'SEARCH410_1',
    failure_reason = '답변을 기다리는 시간이 지났습니다. 다시 검색해 주세요.', completed_at = now()
WHERE status = 'NEEDS_INPUT';
SQL
```

이미 답해서 끝난 검색은 이전 이미지에서도 결과를 볼 수 있다. 다만 이전 이미지는 답(`answer_text`)을 모르므로, 그 검색에 수정 요청을 보내면 목적지나 날짜를 알 수 없다며 실패로 끝난다. 새로 검색하면 된다. 예산 대안(V46)을 고른 조합은 이전 이미지도 그대로 읽는다.

## 감사 보관소 S3 (운영)

결제 권한 서명 원본(감사 기록)은 로컬 개발에서는 `./data/audit/*.jsonl`(`localfile`), 운영에서는 S3 Object Lock 버킷(`s3`)에 둔다.
기록 한 건이 객체 하나다(`mandates/{서명한 한국 날짜 yyyy/MM/dd}/{서명 요청 ID}.json`). 같은 키가 있으면 올리지 않고(`If-None-Match`), 버킷 기본 보존으로 보존 기간 동안 지우거나 바꿀 수 없다.
DB `mandates.audit_location`에는 `s3://버킷/키?versionId=…`가, `audit_sha256`에는 원문의 SHA-256(hex)이 남는다. 앱은 액세스 키 없이 EC2 IAM 역할로 인증하고 `s3:PutObject` 권한만 가진다.

**AWS 콘솔에서 한 번 해 둘 것** (EC2와 같은 리전, 예: 서울 `ap-northeast-2`)

1. 운영 버킷: S3 → 버킷 만들기
   - 범용, 이름은 전 세계에서 유일하게(예: `trupass-audit-prod-<계정 ID 끝 4자리>`)
   - 객체 소유권 ACL 비활성화, 모든 퍼블릭 액세스 차단, 기본 암호화 SSE-S3
   - 고급 설정 → 객체 잠금 활성화(버킷을 만들 때만 켤 수 있다. 버전 관리도 함께 켜진다)
2. 기본 보존: 버킷 → 속성 → 객체 잠금 → 편집 → 기본 보존 활성화, 모드 **거버넌스**, **5년**
   - 거버넌스는 `s3:BypassGovernanceRetention` 권한이 있는 관리자만 풀 수 있다. 앱 역할에는 이 권한이 없다.
3. 개발 · 실연동 테스트 버킷: 1번과 같이 만들고 기본 보존은 거버넌스 **1일**(예: `trupass-audit-dev-<계정 ID 끝 4자리>`). 운영 버킷에는 테스트하지 않는다.
4. IAM 역할: IAM → 역할 → 역할 생성 → AWS 서비스 · EC2 → 관리형 정책 없이 만든다(예: `trupass-core-ec2`). 만든 역할 → 권한 추가 → 인라인 정책 생성 → JSON.
   - EC2에 역할이 없으면 이렇게 새 역할을 만든다. 새 역할에는 이전에 발급된 자격 증명이 없어서, 5번 방화벽을 설치한 뒤 6번에서 연결하면 다른 컨테이너가 이 권한을 미리 받아 둘 틈이 없다.
   - EC2에 **이미 역할이 있으면** 먼저 그 역할을 이 EC2만 쓰는지 확인한다. IAM 정책은 그 역할을 맡는 모든 주체에 적용되고, 5번 방화벽은 이 호스트만 막는다.
     - 확인: EC2 → 인스턴스 목록에서 IAM 역할 열로 같은 역할을 쓰는 다른 인스턴스가 없는지 보고, IAM → 역할 → 그 역할 → 신뢰 관계에 `ec2.amazonaws.com` 말고 다른 주체(Lambda, 다른 계정, 사용자 등)가 없는지 본다.
     - **다른 인스턴스나 주체와 공유하는 역할이면** 거기에 이 정책을 붙이지 않는다. 위처럼 감사 쓰기 전용 새 역할을 만들어 6번에서 이 EC2에만 연결한다. EC2에는 역할을 하나만 붙일 수 있으므로, 이 EC2가 기존 역할로 쓰던 다른 권한이 있으면 그 권한도 새 역할에 옮긴다.
   - 이 EC2만 쓰는 기존 역할이면 이 인라인 정책을 지금 더하지 않는다. 그 역할의 자격 증명은 이미 발급되어 있을 수 있고(홉 제한이 2였다면 다른 컨테이너도 받았을 수 있다), 정책은 이미 발급된 자격 증명에도 바로 적용되며, 5번 방화벽은 그것을 무르지 못한다. 대신 5번 방화벽을 설치한 **뒤에** 다음 순서로 한다.
     1. IAM → 역할 → 그 역할 → **세션 취소**(Revoke active sessions). 지금 시각 이전에 발급된 이 역할의 자격 증명을 모두 거절하는 정책(`AWSRevokeOlderSessions`)이 붙는다.
     2. 그다음에 이 인라인 정책을 더한다.
     - 세션을 취소하면 이 역할을 쓰던 호스트 프로세스 · 컨테이너도 EC2가 새 자격 증명을 내줄 때까지 잠시 AccessDenied를 받을 수 있다. 감사 보관소는 아직 `localfile`이므로 결제 권한 등록에는 영향이 없다.

   ```json
   {
     "Version": "2012-10-17",
     "Statement": [
       {
         "Sid": "AppendAuditRecords",
         "Effect": "Allow",
         "Action": "s3:PutObject",
         "Resource": "arn:aws:s3:::trupass-audit-prod-XXXX/*"
       }
     ]
   }
   ```

5. IMDS를 core에만 여는 방화벽을 **먼저** 설치한다(EC2에서 한 번). 6 · 7번으로 자격 증명이 열리기 전에 막아 두어야, 그 사이에 다른 컨테이너가 자격 증명을 받는 틈이 없다. 방화벽은 이미 발급된 자격 증명을 무르지 못한다(기존 역할을 쓰면 4번의 세션 취소로 무른다). core는 고정 주소 `172.30.0.10`(`docker-compose.prod.yml`의 `networks`)이고, 호스트 방화벽이 이 주소 말고는 메타데이터 주소(`169.254.169.254`)로 가는 컨테이너 트래픽을 버린다. 스크립트는 배포 때 `/opt/trupass/imds-guard/`로 복사된다. Amazon Linux 2023이면 먼저 `sudo dnf install -y iptables-nft`. 설치는 홉 제한 값과 상관없다.

   ```bash
   sudo install -m 644 /opt/trupass/imds-guard/trupass-imds-guard.service /etc/systemd/system/
   sudo systemctl daemon-reload && sudo systemctl enable --now trupass-imds-guard
   ```

   - 이 유닛은 부팅할 때 Docker보다 **먼저** 돈다. Docker는 시작하면서 컨테이너를 바로 되살리므로, 그 전에 규칙이 있어야 처음부터 막힌다. 유닛이 실패하면 Docker도 뜨지 않으니 `systemctl status trupass-imds-guard`로 원인을 본다.
   - 설치를 마치면 규칙을 본다. `iptables -S`의 첫 줄은 체인 선언(`-N DOCKER-USER`)이라 건너뛰고, 그다음 두 줄(첫 두 규칙)이 아래와 같으면 된다.

     ```bash
     sudo iptables -S DOCKER-USER | sed -n '2,3p'
     ```

     ```text
     -A DOCKER-USER -s 172.30.0.10/32 -d 169.254.169.254/32 -j ACCEPT
     -A DOCKER-USER -d 169.254.169.254/32 -j DROP
     ```
6. EC2 → 인스턴스 → 작업 → 보안 → IAM 역할 수정 → 4번 역할
7. EC2 → 인스턴스 → 작업 → 인스턴스 설정 → 인스턴스 메타데이터 옵션 수정 → IMDSv2 **필수**, 메타데이터 응답 홉 제한 **2**
   - core는 Docker 컨테이너 안에서 돈다. 홉 제한이 1이면 컨테이너가 IAM 역할 자격 증명을 받지 못해 모든 결제 권한 등록이 `MANDATE500_1`로 실패한다.
   - 홉 제한 2는 core만이 아니라 이 호스트의 **모든 컨테이너**(agent, mock-merchant, caddy …)에 자격 증명을 연다. 5번 방화벽이 core만 남긴다. AMI에 따라 홉 제한이 처음부터 2일 수 있어서(Amazon Linux 2023 기본값), 5번은 6번(역할 연결)보다도 앞에 둔다.
8. 확인(7번 뒤에): core는 토큰을 받고(`core-ok`), 다른 컨테이너는 막힌다(`blocked`). 홉 제한이 1이면 core도 토큰을 받지 못해 `core-ok`가 나오지 않는다.

   ```bash
   cd /opt/trupass && docker compose -f docker-compose.prod.yml exec -T core curl -fsS -m 3 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60' >/dev/null && echo core-ok
   ```

   ```bash
   cd /opt/trupass && docker compose -f docker-compose.prod.yml exec -T mock-merchant curl -sS -o /dev/null -m 3 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60'; rc=$?; case $rc in 28) echo blocked ;; 0) echo "NOT blocked: IMDS가 응답했다" ;; *) echo "확인 실패(rc=$rc): mock-merchant가 떠 있는지 본다" ;; esac
   ```

   - `blocked`는 방화벽이 패킷을 버려 curl이 시간 초과(종료 코드 28)로 끝난 경우에만 나온다. 컨테이너가 멈춰 있어 `exec`가 실패하는 등 다른 오류는 `확인 실패`로 따로 나오므로 차단으로 착각하지 않는다. 응답이 오면(HTTP 상태와 상관없이) IMDS에 닿은 것이라 `NOT blocked`다.

   - 한 번 `sudo reboot` 하고 위 두 확인을 다시 해, 재부팅 뒤에도 규칙이 남는지 본다.
   - 이 규칙은 자격 증명을 쓰는 주체를 core 컨테이너로 좁힐 뿐이다. core 안에서 코드를 실행할 수 있거나 호스트에 들어온 주체는 여전히 운영 버킷에 객체 · 버전을 더할 수 있다(보존 중인 버전을 지우거나 읽거나 DB에 결제 권한을 만들 수는 없다).
   - `localfile`로 되돌려도 IAM 권한은 남는다. 되돌릴 때는 4번 인라인 정책을 지우거나 6번 역할을 EC2에서 뗀다.

**실연동 테스트** (개발 버킷, 로컬에서). 자격 증명에 개발 버킷의 `s3:PutObject` · `s3:GetObject` · `s3:GetObjectVersion` · `s3:GetObjectRetention` 권한이 있어야 한다.

```bash
(set -o pipefail; AWS_PROFILE=<프로필> TRUPASS_AUDIT_S3_LIVE_BUCKET=trupass-audit-dev-XXXX ./gradlew :core:test --tests '*S3AuditClientLiveTest*' -i | grep -E '\[s3-live\]|FAILED'); rc=$?; echo "exit=$rc"; (exit "$rc")
```

올린 바이트 · SHA-256 체크섬, 보존 모드(GOVERNANCE)와 기한, 같은 키 다시 올리기 거절을 확인한다. 리전이 서울이 아니면 `TRUPASS_AUDIT_S3_LIVE_REGION`도 넣는다.

- 성공은 `exit=0`이고 `[s3-live]` 줄 세 개(`stored` → `retention` → `overwrite rejected OK`)가 모두 찍힌 경우뿐이다. `pipefail`이 없으면 `grep`이 앞 줄을 찾는 순간 0으로 끝나서, 뒤의 확인이 실패해도 성공처럼 보인다. 명령 전체도 같은 종료 코드로 끝난다(`echo`는 출력만 하고, 마지막 `(exit "$rc")`가 그 코드를 돌려준다).
- 어느 확인에서 멈췄는지는 마지막으로 찍힌 `[s3-live]` 줄과 `FAILED` 줄로 본다. 실패 원인은 `core/build/reports/tests/test/index.html`에 있다.
- 버킷 환경 변수를 빼면 테스트는 건너뛰고 `[s3-live]` 줄이 없어 `exit=1`이다.

## 예약 확정 메일 SES (운영)

기본은 `mock`이라 메일을 보내지 않는다(문서함의 메일 상태가 `SIMULATED`). 실제로 보내려면 Amazon SES를 먼저 준비한다.

1. SES 콘솔(EC2와 같은 리전, 예: 서울 `ap-northeast-2`) → 자격 증명 → 도메인(예: `trupass.online`)을 만들고, 안내하는 DKIM 레코드를 도메인 DNS에 넣어 "확인됨"이 될 때까지 기다린다.
2. 새 계정은 샌드박스다. 확인한 주소로만, 24시간에 200통 · 초당 1통까지 보낼 수 있다. 회원에게 보내려면 SES 콘솔에서 프로덕션 액세스를 요청한다. 그 전에는 받을 주소를 자격 증명에 추가해 시험한다.
3. "감사 보관소 S3"의 4~8번(역할 · 방화벽 · 연결 · 홉 제한 · 확인)을 먼저 끝낸다. 방화벽 없이 권한부터 더하면 같은 호스트의 다른 컨테이너도 메일을 보낼 수 있다. 그다음 그 역할에 인라인 정책을 더한다. 보내는 주소를 하나로 제한한다.

   ```json
   {
     "Version": "2012-10-17",
     "Statement": [
       {
         "Effect": "Allow",
         "Action": ["ses:SendEmail", "ses:SendRawEmail"],
         "Resource": "*",
         "Condition": { "StringEquals": { "ses:FromAddress": "no-reply@trupass.online" } }
       }
     ]
   }
   ```

   서버에 켜기 전에 도메인과 권한이 맞는지 내 컴퓨터에서 한 통을 보내 본다. 프로필 · 보내는 주소 · 받을 주소를 바꿔 넣는다.

   ```bash
   (set -o pipefail; AWS_PROFILE=<프로필> TRUPASS_SES_LIVE_FROM='Trupass <no-reply@trupass.online>' TRUPASS_SES_LIVE_TO=<받을 주소> ./gradlew :core:test --tests '*SesMailClientLiveTest*' -i | grep -E '\[ses-live\]|FAILED'); rc=$?; echo "exit=$rc"; (exit "$rc")
   ```

4. `/opt/trupass/.env`에 `TRUPASS_CLIENTS_MAIL=ses`, `TRUPASS_DOCUMENTS_MAIL_FROM="Trupass <no-reply@trupass.online>"`, `TRUPASS_DOCUMENTS_APP_URL=https://www.trupass.online`을 넣고 core를 다시 만든다. 보내는 주소가 비어 있으면 core가 뜨지 않는다.
5. 내 여행에서 메일을 다시 보내고 문서함의 메일 상태가 `SENT`가 되는지, 메일이 오는지 본다. `PENDING`이 이어지면 core 로그의 `SES is not available`을 본다(권한 · 도메인 확인 · 한도 문제).
6. (선택) 받은편지함에서 보내는 사람 그림을 로고로 바꾼다. 그림은 메일 앱이 정하므로 코드로 넣을 수 없다. Gmail은 보내는 주소와 같은 Google 계정의 프로필 사진을 보여 준다. Google 계정을 만들 때 "기존 이메일 사용"으로 보내는 주소를 넣고 로고를 프로필 사진으로 올린다. 확인 코드를 받아야 하므로 그 주소로 메일을 받을 수 있어야 한다.

메일 모양을 고쳤으면 아래를 돌린 뒤 `core/build/mail-preview`의 HTML을 브라우저로 열어 본다. 메일 종류마다 하나씩 만든다.

```bash
./gradlew :core:test --tests '*MailSheetTest'
```

SES에 문제가 생겨도 `mock`으로 되돌리지 않는다. 보내려고 기다리던 메일이 실제로 나가지 않은 채 `SIMULATED`로 끝나고 저절로 다시 보내지 않는다. 그대로 두면 정한 간격으로 다시 보낸다.

## 유료 검색 공급사 · 환율 · 여행 정보 (운영)

**키와 플래그**

- 키 `IGNAV_API_KEY`, `SERPAPI_API_KEY`, `DATA_GO_KR_SERVICE_KEY`, 플래그 `TRUPASS_SEARCH_IGNAV_ENABLED`, `TRUPASS_SEARCH_SERPAPI_ENABLED`(기본 false)는 운영 `/opt/trupass/.env`에만 둔다.
- 숙소 좌표 찾기 키 `GOOGLE_PLACES_API_KEY`도 같다. 이것은 플래그 없이 키만 있으면 켜지고, 숙소에 좌표가 없을 때만 부른다(월 한도 `TRUPASS_SEARCH_GOOGLE_PLACES_MONTHLY_LIMIT`, 기본 1000).
- Google 약관에 맞춰 좌표만 `search_provider_responses`에 30일 캐시하고, 숙소 행(`search_stay_offers`)에는 적지 않는다. 이름·주소는 받지 않는다.
- 못 찾은 결과(빈 목록)와 도심 60km 밖이라 버린 좌표도 같은 캐시에 30일 남아, 그동안 같은 검색어는 Google을 다시 부르지 않는다(월 한도를 지키려는 것). 서버 메모리의 못 찾음 기억(1시간)은 캐시 조회까지 건너뛰는 것일 뿐이다. 다시 찾게 하려면 아래 캐시 비우기로 `google_places` 행을 지운다(맞게 찾은 좌표까지 모두 지워져 다시 부를 때 월 한도를 쓴다. 이미 못 찾음으로 기억한 숙소 행은 최대 1시간 뒤나 서버를 다시 띄운 뒤에 다시 찾는다).
- 지난 행은 저장할 때 같은 공급사 것을 지우고, 새 호출이 없어도 주기 작업(`SearchProviderResponseCleaner`)이 서버가 뜬 뒤 1분에 처음, 그 뒤 `trupass.search.provider-cache-purge-interval`(기본 1시간, `TRUPASS_SEARCH_PROVIDER_CACHE_PURGE_INTERVAL`)마다 모든 유료 공급사의 지난 행을 지운다.
- Google 좌표(`google_places`)만 다음 실행 전에 유효기간이 끝날 행까지 미리 지운다(`지금 - (cache-ttl - 주기)`, 주기가 cache-ttl과 같으면 전부). 서버가 떠 있고 제때 돌면 좌표가 30일을 넘겨 남지 않고, 아직 유효한 좌표가 최대 한 주기 일찍 사라진다.
- Ignav·SerpApi는 이미 만료된 행만 지운다(`지금 - cache-ttl`). 유효한 행은 일찍 지우지 않고, 지난 행이 최대 한 주기 더 남을 수 있다(조회는 지난 행을 쓰지 않는다).
- 주기는 Google cache-ttl(기본 30일) 이하여야 하고, 더 길면 서버가 뜨지 않는다(한 번 돈 직후 저장한 좌표가 다음 실행까지 30일을 넘겨 남기 때문이다).
- 서버가 꺼져 있거나 1분을 못 버티고 다시 뜨기를 되풀이하면 저장할 때의 정리(새로 저장하는 공급사의 이미 지난 행)만 남아 지난 행이 남을 수 있다. 삭제가 실패해도 로그만 남기고 요청에는 영향이 없다(그 행은 다음 실행까지 남는다).
- 장소 추천 스냅샷(`place_recommendations.latitude/longitude`, nullable)에도 공급사가 준 좌표만 적고 Google이 찾은 좌표는 적지 않는다. 그 추천을 응답할 때 같은 캐시에서 좌표를 채우고, 그래도 없으면 `null`로 준다.
- 같은 키로 추천 장소의 Google Maps 평점(Place Details)과 실제 도보 시간(Routes API)도 받는다(`GET /searches/{searchId}/versions/{versionNo}/places/map-info`). 약관상 저장할 수 없어 화면이 부를 때마다 Google을 부르고, 월 한도(평점 900곳, 도보 450번)는 무료 제공량 안쪽이다. 도보 시간을 쓰려면 Google Cloud 콘솔에서 Routes API를 켜고 키의 API 제한에도 넣는다. 켜지 않으면 "도보 약 N분" 어림값만 보인다. 끄려면 `TRUPASS_PLACES_GOOGLE_RATING_ENABLED=false`, `TRUPASS_PLACES_GOOGLE_WALK_ENABLED=false`.
- 키가 비어 있으면 그 공급사나 목적지 배지가 빠질 뿐 실패하지 않는다. 호출 한도는 환경 변수가 아니라 `application.yml`의 `trupass.search.ignav` · `trupass.search.serpapi` · `trupass.search.google-places` 주석에 있다. 실시간 환율은 `prod` 프로필에서만 켜진다(키 없음).

**사용량**

```sql
select provider,total_used,month_key,month_used,day_key,day_used,hour_key,hour_used from search_provider_budgets;
```

**캐시 비우기** (예: 응답 매핑을 고친 뒤)

```sql
DELETE FROM search_provider_responses WHERE provider='serpapi';  -- 또는 'ignav', 'google_places'
```

**플래그를 켜기 전에**

1. 로그에서 `api_key`, `serviceKey`를 `grep`해 아무것도 나오지 않는지 본다(요청 로그는 쿼리 문자열을 지운다).
2. Ignav는 성인 1명과 2명으로 한 번씩, SerpApi는 검색 한 번을 손으로 불러 본다.
3. 키만 먼저 `/opt/trupass/.env`에 넣고 재배포해 달라진 게 없는지 본 뒤, 플래그를 켜고 다시 재배포한다.
4. 하루 동안 로그(`paid call made`, `paid call skipped: limit reached`)와 위 사용량 표를 본다.

**데모 전 미리 데우기**

1. 데모 1~2시간 전에 운영에서 데모 문장을 하나씩 한 번 검색하고, 로그에 `paid call made`가 찍히는지 본다.
2. 한 문장을 다시 검색해 `cache hit`이 찍히는지 본다.
3. 캐시는 Ignav 6시간 · SerpApi 11시간이고 정리 작업은 만료 전에 지우지 않으므로 데모 6시간 전보다 일찍 데우지 않는다. 자동으로 데우는 작업은 없다.

> 운영 키를 로컬 `.env`나 테스트 셸에 넣지 않는다. `test`는 Gradle이 키를 비워 두지만, `bootRun`은 실제로 과금되는 호출을 한다.

## DB 백업과 복구

운영 DB는 EC2 한 대의 컨테이너다. `infra/backup/pg-backup.sh`가 서버의 `/opt/trupass/backups`에 백업한다.

| 언제 | 파일 | 보관 |
| --- | --- | --- |
| 배포할 때마다, 새 이미지를 올리기 직전 | `before-deploy-<UTC 시각>_<그때 떠 있던 이미지 태그>.dump` | 최근 7개 |
| 하루에 한 번(`db-backup` 서비스) | `daily-<UTC 시각>.dump` | 최근 7개 |

- 배포 전 백업이 실패하면 배포가 멈추고, 떠 있던 서비스는 그대로다.
- 디스크 여유가 DB 크기 + 512MB보다 적으면 백업하지 않고 실패로 끝낸다(백업이 디스크를 채워 DB를 멈추지 않게). 배포도 멈추므로, 로그에 `디스크 여유`가 보이면 디스크부터 비운다.
- 파일에는 회원 · 여행자 정보가 들어 있다. root만 읽을 수 있게 만든다. 여권 · 결제 토큰은 암호문 그대로라, 복구하려면 같은 `TRUPASS_ENCRYPTION_KEY`가 있어야 한다. 키는 백업과 다른 곳에 따로 보관한다.
- **탈퇴한 회원의 정보도 백업이 지워질 때까지 남는다(하루 백업은 약 7일, 배포 전 백업은 배포 7번 동안).** 개인정보 처리방침에 이 기간을 적는다.
- **같은 디스크에 있어서 서버나 디스크를 통째로 잃으면 함께 사라진다.** AWS 콘솔에서 EC2의 EBS 볼륨에 매일 스냅샷(Data Lifecycle Manager)을 걸어 두면 막을 수 있다. 아직 하지 않았다.
- 하루 백업이 26시간 넘게 성공하지 못했거나 백업 컨테이너가 멈추면 팀 메신저로 알린다. `TRUPASS_OPS_WEBHOOK_URL`을 넣어야 켜진다. 서버가 통째로 멈추면 알리지 못한다.
- 손으로 백업(서버에서): `cd /opt/trupass && docker compose -f docker-compose.prod.yml run --rm --no-deps db-backup once manual`

**복구(서버에서).** 백업한 뒤에 생긴 가입 · 주문은 사라진다. 결제사와 판매자에는 남아 있으므로, 그 사이 끝난 주문이 있는지 먼저 확인한다. `pg-restore.sh`는 옆에 새 DB를 만들어 넣은 뒤 이름을 한 번에 바꾸므로, 중간에 실패하면 지금 DB가 그대로 남는다.

1. DB를 쓰는 서비스와 백업을 멈춘다. 배포가 돌고 있으면 끝난 뒤에 한다.

   ```bash
   cd /opt/trupass && docker compose -f docker-compose.prod.yml stop core agent db-backup
   ```
2. 복구할 파일을 고른다. 아래는 가장 최근 배포 직전 백업이다.

   ```bash
   FILE=$(sudo ls -1 backups | grep '^before-deploy-.*\.dump$' | tail -n 1) && echo "$FILE"
   ```
3. 복구한다. `복구 완료`가 나와야 한다.

   ```bash
   docker compose -f docker-compose.prod.yml run --rm --no-deps -T --entrypoint /bin/sh db-backup /backup/pg-restore.sh "$FILE"
   ```
4. 백업한 때의 이미지로 띄운다. 태그는 파일 이름의 `_` 뒤에 있다. 새 이미지를 띄우면 DB 구조가 다시 바뀐다. 하루 백업에는 태그가 없으므로, 그다음 `before-deploy` 파일의 태그를 쓴다(없으면 지금 이미지다).

   ```bash
   TAG=$(echo "$FILE" | sed 's/^[^_]*_//; s/\.dump$//') && echo "$TAG" && IMAGE_TAG=$TAG docker compose -f docker-compose.prod.yml up -d --wait
   ```
5. 서비스가 정상인 것을 확인한 뒤 `<DB 이름>_before_restore` DB를 지운다. 남아 있으면 다음 복구가 시작되지 않는다.

- 백업한 뒤에 한 탈퇴 · 결제 권한 해지 · 일정 공유 끊기는 다시 적용한다. 모든 로그인을 끊고(다시 로그인해야 한다), 열려 있던 패스키 초기화 요청도 모두 닫는다(다시 요청해야 한다). 기다리던 AI 자동 결제도 모두 닫는다. 백업한 뒤에 이미 결제했거나 멈췄을 수 있어, 되살리면 두 번 결제할 수 있다. 탈퇴하지 않은 회원이 그 사이 지운 패스키 · 여행자 · 카드는 다시 나타난다.
- 탈퇴할 때 지우는 표를 새로 만들면 `pg-restore.sh`에도 넣는다.
- 백업한 뒤에 가입한 회원의 번호는 다시 쓰지 않는다. 그 사람은 다시 로그인하면 새로 가입한다.
