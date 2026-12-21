#!/usr/bin/env bash
set -euo pipefail
umask 077

dump_mysql() {
  docker compose --env-file /opt/balearn/shared/.env \
    -f /opt/balearn/cluster/infra.compose.yml exec -T mysql sh -ec '
      export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
      exec mysqldump --single-transaction --quick --skip-lock-tables --no-tablespaces \
        --set-gtid-purged=OFF --hex-blob --routines --events --triggers \
        --default-character-set=utf8mb4 -uroot "$MYSQL_DATABASE"
    '
}

# Run in a subshell so cleanup also runs when the pipeline fails.
backup() (
  local root=$1 markers=$2 stage marker="" epoch final
  epoch=$(date +%s)
  stage=$(mktemp -d "$root/.incomplete.XXXXXXXX")
  trap 'if [[ -n "$marker" ]]; then rm -f -- "$marker"; fi; if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi' EXIT
  final="$root/mysql-$(date -u +%Y%m%dT%H%M%SZ)-${stage##*.}"
  dump_mysql | gzip -1 > "$stage/balearn-mysql.sql.gz"
  (
    cd "$stage"
    gzip -t balearn-mysql.sql.gz
    gzip -dc balearn-mysql.sql.gz | awk '/^CREATE TABLE / {found=1} END {exit !found}'
    sha256sum balearn-mysql.sql.gz > SHA256SUMS
    sync -f .
    sha256sum -c SHA256SUMS
  )
  mv -T -- "$stage" "$final"
  stage=""
  sync -f "$root"
  marker=$(mktemp "$markers/.success.XXXXXXXX")
  printf '%s\n' "$epoch" > "$marker"
  mv -T -- "$marker" "$markers/backup-success"
  marker=""
)

check_storage() {
  local target=$1 fs target_device root_device
  [[ -d "$target" && ! -L "$target" ]] || return 1
  mountpoint -q "$target" || return 1
  fs=$(findmnt -rn -M "$target" -o FSTYPE) || return 1
  case "$fs" in
    ''|tmpfs|ramfs|devtmpfs|overlay|squashfs|proc|sysfs) return 1 ;;
  esac
  target_device=$(stat -c %d "$target") || return 1
  root_device=$(stat -c %d /) || return 1
  [[ "$target_device" != "$root_device" ]]
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then
  root=/mnt/balearn-backup
  exec 9>/run/balearn-mysql-backup.lock
  flock -n 9
  check_storage "$root" || { echo 'Backup mount unavailable or unsuitable' >&2; exit 1; }
  backup "$root" /var/lib/balearn-observability
fi
