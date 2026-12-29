-- 검색을 시작한 쪽. USER(사용자가 직접) | WATCH(조건부 자동 결제가 저장한 조건으로 다시 검색)
ALTER TABLE search_versions
    ADD COLUMN origin          VARCHAR(16) NOT NULL DEFAULT 'USER',
    -- 검색에 쓴 조건(JSON). 문장을 다시 해석하지 않고 같은 조건으로 다시 검색할 때 쓴다. 이 칸이 생기기 전에 끝난 검색은 비어 있다.
    ADD COLUMN fixed_criteria TEXT;

-- 뒤에서 다시 검색하는 동안에도 사용자는 새 검색을 시작할 수 있다. 사용자가 직접 시작한 검색만 하나로 묶는다.
DROP INDEX uk_search_versions_user_in_progress;
CREATE UNIQUE INDEX uk_search_versions_user_in_progress ON search_versions (user_id)
    WHERE status = 'IN_PROGRESS' AND origin = 'USER';
