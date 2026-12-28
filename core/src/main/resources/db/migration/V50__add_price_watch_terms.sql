-- 조건부 자동 결제를 걸 때 사용자가 고른 재검색 일정. 시각은 한국 시간이다.
-- interval_hours 24: 매일 check_hour시, 12: 매일 check_hour시와 check_hour + 12시(그래서 0~11).
-- check_minute은 같은 시간대에 검색이 몰리지 않게 서버가 예약마다 정한 분이다. 회차마다 같다.
ALTER TABLE price_watches
    ADD COLUMN interval_hours SMALLINT NOT NULL DEFAULT 12 CHECK (interval_hours IN (12, 24)),
    ADD COLUMN check_hour     SMALLINT NOT NULL DEFAULT 9 CHECK (check_hour BETWEEN 0 AND 23),
    ADD COLUMN check_minute   SMALLINT NOT NULL DEFAULT 0 CHECK (check_minute BETWEEN 0 AND 59),
    ADD CONSTRAINT ck_price_watches_half_day CHECK (interval_hours = 24 OR check_hour < 12);
