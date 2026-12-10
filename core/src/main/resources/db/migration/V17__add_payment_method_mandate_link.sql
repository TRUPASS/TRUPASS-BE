-- 결제수단이 묶인 결제 권한. 결제 권한을 등록하면 채우고, 폐기하거나 새 권한으로 바꾸면 비운다.
-- mandate_valid_until이 지나면 연결이 풀린 것으로 본다(유효기간이 지난 권한은 결제에 쓸 수 없다).
-- 연결된 카드는 삭제할 수 없다(PAYMENT409_1). mandates가 payment_methods를 가리키므로 여기서는 외래 키를 걸지 않는다.
ALTER TABLE payment_methods
    ADD COLUMN mandate_id          BIGINT,
    ADD COLUMN mandate_valid_until DATE;
