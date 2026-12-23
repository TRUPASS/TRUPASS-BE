-- 운영자에게 알린 일. 같은 일을 다시 알리지 않는다. issue_key는 종류 · 대상 번호 · 생긴 때로 만든다(OpsIssue).
CREATE TABLE ops_alerts
(
    issue_key VARCHAR(100) PRIMARY KEY,
    sent_at   TIMESTAMPTZ NOT NULL
);
