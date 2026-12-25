-- 탈퇴한 회원의 카드 지우기. 결제사의 결제 토큰을 폐기한 뒤 카드 정보와 토큰을 비운다. 행은 남긴다(mandates · checkouts가 가리킨다).
-- 결제사 호출은 탈퇴 트랜잭션에서 하지 않는다. 탈퇴할 때 withdrawn_at만 적고, 뒤에서 도는 작업이 지운다.

-- withdrawn_at: 이 고객이 탈퇴한 시각. 있으면 이 고객의 카드를 모두 지운다.
ALTER TABLE payment_customers
    ADD COLUMN withdrawn_at TIMESTAMPTZ;

-- 이 기능 전에 탈퇴한 회원의 카드도 지운다.
UPDATE payment_customers c
SET withdrawn_at = u.withdrawn_at
FROM users u
WHERE u.id = c.user_id
  AND u.withdrawn_at IS NOT NULL;

CREATE INDEX idx_payment_customers_withdrawn ON payment_customers (user_id) WHERE withdrawn_at IS NOT NULL;

-- erase_attempts: 지우기 시작한 횟수. 결과를 적을 때 그대로인지 보고, 그사이 다른 서버가 집었으면 적지 않는다.
-- erase_next_at: 이 시각이 지나면 (다시) 지운다. 비어 있으면 바로 지운다.
-- erased_at: 카드 정보와 토큰을 비운 시각.
ALTER TABLE payment_methods
    ALTER COLUMN billing_key DROP NOT NULL,
    ALTER COLUMN card_company DROP NOT NULL,
    ALTER COLUMN card_last4 DROP NOT NULL,
    ADD COLUMN erase_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN erase_next_at  TIMESTAMPTZ,
    ADD COLUMN erased_at      TIMESTAMPTZ,
    ADD CONSTRAINT ck_payment_methods_erased CHECK (
        (erased_at IS NULL AND billing_key IS NOT NULL AND card_company IS NOT NULL AND card_last4 IS NOT NULL)
        OR (erased_at IS NOT NULL AND status = 'DELETED' AND billing_key IS NULL AND card_company IS NULL
            AND card_last4 IS NULL AND expiry_month IS NULL AND expiry_year IS NULL));
