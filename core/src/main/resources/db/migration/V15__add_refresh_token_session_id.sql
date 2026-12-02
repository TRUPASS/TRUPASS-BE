-- 패스키 · 본인 재확인(#56). 로그인마다 새로 만드는 무작위 세션 식별자다. access token의 sid 클레임과 같은 값이고,
-- refresh token을 교체(rotation)해도 새 토큰이 그대로 이어받는다.
-- "검증된 최근 로그인" 표식 · 패스키 challenge · 재확인 토큰이 세션을 이 값으로 가린다.
-- 세션 시작 시각(초 단위)만으로는 같은 초에 만든 두 세션을 구분할 수 없다.
-- NULL을 허용한다. 기본값 없는 NOT NULL이면 이전 버전으로 되돌렸을 때 이 컬럼을 모르는 INSERT가 실패한다.
-- NULL인 행(이 컬럼이 생기기 전이나 되돌린 동안 발급된 토큰)은 재발급할 때 코드가 식별자를 새로 만들어 준다.
ALTER TABLE refresh_tokens
    ADD COLUMN session_id VARCHAR(64);
