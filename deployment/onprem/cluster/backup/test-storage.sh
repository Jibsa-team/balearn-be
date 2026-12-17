#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
source ./mysql-backup.sh

reject() {
  if check_storage "$1"; then
    echo "Unexpectedly accepted $1" >&2
    exit 1
  fi
}

# Exercise real Linux mount metadata without creating or changing mounts.
mountpoint -q /dev/shm
reject /dev/shm
reject /this-path-must-not-exist

# Simulate a bind mount from the root volume and an independent filesystem.
mountpoint() { return 0; }
findmnt() { echo ext4; }
stat() {
  if [[ $3 == / ]]; then echo 10; else echo "$device"; fi
}
device=10
reject /tmp
device=11
check_storage /tmp
findmnt() { echo nfs4; }
check_storage /tmp
findmnt() { return 1; }
reject /tmp
echo 'PASS: tmpfs, missing mount, root bind, separate ext4, NFS and metadata failure'
