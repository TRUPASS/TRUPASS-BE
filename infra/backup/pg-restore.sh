#!/bin/sh
# pg-backup.sh가 만든 백업으로 DB를 되돌린다. core · agent · db-backup을 멈춘 뒤에 돌린다(README "DB 백업과 복구").
#
#   pg-restore.sh <파일 이름>    예: pg-restore.sh before-deploy-20261223T100000Z_sha-abc.dump
#
# 옆에 새 DB를 만들어 백업을 넣고, 다 되면 지금 DB와 이름을 한 번에 바꾼다. 중간에 실패하면 지금 DB는 그대로다.
# 지금 DB는 <이름>_before_restore로 남긴다. 확인한 뒤 손으로 지운다.
# 백업 뒤에 일어난 일 가운데 되살아나면 안 되는 것은 새 DB에 다시 적용한다: 탈퇴, 결제 권한 해지, 끊은 일정 공유 링크,
# 로그아웃(모두 다시 로그인), 패스키 초기화 요청 취소(모두 다시 요청), 기다리던 자동 결제와 조건부 자동 결제(모두 닫음).
set -eu

FILE="${BACKUP_DIR:-/backups}/${1:?백업 파일 이름을 넣는다}"
DB="$PGDATABASE"
NEW="${DB}_restoring"
OLD="${DB}_before_restore"

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }
fail() { log "ERROR $*" >&2; exit 1; }
sql() { db="$1"; shift; psql -X -q -At -v ON_ERROR_STOP=1 -d "$db" "$@"; }

case "$FILE" in *.dump) ;; *) fail "끝까지 만든 백업(.dump)만 쓴다: $FILE" ;; esac
pg_restore --list "$FILE" >/dev/null || fail "백업 파일을 읽을 수 없다: $FILE"
[ -z "$(sql postgres -c "SELECT 1 FROM pg_database WHERE datname = '$OLD'")" ] \
  || fail "$OLD 가 이미 있다. 지난 복구에서 남긴 DB다. 필요 없으면 지우고 다시 한다"
[ "$(sql postgres -c "SELECT count(*) FROM pg_stat_activity WHERE datname = '$DB'")" = 0 ] \
  || fail "$DB 를 쓰고 있는 접속이 있다. core · agent · db-backup을 먼저 멈춘다"

sql postgres -c "DROP DATABASE IF EXISTS \"$NEW\"" -c "CREATE DATABASE \"$NEW\""
pg_restore --exit-on-error --single-transaction --no-password -d "$NEW" "$FILE"
log "백업을 $NEW 에 넣었다"

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
sql "$DB" -c "SELECT greatest(coalesce(max(id), 0), (SELECT last_value FROM users_id_seq)) FROM users" >"$TMP/last_user_id"
sql "$DB" -c "COPY (SELECT id, google_sub, email, withdrawn_at FROM users WHERE withdrawn_at IS NOT NULL) TO STDOUT" >"$TMP/withdrawn"
: >"$TMP/revoked"
if [ -n "$(sql "$DB" -c "SELECT to_regclass('mandates')")" ]; then
  sql "$DB" -c "COPY (SELECT id, revoked_at FROM mandates WHERE status = 'REVOKED') TO STDOUT" >"$TMP/revoked"
fi
: >"$TMP/shares"
if [ -n "$(sql "$DB" -c "SELECT to_regclass('trip_shares')")" ]; then
  sql "$DB" -c "COPY (SELECT token FROM trip_shares) TO STDOUT" >"$TMP/shares"
fi

sql "$NEW" --single-transaction <<SQL
CREATE TEMP TABLE withdrawn (id BIGINT, google_sub TEXT, email TEXT, withdrawn_at TIMESTAMPTZ);
\copy withdrawn FROM '$TMP/withdrawn'
CREATE TEMP TABLE revoked (id BIGINT, revoked_at TIMESTAMPTZ);
\copy revoked FROM '$TMP/revoked'
CREATE TEMP TABLE open_shares (token TEXT);
\copy open_shares FROM '$TMP/shares'
DELETE FROM withdrawn w WHERE NOT EXISTS (SELECT 1 FROM users u WHERE u.id = w.id AND u.withdrawn_at IS NULL);

-- 백업 뒤에 가입한 회원의 번호를 새 회원에게 다시 주지 않는다. 이전 회원의 access token이 새 회원을 가리키게 된다.
SELECT setval('users_id_seq', greatest((SELECT last_value FROM users_id_seq), $(cat "$TMP/last_user_id")));
-- 백업 뒤에 로그아웃하거나 바꾼 refresh token이 다시 살아나지 않게 모두 폐기한다.
UPDATE refresh_tokens SET revoked_at = now() WHERE revoked_at IS NULL;

-- 탈퇴를 다시 적용한다(User.withdraw와 탈퇴 이벤트를 받는 곳들). 백업 때 없던 표는 건너뛴다.
UPDATE users u
SET google_sub = w.google_sub, email = w.email, name = NULL, picture_url = NULL, nickname = NULL,
    birth_year = NULL, gender = NULL, withdrawn_at = w.withdrawn_at, updated_at = w.withdrawn_at
FROM withdrawn w WHERE u.id = w.id;
DO \$\$
DECLARE t TEXT;
BEGIN
  FOREACH t IN ARRAY ARRAY['user_interests', 'user_agreements', 'passkey_credentials', 'travelers', 'notifications', 'trip_shares'] LOOP
    IF to_regclass(t) IS NOT NULL THEN
      EXECUTE format('DELETE FROM %I WHERE user_id IN (SELECT id FROM withdrawn)', t);
    END IF;
  END LOOP;
  IF to_regclass('checkout_travelers') IS NOT NULL THEN
    UPDATE checkout_travelers
    SET passport_number = NULL, passport_expires_on = NULL, passport_issuing_country = NULL
    WHERE checkout_id IN (SELECT id FROM checkouts WHERE user_id IN (SELECT id FROM withdrawn));
  END IF;
  -- 카드는 core가 이 표시를 보고 결제사의 토큰을 폐기한 뒤 지운다. 이미 폐기한 토큰이어도 된다. 칸이 없는 백업(V31 이전)은 Flyway가 V31에서 채운다.
  IF EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_schema = current_schema() AND table_name = 'payment_customers' AND column_name = 'withdrawn_at') THEN
    UPDATE payment_customers c SET withdrawn_at = w.withdrawn_at
    FROM withdrawn w WHERE c.user_id = w.id AND c.withdrawn_at IS NULL;
  END IF;
  IF to_regclass('trip_shares') IS NOT NULL THEN
    DELETE FROM trip_shares s WHERE NOT EXISTS (SELECT 1 FROM open_shares o WHERE o.token = s.token);
  END IF;
  -- 본인이 취소한 요청이 다시 열리면, 그 요청을 한 사람이 패스키를 지울 수 있다. 백업 뒤에 무엇을 취소했는지 가리지 않고 모두 닫는다.
  IF to_regclass('passkey_resets') IS NOT NULL THEN
    UPDATE passkey_resets SET status = 'CANCELLED', closed_at = now(), close_reason = 'RESTORED'
    WHERE status = 'REQUESTED';
  END IF;
  -- 백업 뒤에 이미 결제했거나 멈춘 자동 결제가 되살아나면 다시 결제한다. 가리지 않고 기다리던 것을 모두 닫는다. 결제를 시작한 것은 주문이 같은 멱등키로 이어 간다.
  IF to_regclass('auto_payments') IS NOT NULL THEN
    UPDATE auto_payments SET status = 'SKIPPED', reason = 'FEATURE_OFF', updated_at = now(), finished_at = now()
    WHERE status IN ('PREPARING', 'SCHEDULED');
    UPDATE auto_payments SET traveler_ids = '{}' WHERE user_id IN (SELECT id FROM withdrawn);
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = current_schema() AND table_name = 'auto_payments' AND column_name = 'cancel_token_hash') THEN
      UPDATE auto_payments SET cancel_token_hash = NULL WHERE user_id IN (SELECT id FROM withdrawn);
    END IF;
  END IF;
  -- 멈춘 조건부 자동 결제가 되살아나면 다시 검색해 결제한다. 위에서 닫은 자동 결제를 기다리던 것도 끝나지 않으므로 함께 닫는다. 결제를 시작한 것만 남겨, 주문이 끝날 때 함께 끝나게 한다.
  IF to_regclass('price_watches') IS NOT NULL THEN
    UPDATE price_watches w SET status = 'FAILED', reason = 'FEATURE_OFF', next_check_at = NULL,
        updated_at = now(), finished_at = now()
    WHERE w.status IN ('WATCHING', 'SEARCHING', 'BUYING')
      AND NOT EXISTS (SELECT 1 FROM auto_payments a WHERE a.price_watch_id = w.id AND a.status = 'PAYING');
    UPDATE price_watches SET traveler_ids = '{}' WHERE user_id IN (SELECT id FROM withdrawn);
  END IF;
  IF to_regclass('mandates') IS NOT NULL THEN
    UPDATE mandates m
    SET status = 'REVOKED', updated_at = now(),
        revoked_at = coalesce((SELECT r.revoked_at FROM revoked r WHERE r.id = m.id), now())
    WHERE m.status = 'ACTIVE'
      AND (m.id IN (SELECT id FROM revoked) OR m.user_id IN (SELECT id FROM withdrawn));
    UPDATE payment_methods SET mandate_id = NULL, mandate_valid_until = NULL
    WHERE mandate_id IN (SELECT id FROM mandates WHERE status = 'REVOKED');
  END IF;
END \$\$;
SELECT '다시 적용한 탈퇴: ' || count(*) || '명' FROM withdrawn;
SQL

# 한 트랜잭션이라 둘 다 바뀌거나 둘 다 그대로다.
sql postgres --single-transaction \
  -c "ALTER DATABASE \"$DB\" RENAME TO \"$OLD\"" -c "ALTER DATABASE \"$NEW\" RENAME TO \"$DB\""
log "복구 완료: $1. 이전 DB는 $OLD 로 남겼다"
