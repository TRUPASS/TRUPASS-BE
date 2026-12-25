-- AI 자동 결제로 승인한 주문인지. 결제 진행 · 완료 화면이 표시한다.
ALTER TABLE checkouts
    ADD COLUMN auto_approved BOOLEAN NOT NULL DEFAULT FALSE;

-- 결제하지 못했다고 알리는 메일(SKIPPED · FAILED). 보낼 것이 없으면 비어 있다.
-- result_mail_status: PENDING(보낼 차례를 기다림) | SENT | FAILED(포기함)
ALTER TABLE auto_payments
    ADD COLUMN result_mail_status   VARCHAR(16),
    ADD COLUMN result_mail_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN result_mail_next_at  TIMESTAMPTZ,
    ADD COLUMN result_mail_error    VARCHAR(32);

CREATE INDEX idx_auto_payments_result_mail ON auto_payments (result_mail_next_at)
    WHERE result_mail_status = 'PENDING';

-- 자동 결제 알림은 주문이 없을 수 있어, 화면이 그 검색의 결과로 보낸다.
ALTER TABLE notifications
    ADD COLUMN search_id BIGINT;
