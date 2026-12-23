-- 국내 여행인지(출발 · 도착 도시가 같은 나라). 승인 전 초안을 다시 보여 줄 때 여권 만료 알림을 처음과 같게 계산하는 데 쓴다.
-- 이 칸이 생기기 전에 만든 주문은 알 수 없어 해외로 본다(모르는 도시가 섞인 검색과 같다).
ALTER TABLE checkout_trips ADD COLUMN domestic BOOLEAN NOT NULL DEFAULT FALSE;
