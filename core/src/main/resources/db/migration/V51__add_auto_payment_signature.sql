-- 검색하면서 켠 자동 결제에 패스키로 서명한 기록. 검색 문장 · 여행자 · 최대 금액(max_amount) · 기다리는 시간(wait_minutes)에 서명한다.
-- 결제 직전에 지금 값과 대조하고, 서명한 기록이 없거나 다르면 결제하지 않는다. 이 버전 전에 켠 것과 조건부 자동 결제가 넘긴 것(price_watches에 서명이 있다)은 비어 있다.
-- signed_payload는 서명한 원문이고 challenge는 그 SHA-256이다. 원본은 감사 보관소(audit_location)에도 있다.
ALTER TABLE auto_payments
    ADD COLUMN signing_request_id VARCHAR(64),
    ADD COLUMN signed_payload     TEXT,
    ADD COLUMN assertion          TEXT,
    ADD COLUMN passkey_id         BIGINT,
    ADD COLUMN audit_location     VARCHAR(512),
    ADD COLUMN audit_sha256       VARCHAR(64);

-- 서명 하나로 자동 결제를 두 번 켜지 못한다.
CREATE UNIQUE INDEX uk_auto_payments_signing_request ON auto_payments (signing_request_id);
