-- 되묻기: 목적지나 여행 날짜를 알 수 없으면 검색을 실패로 끝내지 않고 NEEDS_INPUT으로 멈춘 뒤 질문을 준다.
-- status: IN_PROGRESS | NEEDS_INPUT | COMPLETED | FAILED | CANCELED. 진행 중 유일 인덱스(uk_search_versions_user_in_progress)는 NEEDS_INPUT을 세지 않는다(답을 기다리는 동안 새 검색을 시작할 수 있다).
-- ask_back: 되묻기를 켜고 시작한 검색인지. 끄면 지금처럼 실패로 끝난다.
-- pending_requirements: 멈출 때까지 AI가 해석한 조건(JSON). 답을 받으면 AI를 다시 부르지 않고 이어서 검색한다.
-- pending_questions: 사용자에게 보여 줄 질문과 선택지(JSON 배열).
-- asked_at: 질문한 시각.
ALTER TABLE search_versions
    ADD COLUMN ask_back             BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN pending_requirements TEXT,
    ADD COLUMN pending_questions    TEXT,
    ADD COLUMN asked_at             TIMESTAMPTZ;
