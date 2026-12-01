-- 장소 추천 스냅샷(place_recommendations)의 숙소 좌표를 nullable로 바꾼다.
-- 공급사가 준 좌표만 적고, Google Places로 찾은 좌표는 적지 않는다(약관상 좌표는 30일까지만 잠시 저장할 수 있다).
-- 적지 않은 좌표는 응답할 때 유료 캐시(search_provider_responses)에서 다시 채운다.
ALTER TABLE place_recommendations
    ALTER COLUMN latitude DROP NOT NULL,
    ALTER COLUMN longitude DROP NOT NULL;

-- 이미 적힌 좌표 중 숙소 행에 좌표가 없는 것(= Google로 찾은 것)을 지운다.
UPDATE place_recommendations pr
SET latitude  = NULL,
    longitude = NULL
FROM search_stay_offers s
WHERE s.id = pr.stay_offer_id
  AND (s.latitude IS NULL OR s.longitude IS NULL);
