#!/usr/bin/env bash
# 모니터링 EC2 안에서 Prometheus·Grafana·node-exporter를 띄운다(다시 실행해도 같은 결과). 04 11장
# 사용(SSM 세션, root): WEB_IP=<앱 EC2 사설 IP> [PERF_IP=<성능 시험 EC2 사설 IP>] [APP_ALERTS=on] [ALERT_TEST=1] bash up.sh
# 데이터는 /data(별도 EBS)에 남는다. 포트는 127.0.0.1에만 열고, 보기는 SSM 포트 포워딩으로만
# 로그인 없이 보기 전용(Viewer): 이 화면에 닿는 길이 IAM 역할 + SSM 포트 포워딩뿐이라 그 통제를 그대로 쓴다. 고치기는 관리자 로그인만
set -euo pipefail
cd "$(dirname "$0")"
: "${WEB_IP:?WEB_IP=<앱 EC2 사설 IP>}"
[[ "$WEB_IP" =~ ^10\.0\.[0-9]+\.[0-9]+$ ]] || { echo "WEB_IP는 VPC 사설 IP(10.0.x.x)만"; exit 1; }
PERF_IP=${PERF_IP:-}
[ -z "$PERF_IP" ] || [[ "$PERF_IP" =~ ^10\.0\.[0-9]+\.[0-9]+$ ]] || { echo "PERF_IP는 VPC 사설 IP만"; exit 1; }
mountpoint -q /data || { echo "/data가 붙어 있지 않아요(데이터 볼륨)"; exit 1; }
[ "$(findmnt -no SOURCE /data)" != "$(findmnt -no SOURCE /)" ] || { echo "/data가 루트 디스크예요"; exit 1; }

# 알림(04 11장) 웹훅: 바꾸기 전에 먼저 읽는다. SSM ${HOOK_PARAM}(SecureString, 기본 aws/ssm 키, 이 서버 역할이 읽을 수 있는 유일한 경로)
#  있음 → 연락처를 만들거나 새 값으로 바꾼다 / 없음(ParameterNotFound) → 연락처를 지운다(웹훅 폐기)
#  그 밖의 실패(권한·네트워크·형식) → 아무것도 바꾸지 않고 멈춘다(일시 오류로 연락처가 지워져 알림이 끊기지 않게)
# 값은 root·grafana만 읽는 파일로만 두고 출력하지 않는다
HOOK_PARAM=/homestamp/prod/monitoring/slack-webhook
APP_ALERTS=${APP_ALERTS:-off}; ALERT_TEST=${ALERT_TEST:-0}
[[ $APP_ALERTS =~ ^(on|off)$ && $ALERT_TEST =~ ^[01]$ ]] || { echo "APP_ALERTS=on|off, ALERT_TEST=0|1"; exit 1; }
HOOK=$(mktemp); ERR=$(mktemp); trap 'rm -f "$HOOK" "$ERR"' EXIT
if aws ssm get-parameter --region ap-northeast-2 --name "$HOOK_PARAM" --with-decryption --query Parameter.Value --output text > "$HOOK" 2> "$ERR"; then
  grep -qx 'https://hooks\.slack\.com/services/[A-Za-z0-9/]*' "$HOOK" || { echo "웹훅 형식이 Slack Incoming Webhook이 아니에요. 바꾸지 않고 멈춰요"; exit 1; }
  HOOK_STATE=present
elif grep -q ParameterNotFound "$ERR"; then
  : > "$HOOK"; HOOK_STATE=absent
else
  echo "웹훅을 읽지 못했어요($(grep -o 'AccessDenied[A-Za-z]*\|KMS[A-Za-z.]*\|Throttling[A-Za-z]*\|Could not connect[^:]*' "$ERR" | head -1)). 바꾸지 않고 멈춰요"; exit 1
fi

# 다시 켤 때 데이터 볼륨이 안 붙으면 Docker(=세 컨테이너)를 띄우지 않는다. 루트 디스크의 빈 /data에 지표를 쓰지 않게
mkdir -p /etc/systemd/system/docker.service.d
printf '[Unit]\nRequiresMountsFor=/data\n' > /etc/systemd/system/docker.service.d/10-hs-data.conf
systemctl daemon-reload

PROM=prom/prometheus:v3.5.0
GRAF=grafana/grafana:12.1.0
NODE=prom/node-exporter:v1.9.1

mkdir -p /data/conf /data/prometheus /data/grafana
sed -e "s/\${WEB_IP}/$WEB_IP/g" -e "s/\${PERF_IP}/${PERF_IP:-none}/g" prometheus.yml.tmpl > /data/conf/prometheus.yml
if [ -z "$PERF_IP" ]; then # 성능 시험 묶음 지우기
  python3 - /data/conf/prometheus.yml <<'PY'
import sys,re
p=sys.argv[1]; s=open(p).read()
s=re.sub(r'\n      # 성능 시험 EC2.*?\n          env: perf\n', '\n', s, flags=re.S)
open(p,'w').write(s)
PY
fi
rm -rf /data/conf/grafana && cp -r grafana /data/conf/grafana
chown 65534:65534 /data/prometheus; chown 472:472 /data/grafana

# Grafana 관리자 비밀번호: 처음 한 번 만들어 root만 읽는 파일에 둔다(저장소·채팅에 쓰지 않는다)
if [ ! -f /data/conf/grafana-admin ]; then
  umask 077; head -c 24 /dev/urandom | base64 | tr -d '/+=' > /data/conf/grafana-admin
fi
install -m 0440 -o 472 -g 472 /data/conf/grafana-admin /data/conf/grafana-admin.ro

# Grafana 비밀 키(연락처의 웹훅을 Grafana DB에 암호화해 둘 때 쓰는 키). 관리자 비밀번호와 같은 방식
if [ ! -f /data/conf/grafana-secret-key ]; then
  umask 077; head -c 32 /dev/urandom | base64 | tr -d '/+=' > /data/conf/grafana-secret-key
fi
install -m 0440 -o 472 -g 472 /data/conf/grafana-secret-key /data/conf/grafana-secret-key.ro

bash alerting/render-alerting.sh /data/conf/grafana/provisioning/alerting "$APP_ALERTS" "$ALERT_TEST" "$HOOK_STATE" "$HOOK"
chown -R 472:472 /data/conf/grafana/provisioning/alerting; chmod 0500 /data/conf/grafana/provisioning/alerting; chmod 0400 /data/conf/grafana/provisioning/alerting/*.yaml
echo "앱 알림: $APP_ALERTS, 시험 알림: $ALERT_TEST"

docker network inspect hsmon >/dev/null 2>&1 || docker network create hsmon >/dev/null
for c in prometheus grafana node-exporter; do docker rm -f $c >/dev/null 2>&1 || true; done

docker run -d --name node-exporter --network hsmon --restart unless-stopped --memory 64m \
  --pid host -v /:/host:ro,rslave $NODE --path.rootfs=/host >/dev/null
docker run -d --name prometheus --network hsmon --restart unless-stopped --memory 450m \
  -p 127.0.0.1:9090:9090 -v /data/conf/prometheus.yml:/etc/prometheus/prometheus.yml:ro -v /data/prometheus:/prometheus \
  $PROM --config.file=/etc/prometheus/prometheus.yml --storage.tsdb.retention.time=15d --storage.tsdb.retention.size=6GB >/dev/null
docker run -d --name grafana --network hsmon --restart unless-stopped --memory 300m \
  -p 127.0.0.1:3000:3000 -v /data/grafana:/var/lib/grafana \
  -v /data/conf/grafana/provisioning:/etc/grafana/provisioning:ro -v /data/conf/grafana/dashboards:/var/lib/grafana/dashboards:ro \
  -v /data/conf/grafana-admin.ro:/run/grafana-admin:ro -v /data/conf/grafana-secret-key.ro:/run/grafana-secret-key:ro \
  -e GF_SECURITY_ADMIN_PASSWORD__FILE=/run/grafana-admin -e GF_SECURITY_SECRET_KEY__FILE=/run/grafana-secret-key -e GF_AUTH_ANONYMOUS_ENABLED=true -e GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer -e GF_AUTH_ANONYMOUS_HIDE_VERSION=true \
  -e GF_ANALYTICS_REPORTING_ENABLED=false -e GF_ANALYTICS_CHECK_FOR_UPDATES=false -e GF_USERS_ALLOW_SIGN_UP=false \
  $GRAF >/dev/null
sleep 5; docker ps --format '{{.Names}} {{.Status}}'
