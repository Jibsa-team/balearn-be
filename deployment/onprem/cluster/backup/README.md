# 인프라 VM의 MySQL 백업

이 작업은 공유 MySQL의 단일 데이터베이스를 한국 시간 매일 04시에 저장한다. 앱 배포만으로 타이머가 설치되지는 않는다. 파일 저장소, Redis, Elasticsearch, DB 계정과 DB 서버 설정은 별도로 복구해야 한다.

## 설치 전 확인

- Ubuntu에서 `bash test-storage.sh`로 저장소 검사 동작을 확인한다. util-linux의 mountpoint와 findmnt를 사용한다. 일반 디렉터리, 심볼릭 링크, tmpfs·ramfs, 루트 파일시스템과 장치 번호가 같은 마운트는 거부한다. 서로 다른 장치 번호만으로 물리적 분리나 암호화 여부를 확인할 수 없으므로 운영자가 별도로 검증한다.

- 인프라와 장애 범위가 다른 암호화 저장소를 /mnt/balearn-backup 에 마운트한다. 마운트가 없으면 실행이 실패한다. 대상은 root만 접근하며 원자적 이름 변경과 sync를 지원해야 한다. 용량, 접근 권한과 재부팅 후 마운트를 먼저 확인한다.
- 보존 기간과 공간 경보는 저장소에서 설정한다. 이 스크립트는 기존 사본을 삭제하지 않는다. 권장 보존량은 일간 7개, 주간 4개, 월간 3개다.
- 인프라 VM의 /opt/balearn/cluster/infra.compose.yml 과 /opt/balearn/shared/.env 를 사용한다. InnoDB를 전제로 하며 DDL 수행 시간대와 겹치지 않게 한다. 컨테이너의 기존 MySQL 관리자 자격으로 덤프를 실행한다.
- 운영 변경 승인 후 이 디렉터리를 /opt/balearn/cluster/backup 에 배치한다. 스크립트와 유닛은 root 소유이며 다른 계정이 변경할 수 없어야 한다.

## 첫 실행과 검증

인프라 VM에서 아래 명령을 root로 실행한다.

```bash
cd /opt/balearn/cluster/backup
install -m 0644 balearn-mysql-backup.{service,timer} /etc/systemd/system/
systemctl daemon-reload
systemctl start balearn-mysql-backup.service
systemctl show balearn-mysql-backup.service -p Result
```

새 디렉터리에서 `sha256sum -c SHA256SUMS`를 실행한다. 격리된 빈 MySQL 8 인스턴스에 복원하고 팀·일정·미션 레코드를 검증한 후에만 `systemctl enable --now balearn-mysql-backup.timer`로 예약한다. Persistent 옵션으로 인해 누락된 실행이 즉시 시작될 수 있다. 중단하려면 타이머를 disable --now 처리한다.

덤프 종료 코드, 압축, 테이블 정의와 체크섬을 검증한 뒤에만 /var/lib/balearn-observability/backup-success 에 스냅샷 시작 시각을 기록한다. 이 값은 복원 시험 성공을 뜻하지 않는다. [수집기 설치](../../observability/README.md) 후 Prometheus의 host 대상과 balearn_backup_last_success_unixtime, 26시간 경보를 확인한다.

## 격리 시험

이 디렉터리에서 합성 데이터를 사용하는 일회용 컨테이너로 실행한다. 운영 DB에 연결하지 않는다.

```bash
set -eu
export MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)"
id=$(docker run -d --rm --network none --tmpfs /var/lib/mysql -e MYSQL_ROOT_PASSWORD -e MYSQL_DATABASE=backup_test -v "$PWD:/check:ro" mysql:8.0)
trap 'docker stop "$id" >/dev/null' EXIT
for n in $(seq 1 60); do
  if docker exec "$id" mysqladmin -h127.0.0.1 ping --silent; then break; fi
  sleep 1
done
docker exec -e MYSQL_ROOT_PASSWORD "$id" bash /check/test-backup.sh
```

테스트는 Compose 호출을 컨테이너 안의 동일 명령으로 대체한다. 실제 스토리지와 systemd 실행은 별도 점검 대상이다.
