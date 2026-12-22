-- 결제사 웹훅이 준 결제 키로 주문을 찾는다(COLLECT 단계의 external_id가 결제 키다).
CREATE INDEX idx_checkout_steps_payment ON checkout_steps (external_id) WHERE step_type = 'COLLECT';
