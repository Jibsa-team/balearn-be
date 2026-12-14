# Balearn 운영 모니터링

모니터링 전용 호스트에서 운영 앱과 분리된 Docker Compose 프로젝트로 실행한다. 별도 VM에서 시작한 뒤 Docker가 실행되는 물리 PC나 클라우드 Linux VM으로 옮길 수 있다. Windows PC에서는 Docker Desktop과 WSL2의 Linux 셸을 사용한다.

## 시작

이 폴더에서 Docker Compose 2.24.4 이상을 사용한다. 운영 주소와 비밀값은 Git에서 제외한 로컬 설정에 저장한다.

```bash
install -d -m 700 runtime
install -d -m 755 targets/local
if [ ! -s runtime/grafana-admin-password ]; then
  (umask 077; openssl rand -hex 24 > runtime/grafana-admin-password)
fi
chmod 0444 runtime/grafana-admin-password
install -m 644 targets/*.json targets/local/
printf 'BALEARN_TARGETS_DIR=./targets/local\n' > .env
docker compose config --quiet
docker compose up -d
```

운영자 PC에서 `ssh -L 3300:127.0.0.1:3300 monitor-user@monitor-host`를 연결하고 `http://127.0.0.1:3300`의 Grafana에 로그인한다. 사용자는 `admin`이고 초기 비밀번호는 위에서 생성한 파일에 있다. 초기 비밀번호는 새 Grafana 볼륨을 만들 때 사용한다. 운영 망에서 직접 접속이 필요하면 운영자 전용 VPN 또는 인증된 HTTPS 프록시를 사용한다.

## 수집 대상

`targets/local/`의 JSON은 아래처럼 작성한다. 예제 호스트명은 실제 사설 DNS 또는 VPN 주소로 바꾸고 `node`에는 `blue`, `green`, `infra` 같은 역할 이름을 쓴다. Prometheus는 파일 변경을 자동 감지한다. 등록하지 않은 수집원의 대시보드는 데이터 없음으로 표시된다.

```json
[
  {"targets":["http://app-blue.internal:8080/actuator/health"],"labels":{"node":"blue","component":"backend"}},
  {"targets":["http://app-blue.internal:3000/"],"labels":{"node":"blue","component":"frontend"}}
]
```

| 파일 | 대상 |
|---|---|
| `node.json` | 위 형식으로 Blue·Green 각각의 FE·BE 헬스 주소. |
| `public.json` | 공개 HTTPS 홈 URL. HTTPS와 HTTP 200을 확인한다. |
| `kakao.json` | 공개 주소의 `/oauth2/authorization/kakao`. 302와 카카오 호스트 이동을 확인한다. 계정 인증 완료는 별도 검증한다. |
| `backend.json` | 두 앱 노드의 `host:8080`과 `node` 라벨. 승인된 운영 배포 때 각 `node.env`에 `BALEARN_METRICS_ENABLED=true`, `BALEARN_ACTUATOR_ENDPOINTS=health,prometheus`를 넣고 갱신된 노드 Compose와 앱을 반영한다. 공개 Caddy는 Actuator 경로를 차단한다. |
| `edge.json` | 인프라 `host:9180`. 갱신된 Caddy 설정의 `metrics-extra/`에 `agents/edge-metrics.caddy`를 두고 `agents/infra.observability.compose.yml`를 인프라 Compose와 사용한다. |
| `host.json` | VM별 `host:9100`과 `node` 라벨. node_exporter를 사설 주소로 실행한다. |

수집 대상 JSON은 Prometheus 컨테이너가 읽을 수 있어야 한다. API 키와 인증서는 `runtime/`에 둔다. 새 메트릭 포트는 모니터링 서버에서만 접근할 수 있게 방화벽을 설정한다. 클라우드에서는 VPC나 VPN을 사용한다.

공개 HTTPS 확인기는 VMware 호스트 밖에 두면 호스트 전원이 꺼지거나 운영망 연결이 끊겼을 때도 장애를 감지할 수 있다. 운영망 내부에서 공개 주소로 돌아오는 NAT 경로가 없다면 `public.json`과 `kakao.json`을 `[]`로 두고 외부에서 공개 HTTPS를 확인한다. LAN의 HTTPS와 카카오 진입은 Caddy에 직접 연결해서 확인할 수 있다.

### 배포 및 백업 지표

각 Linux VM에 `agents/ops-snapshot.py`를 `/opt/balearn/observability/ops-snapshot.py`로, 제공된 두 systemd 유닛을 `/etc/systemd/system/`에 설치한다. `/etc/default/balearn-observability-snapshot`에 인프라는 `BALEARN_OBS_ROLE=infra`, 앱 노드는 `BALEARN_OBS_ROLE=node`를 저장한다. `/var/lib/node_exporter/textfile_collector`를 만든 뒤 node_exporter 설정에 `--collector.textfile.directory=/var/lib/node_exporter/textfile_collector`를 추가한다. `systemctl daemon-reload` 후 `systemctl enable --now balearn-observability-snapshot.timer`를 실행한다.

예약 백업은 검증이 끝난 뒤 `/var/lib/balearn-observability/backup-success`에 Unix 초를 한 줄로 원자적으로 기록한다. 이 값이 없거나 26시간을 넘으면 경고가 뜬다. 미션 점수와 자료 정리 대기열은 공유 DB를 기준으로 표시한다.

## 경보와 로그

- 기본 Alertmanager 설정으로 Grafana에서 경보를 확인한다. 외부 알림이 필요하면 `config/alertmanager.webhook.example.yml`를 복사해 `BALEARN_ALERTMANAGER_CONFIG`로 지정한다. 웹훅 URL은 `runtime/alert-webhook-url`에 저장하고 컨테이너에서 읽을 권한을 준다. 장애 및 복구 알림을 모두 확인한다.
- 로그 수신 DNS가 포함된 서버 인증서와 키, 에이전트 인증서를 검증할 CA를 각각 `runtime/ingest.crt`, `runtime/ingest.key`, `runtime/agent-ca.crt`에 둔다. `BALEARN_LOG_HOST`에 사설 DNS를, `BALEARN_LOG_BIND`에 사설 수신 주소를 설정하고 `docker compose --profile remote-logs up -d`로 mTLS 수신기를 켠다.
- 각 Linux VM의 Alloy에 `agents/collector.alloy`를 설치한다. Alloy 서비스 환경에 `BALEARN_MONITOR_NODE`, `BALEARN_LOG_PUSH_URL`(`https://수집호스트:8443/loki/api/v1/push`), `BALEARN_LOG_SERVER_CA`, `BALEARN_LOG_AGENT_CERT`, `BALEARN_LOG_AGENT_KEY`를 지정한다. 서비스 계정에 journal과 자신의 인증서를 읽을 권한을 준다. 노드마다 별도 클라이언트 인증서를 사용한다.
- 인프라의 로그 드라이버는 위 Compose 파일을 통해 바꾼다. 앱 노드에는 `agents/node.observability.compose.yml`를 `/opt/balearn/cluster/node.observability.compose.yml`로 설치한다. 갱신된 `node-agent.py`가 이후 롤링에서도 이 설정을 사용한다. 드라이버 변경은 승인된 운영 배포에서 컨테이너 재생성과 함께 반영한다.
- 중앙에는 상태, 응답 시간, 경로 그룹, 요청 ID와 로그 분류만 보낸다. 전체 경로, HTTP 헤더, 앱 로그 본문은 소스에서 제외한다. 중앙 Loki 보관은 14일, Prometheus는 30일 또는 약 8GB 이내다.

## 다른 호스트로 이전

1. 대상 호스트에 사설망 경로와 동일한 Compose 설정을 준비한다. 운영 주소·수신처·인증서를 보안 경로로 이전한다.
2. 원본에서 `docker compose stop`으로 모니터링을 정지한 뒤 `bash transfer-data.sh backup /안전한/새/보관경로`를 실행한다. Prometheus·Alertmanager·Loki·Grafana 볼륨과 SHA-256 목록이 생성된다.
3. 새 호스트에서 Compose 서비스를 처음 만들기 전에 `bash transfer-data.sh restore /복사한/보관경로`로 복원한다. 스크립트가 비어 있는 대상 볼륨을 준비하고, 실행 중인 프로젝트와 내용이 있는 볼륨에는 쓰기 작업을 거부한다. 커스텀 Compose 프로젝트라면 각 측에서 `COMPOSE_PROJECT_NAME`을 설정한다.
4. 대상에서 스택을 켜 이전 시계열, 로그, 대시보드, 경보 수신을 확인한다. 수집 DNS나 인증서가 달라졌으면 에이전트 설정을 갱신한다. 복귀할 때는 대상 스택을 정지한 뒤 기존 DNS와 기존 스택을 사용한다.
