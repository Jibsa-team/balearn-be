#!/usr/bin/env bash
# Run only inside a disposable MySQL container without production credentials.
set -euo pipefail
cd "$(dirname "$0")"
source ./mysql-backup.sh
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
[[ $MYSQL_DATABASE == backup_test ]]
mysql -uroot "$MYSQL_DATABASE" -e "CREATE TABLE sample(id int PRIMARY KEY, body varchar(64)); INSERT INTO sample VALUES (1,'sample-17');"
# Exercise the production dump command without the Docker transport.
docker() {
  [[ $1 == compose && $6 == exec && $7 == -T && $8 == mysql ]] || return 1
  shift 8
  "$@"
}
backup "$work" "$work"
file=("$work"/mysql-*/balearn-mysql.sql.gz)
mysql -uroot -e 'CREATE DATABASE restored'
gzip -dc "$file" | mysql -uroot restored
[[ $(mysql -uroot -N restored -e 'SELECT body FROM sample WHERE id=1') == sample-17 ]]
[[ -s $work/backup-success ]]
echo 123 > "$work/backup-success"
for failure in partial empty; do
  if [[ $failure == partial ]]; then
    dump_mysql() { echo 'CREATE TABLE sample(id int);'; return 1; }
  else
    dump_mysql() { echo '-- empty'; }
  fi
  set +e
  (set -e; backup "$work" "$work")
  rc=$?
  set -e
  [[ $rc != 0 && $(cat "$work/backup-success") == 123 ]]
  [[ $(find "$work" -mindepth 1 -maxdepth 1 -type d | wc -l) == 1 ]]
done
echo 'PASS: restore, interrupted dump, empty dump, cleanup and marker preservation'
