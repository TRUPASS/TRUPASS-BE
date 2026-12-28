-- answer_text: 되묻기에 사용자가 답한 내용(예: "목적지 오사카, 출발일 2026-12-11, 돌아오는 날 2026-12-13, 인원 2명"). 답하지 않은 검색은 비어 있다.
-- 답하면 pending_requirements에 답을 합친 조건을 넣고 IN_PROGRESS로 돌아간다. 다음 수정 요청은 문장을 다시 해석하므로 이 글을 문장에 덧붙인다.
ALTER TABLE search_versions
    ADD COLUMN answer_text VARCHAR(200);
