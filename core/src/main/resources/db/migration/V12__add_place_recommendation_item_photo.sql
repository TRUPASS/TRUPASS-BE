-- 추천 장소마다 표시 전용 대표 사진(카카오 이미지 검색) 주소를 적는다.
-- 찾지 못했으면 NULL이다. 후기를 다시 찾을 때 함께 바꾸고, 검색이 실패하면 지운다(오래된 사진을 남기지 않는다).
ALTER TABLE place_recommendation_items
    ADD COLUMN photo_url           TEXT,
    ADD COLUMN photo_thumbnail_url TEXT,
    ADD COLUMN photo_page_url      TEXT;
