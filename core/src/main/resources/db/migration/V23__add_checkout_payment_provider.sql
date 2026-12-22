-- 주문의 결제사(mock | toss). 결제 결과는 결제한 결제사만 안다. 설정을 바꾼 채로 이어 가면 다른 결제사가 "모르는 결제"로 답해
-- 승인된 결제를 두고 되돌림 완료로 닫을 수 있어, 같은 결제사 설정일 때만 진행한다. 이 컬럼 전의 주문은 모두 Mock PG다(토스는 주문 시작을 막아 두었다).
ALTER TABLE checkouts
    ADD COLUMN payment_provider VARCHAR(16) NOT NULL DEFAULT 'mock';
ALTER TABLE checkouts
    ALTER COLUMN payment_provider DROP DEFAULT;
