-- 세션 수명 제한(#55). refresh token을 교체(rotation)해도 세션이 시작된 시각은 이어받아, 그 시각부터 절대 만료를 잰다.
-- NULL을 허용한다. 기본값 없는 NOT NULL이면 이전 버전으로 되돌렸을 때 이 컬럼을 모르는 INSERT가 실패한다.
-- NULL인 행(되돌린 동안 발급된 토큰)은 코드가 created_at을 세션 시작으로 본다.
ALTER TABLE refresh_tokens
    ADD COLUMN session_started_at TIMESTAMPTZ;

-- 이미 발급된 토큰은 발급 시각을 세션 시작으로 둔다. 여기서 폐기하거나 expires_at을 고치지 않는다.
-- 새 한도(미사용 만료·절대 만료)는 재발급 요청이 올 때 계산해서 적용한다.
UPDATE refresh_tokens
SET session_started_at = created_at
WHERE session_started_at IS NULL;
