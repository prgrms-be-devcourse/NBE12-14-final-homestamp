#!/usr/bin/env bash
# 모니터링 EC2 안에서 Prometheus·Grafana·node-exporter를 띄운다(다시 실행해도 같은 결과). 04 11장
# 사용(SSM 세션, root): WEB_IP=<앱 EC2 사설 IP> [PERF_IP=<성능 시험 EC2 사설 IP>] bash up.sh
# 데이터는 /data(별도 EBS)에 남는다. 포트는 127.0.0.1에만 열고, 보기는 SSM 포트 포워딩으로만
set -euo pipefail
cd "$(dirname "$0")"
: "${WEB_IP:?WEB_IP=<앱 EC2 사설 IP>}"
[[ "$WEB_IP" =~ ^10\.0\.[0-9]+\.[0-9]+$ ]] || { echo "WEB_IP는 VPC 사설 IP(10.0.x.x)만"; exit 1; }
PERF_IP=${PERF_IP:-}
[ -z "$PERF_IP" ] || [[ "$PERF_IP" =~ ^10\.0\.[0-9]+\.[0-9]+$ ]] || { echo "PERF_IP는 VPC 사설 IP만"; exit 1; }
mountpoint -q /data || { echo "/data가 붙어 있지 않아요(데이터 볼륨)"; exit 1; }
[ "$(findmnt -no SOURCE /data)" != "$(findmnt -no SOURCE /)" ] || { echo "/data가 루트 디스크예요"; exit 1; }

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

docker network inspect hsmon >/dev/null 2>&1 || docker network create hsmon >/dev/null
for c in prometheus grafana node-exporter; do docker rm -f $c >/dev/null 2>&1 || true; done

docker run -d --name node-exporter --network hsmon --restart unless-stopped --memory 64m \
  --pid host -v /:/host:ro,rslave $NODE --path.rootfs=/host >/dev/null
docker run -d --name prometheus --network hsmon --restart unless-stopped --memory 450m \
  -p 127.0.0.1:9090:9090 -v /data/conf/prometheus.yml:/etc/prometheus/prometheus.yml:ro -v /data/prometheus:/prometheus \
  $PROM --config.file=/etc/prometheus/prometheus.yml --storage.tsdb.retention.time=15d --storage.tsdb.retention.size=6GB \
  --web.enable-remote-write-receiver >/dev/null
docker run -d --name grafana --network hsmon --restart unless-stopped --memory 300m \
  -p 127.0.0.1:3000:3000 -v /data/grafana:/var/lib/grafana \
  -v /data/conf/grafana/provisioning:/etc/grafana/provisioning:ro -v /data/conf/grafana/dashboards:/var/lib/grafana/dashboards:ro \
  -v /data/conf/grafana-admin.ro:/run/grafana-admin:ro \
  -e GF_SECURITY_ADMIN_PASSWORD__FILE=/run/grafana-admin -e GF_AUTH_ANONYMOUS_ENABLED=false \
  -e GF_ANALYTICS_REPORTING_ENABLED=false -e GF_ANALYTICS_CHECK_FOR_UPDATES=false -e GF_USERS_ALLOW_SIGN_UP=false \
  $GRAF >/dev/null
sleep 5; docker ps --format '{{.Names}} {{.Status}}'
