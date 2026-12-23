-- 주문한 여행. 초안을 만들 때 그 순간의 항공 · 숙소 · 날짜를 복사해 둔다. 검색에서 고른 조합은 주문한 뒤에도 바꿀 수 있어,
-- 내 여행은 검색 결과가 아니라 이 행을 읽는다. 이 테이블 전에 만든 주문은 행이 없어 내 여행에 나오지 않는다.
-- start_date · end_date: 가는 편이 출발하는 날과 여행이 끝나는 날(오는 편 도착일. 편도면 체크아웃 날). 다가오는 · 지난 여행을 나눈다.
-- 항공 시각은 공항 현지 시각이라 시간대가 없다. inbound_*는 편도면 모두 비어 있다.
-- search_version_id · stay_offer_id: 추천 장소를 찾는 데만 쓴다. 검색 행이 지워져도 주문 기록은 남아야 해서 FK를 걸지 않는다.
-- hotel_latitude · hotel_longitude: 숙소 공급사가 준 좌표만 적는다. Google Places로 찾은 좌표는 30일까지만 저장할 수 있어 적지 않는다(V11과 같다).
-- card_*: 결제할 때의 카드. 카드를 지워도 결제 요약에 남는다.
CREATE TABLE checkout_trips
(
    checkout_id               BIGINT PRIMARY KEY REFERENCES checkouts (id) ON DELETE CASCADE,
    search_version_id         BIGINT       NOT NULL,
    stay_offer_id             BIGINT       NOT NULL,
    destination_city_code     VARCHAR(3),
    destination_name          VARCHAR(100),
    start_date                DATE         NOT NULL,
    end_date                  DATE         NOT NULL,
    nights                    INT          NOT NULL,
    traveler_count            INT          NOT NULL,
    airline_name              VARCHAR(100) NOT NULL,
    cabin_class               VARCHAR(16)  NOT NULL,
    outbound_flight_no        VARCHAR(120),
    outbound_origin           VARCHAR(3)   NOT NULL,
    outbound_destination      VARCHAR(3)   NOT NULL,
    outbound_departing_at     TIMESTAMP    NOT NULL,
    outbound_arriving_at      TIMESTAMP    NOT NULL,
    outbound_duration_minutes INT,
    outbound_stops            INT          NOT NULL,
    inbound_flight_no         VARCHAR(120),
    inbound_origin            VARCHAR(3),
    inbound_destination       VARCHAR(3),
    inbound_departing_at      TIMESTAMP,
    inbound_arriving_at       TIMESTAMP,
    inbound_duration_minutes  INT,
    inbound_stops             INT,
    hotel_name                VARCHAR(200) NOT NULL,
    room_type                 VARCHAR(200),
    hotel_address             VARCHAR(300),
    hotel_latitude            DOUBLE PRECISION,
    hotel_longitude           DOUBLE PRECISION,
    breakfast_included        BOOLEAN      NOT NULL,
    check_in                  DATE         NOT NULL,
    check_out                 DATE         NOT NULL,
    card_company              VARCHAR(64)  NOT NULL,
    card_last4                VARCHAR(4)   NOT NULL,
    CONSTRAINT ck_checkout_trips_dates CHECK (start_date <= end_date AND check_in < check_out)
);
