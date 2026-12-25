-- 조합 안내 메일의 멈추기 링크. 토큰 원문은 저장하지 않고 SHA-256(hex)만 둔다. 메일을 보내기 전에 적고, 탈퇴하면 비운다.
ALTER TABLE auto_payments
    ADD COLUMN cancel_token_hash VARCHAR(64);

CREATE UNIQUE INDEX uk_auto_payments_cancel_token ON auto_payments (cancel_token_hash)
    WHERE cancel_token_hash IS NOT NULL;
