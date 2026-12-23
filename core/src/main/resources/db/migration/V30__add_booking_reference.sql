-- 여행자가 항공사 · 호텔에 말하는 예약번호(항공 PNR 등). 판매자가 따로 주지 않으면 비어 있고, CONFIRM 단계의 external_id를 보여 준다.
ALTER TABLE checkout_items ADD COLUMN booking_reference VARCHAR(64);
