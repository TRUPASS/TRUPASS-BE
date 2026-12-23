-- 하루 백업의 상태. 서버의 db-backup 컨테이너(infra/backup/pg-backup.sh)가 10분마다 적고, core는 읽어서 멈췄으면 알린다(BackupOpsIssues).
-- last_success_at: 남아 있는 가장 최근 하루 백업의 시각. 하나도 없으면 비어 있다.
-- checked_at: 컨테이너가 마지막으로 적은 시각.
CREATE TABLE backup_status
(
    name            VARCHAR(40) PRIMARY KEY,
    last_success_at TIMESTAMPTZ,
    checked_at      TIMESTAMPTZ NOT NULL
);
