-- 예약 취소와 환불. 완료된 주문(COMPLETED)을 사용자가 출발 전에 통째로 취소한다.
-- 주문 상태에 CANCELLING(취소하는 중) · CANCELLED(취소 끝)가 생긴다. 취소하는 중에도 새 주문은 할 수 있어 uk_checkouts_user_running에는 넣지 않는다.
-- cancel_requested_at · cancel_agreed_refund: 마지막 취소 요청과 그때 사용자가 확인한 환불 금액.
-- cancel_request_count: 취소를 요청한 횟수. 판매자가 거절하면 완료 상태로 돌아가고, 다시 요청하면 멱등키가 달라져야 저장된 거절을 다시 받지 않는다.
-- cancel_attempts: 이번 요청을 이어 간 횟수. 상대 서버가 답하지 않으면 나중에 이어 가고, 정한 횟수를 넘으면 수동 확인으로 멈춘다.
-- cancel_error: 마지막 요청이 끝나지 못한 까닭.
-- refunded_amount: 사용자에게 실제로 돌려준 금액. 결제 권한 월 한도에서 뺀다.
ALTER TABLE checkouts
    ADD COLUMN cancel_requested_at  TIMESTAMPTZ,
    ADD COLUMN cancel_agreed_refund BIGINT,
    ADD COLUMN cancel_request_count INT NOT NULL DEFAULT 0,
    ADD COLUMN cancel_attempts      INT NOT NULL DEFAULT 0,
    ADD COLUMN cancel_error         VARCHAR(32),
    ADD COLUMN refunded_amount      BIGINT,
    ADD COLUMN cancelled_at         TIMESTAMPTZ,
    ADD CONSTRAINT ck_checkouts_refund CHECK (refunded_amount BETWEEN 0 AND total_amount);

-- 판매자별 취소 결과. cancelled_at이 있으면 취소됐고 refunded_amount가 판매자가 돌려준 금액이다.
ALTER TABLE checkout_items
    ADD COLUMN cancelled_at    TIMESTAMPTZ,
    ADD COLUMN refunded_amount BIGINT,
    ADD COLUMN cancel_error    VARCHAR(32);

-- 취소 메일(reason = CANCELLED)은 주문마다 한 번이다. 확정 메일이 아직 나가지 않은 주문을 취소해도 취소 메일이 빠지지 않게 "보낼 메일은 하나"에서 뺀다.
CREATE UNIQUE INDEX uk_document_mails_cancelled ON document_mails (checkout_id) WHERE reason = 'CANCELLED';
DROP INDEX uk_document_mails_pending;
CREATE UNIQUE INDEX uk_document_mails_pending ON document_mails (checkout_id) WHERE status = 'PENDING' AND reason <> 'CANCELLED';
