#!/usr/bin/env bash
set -euo pipefail
umask 077

action=${1:-}
archive=${2:-}
project=${COMPOSE_PROJECT_NAME:-balearn-observability}
volumes=(prometheus alertmanager loki grafana)
helper=alpine:3.23

case "$action" in
  backup|restore) ;;
  *) printf 'Usage: bash transfer-data.sh backup|restore ARCHIVE_DIRECTORY\n' >&2; exit 2 ;;
esac

[[ $project =~ ^[a-z0-9][a-z0-9_-]*$ ]]
[[ -n $archive ]]
archive=$(realpath -m -- "$archive")
cd "$(dirname -- "$0")"

running=$(docker compose -p "$project" ps --status running -q)
if [[ -n $running ]]; then
  printf 'Stop the monitoring Compose project before transferring data.\n' >&2
  exit 1
fi

if [[ $action == restore ]]; then
  cd -- "$archive"
  for component in "${volumes[@]}"; do
    expected=$(awk -v name="$component.tar.gz" '$2 == name || $2 == "*" name {print $1}' SHA256SUMS)
    actual=$(sha256sum -- "$component.tar.gz" | cut -d ' ' -f 1)
    if [[ ! $expected =~ ^[a-f0-9]{64}$ || $expected != "$actual" ]]; then
      printf 'Checksum verification failed for %s.tar.gz.\n' "$component" >&2
      exit 1
    fi
    tar -tzf "$component.tar.gz" > /dev/null
  done
fi

for component in "${volumes[@]}"; do
  volume="${project}_${component}"
  if [[ $action == restore ]] && ! docker volume inspect "$volume" > /dev/null 2>&1; then
    docker volume create --label "com.docker.compose.project=$project" \
      --label "com.docker.compose.volume=$component" "$volume" > /dev/null
  fi
  labels=$(docker volume inspect --format '{{index .Labels "com.docker.compose.project"}} {{index .Labels "com.docker.compose.volume"}}' "$volume")
  if [[ $labels != "$project $component" ]]; then
    printf 'Unexpected Compose ownership labels for %s.\n' "$volume" >&2
    exit 1
  fi
  if [[ $action == restore ]]; then
    contents=$(docker run --rm --network none -v "$volume:/data:ro" "$helper" find /data -mindepth 1 -print -quit)
    if [[ -n $contents ]]; then
      printf 'Destination volume %s is not empty.\n' "$volume" >&2
      exit 1
    fi
  fi
done

if [[ $action == backup ]]; then
  mkdir -m 700 -- "$archive"
  cd -- "$archive"
  for component in "${volumes[@]}"; do
    docker run --rm --network none -v "${project}_${component}:/data:ro" "$helper" tar -czf - -C /data . > "$component.tar.gz"
  done
  sha256sum -- prometheus.tar.gz alertmanager.tar.gz loki.tar.gz grafana.tar.gz > SHA256SUMS
else
  for component in "${volumes[@]}"; do
    docker run --rm -i --network none -v "${project}_${component}:/data" "$helper" tar -xzpf - -C /data < "$component.tar.gz"
  done
fi
