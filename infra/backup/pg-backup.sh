#!/bin/sh
# PostgreSQL 백업. docker-compose.prod.yml의 db-backup 서비스가 이 파일을 돌린다.
#
#   pg-backup.sh daily          하루에 한 번 백업하며 계속 떠 있는다(서비스 기본 동작)
#   pg-backup.sh once <이름>    한 번 백업하고 끝난다. 배포가 새 이미지를 올리기 전에 before-deploy 로 부른다
#
# 결과: $BACKUP_DIR/<이름>-<UTC 시각>.dump (pg_dump custom 형식). 개인정보가 들어 있어 소유자만 읽는다.
# 다 만들고 목록을 읽어 확인한 뒤에야 .dump로 이름을 바꾼다. 중간에 끊긴 파일이 백업처럼 보이지 않는다.
# 접속 정보는 PGHOST · PGUSER · PGPASSWORD · PGDATABASE로 받는다. 복구 방법은 README "DB 백업과 복구".
set -eu
umask 077

DIR="${BACKUP_DIR:-/backups}"
# 이름마다 남기는 개수. 넘으면 오래된 것부터 지운다.
KEEP="${BACKUP_KEEP:-7}"
# 마지막 daily 백업이 이만큼(분) 지났으면 다시 백업한다. 컨테이너가 다시 떠도 하루에 한 번만 돈다.
DAILY_MINUTES="${BACKUP_DAILY_MINUTES:-1430}"

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

backup() {
  name="$1"
  mkdir -p "$DIR"
  file="$DIR/$name-$(date -u +%Y%m%dT%H%M%SZ).dump"
  # 앞서 끊긴 백업이 남긴 조각을 치운다.
  rm -f "$DIR/$name"-*.partial
  if ! pg_dump --format=custom --no-password --file="$file.partial" \
    || ! pg_restore --list "$file.partial" >/dev/null; then
    rm -f "$file.partial"
    log "ERROR 백업 실패: $name"
    return 1
  fi
  mv "$file.partial" "$file"
  log "백업 완료: $file ($(wc -c <"$file") bytes)"
  # 이름에 시각이 있어 이름 순서가 곧 시간 순서다. 새 백업을 만든 뒤에만 지운다.
  ls -1 "$DIR/$name"-*.dump | sort -r | tail -n "+$((KEEP + 1))" | while read -r old; do
    rm -f "$old"
    log "오래된 백업 삭제: $old"
  done
}

case "${1:-daily}" in
  once)
    name="${2:?백업 이름을 넣는다. 예: once before-deploy}"
    case "$name" in *[!a-z0-9-]* | daily) echo "이름은 영문 소문자 · 숫자 · 하이픈만 쓴다(daily 제외): $name" >&2; exit 2 ;; esac
    backup "$name"
    ;;
  daily)
    # sleep을 뒤에 두고 기다려야 docker stop이 바로 끝난다.
    trap 'exit 0' TERM INT
    while true; do
      if [ -z "$(find "$DIR" -name 'daily-*.dump' -mmin "-$DAILY_MINUTES" 2>/dev/null)" ]; then
        # 실패해도 죽지 않고 다음 차례(10분 뒤)에 다시 해 본다.
        backup daily || true
      fi
      sleep 600 &
      wait $!
    done
    ;;
  *)
    echo "사용법: pg-backup.sh daily | once <이름>" >&2
    exit 2
    ;;
esac
