-- 조건부 자동 결제를 걸 때 사용자가 고른 재검색 일정. 시각은 한국 시간이다.
-- interval_hours 24: 매일 check_hour시, 12: 매일 check_hour시와 check_hour + 12시(그래서 0~11).
-- check_minute은 같은 시간대에 검색이 몰리지 않게 서버가 예약마다 정한 분이다. 회차마다 같다.
ALTER TABLE price_watches
    ADD COLUMN interval_hours SMALLINT NOT NULL DEFAULT 12 CHECK (interval_hours IN (12, 24)),
    ADD COLUMN check_hour     SMALLINT NOT NULL DEFAULT 9 CHECK (check_hour BETWEEN 0 AND 23),
    ADD COLUMN check_minute   SMALLINT NOT NULL DEFAULT 0 CHECK (check_minute BETWEEN 0 AND 59),
    ADD CONSTRAINT ck_price_watches_half_day CHECK (interval_hours = 24 OR check_hour < 12);

-- 안내 메일을 보낸 뒤 결제하기까지 기다리는 시간(분)과, 밤(23시~8시)에도 결제하는 데 동의했는지.
ALTER TABLE price_watches
    ADD COLUMN wait_minutes         SMALLINT NOT NULL DEFAULT 3 CHECK (wait_minutes BETWEEN 3 AND 7),
    ADD COLUMN night_payment_agreed BOOLEAN  NOT NULL DEFAULT false;

-- 검색할 때 켠 자동 결제는 언제나 3분이다.
ALTER TABLE auto_payments
    ADD COLUMN wait_minutes SMALLINT NOT NULL DEFAULT 3 CHECK (wait_minutes BETWEEN 3 AND 7);

-- 위 조건 전체에 패스키로 서명한 기록. 결제 직전에 지금 조건과 대조하고, 서명한 기록이 없거나 다르면 결제하지 않는다.
-- signed_payload는 서명한 원문이고 challenge는 그 SHA-256이다. 원본은 감사 보관소(audit_location)에도 있다.
ALTER TABLE price_watches
    ADD COLUMN signing_request_id VARCHAR(64),
    ADD COLUMN signed_payload     TEXT,
    ADD COLUMN assertion          TEXT,
    ADD COLUMN passkey_id         BIGINT,
    ADD COLUMN audit_location     VARCHAR(512),
    ADD COLUMN audit_sha256       VARCHAR(64);

-- 서명 하나로 예약을 두 번 만들지 못한다.
CREATE UNIQUE INDEX uk_price_watches_signing_request ON price_watches (signing_request_id);
