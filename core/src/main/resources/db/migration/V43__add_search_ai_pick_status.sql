-- AI 조합 추천의 결과: READY(조합 있음) | FAILED(만들지 못함) | NO_TASTE(반영할 취향이 없어 부르지 않음).
-- 끝나지 않은 버전과 이 칸이 생기기 전에 끝난 버전은 비어 있다.
ALTER TABLE search_versions
    ADD COLUMN ai_pick_status VARCHAR(16);
