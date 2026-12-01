# HTTPS 입구(nginx + Let's Encrypt) 런북

앱 EC2(`homestamp-web`)의 입구 nginx를 설치하고, Let's Encrypt 인증서를 처음 받고, 자동 갱신과 블루/그린 전환에 연결하는 절차다. 설정 원본은 `infra/nginx/`(04 3-2 "입구는 nginx 하나").

- 실행자: 운영 담당. EC2에는 관리 역할의 셸(`homestamp-shell` 문서)로 들어간다(04 8장). 들어갈 때마다 대장에 적는다
- 2026-11-29 실제 EC2에 처음 설치하며 돌렸다(로컬 격리 시험 `infra/nginx/test/local-test.sh`도 통과). 그때 확인한 것을 0·3·4장에 적었다
- SSM 셸에는 이 문서의 명령 블록만 붙여 넣는다. 세션을 여는 명령과 다른 글을 한꺼번에 붙여 넣으면, 남은 줄이 세션이 끝난 뒤 **노트북에서** 실행된다. 긴 heredoc을 붙여 넣으면 화면에 입력이 겹쳐 보일 수 있는데, 실행 결과로 판단한다

```
브라우저 ─80/443─▶ nginx(컨테이너, network_mode: host)
                    ├─ /.well-known/acme-challenge/  → /var/www/certbot (80)
                    ├─ /api/                          → upstream homestamp_app (127.0.0.1:<blue|green>)
                    └─ 그 밖                          → /srv/homestamp/front/current (React)
certbot(컨테이너) ── 하루 한 번 systemd 타이머 ── renew → 바뀌면 nginx -t → reload
```

## 파일과 위치 (EC2)

| 위치 | 무엇 | 저장소 |
|---|---|---|
| `/opt/homestamp/nginx/` | `infra/nginx/`를 그대로 복사 | 원본 |
| `/opt/homestamp/nginx/homestamp.env` | 도메인·사진 버킷·첫 앱 주소·HSTS(비밀값 없음) | `homestamp.env.example`만 |
| `/opt/homestamp/nginx/run/` | `render.sh`·`switch-upstream.sh`가 만드는 실행 설정 | 올리지 않음 |
| `/etc/letsencrypt/` | 인증서와 키(certbot 기본 권한: `archive/`·`live/` 0700 root, 키 0600) | **절대 올리지 않음** |
| `/var/www/certbot/` | ACME 확인 파일(잠깐 생겼다 지워짐) | — |
| `/srv/homestamp/front/` | 화면: `current` → `releases/<배포 ID>`, 공용 `assets/`(배포-화면.md) | `deploy-front.sh`가 만든다 |

nginx 컨테이너는 읽기 전용 루트, `no-new-privileges`, 권한은 `NET_BIND_SERVICE·SETUID·SETGID·CHOWN`만 둔다. 인증서 폴더는 읽기 전용으로 묶는다. 접속 기록은 경로만(쿼리 문자열·Referer 없음) 표준 출력으로 내보내 Docker 로그 회전(10MB×3)을 따른다.

## 0. 시작 전 확인 (차단 조건)

- [ ] 도메인과 IP: `terraform output web_public_ip`(인프라 담당)와 `dig +short A homestamp.cloud`가 같다. IPv6(AAAA) 레코드는 두지 않는다(EC2에 IPv6 없음). DNS 변경은 등록 업체에서 인프라 담당이 한다
- [ ] 보안 그룹: 들어오는 80·443이 열려 있고(ACME 확인은 80), 나가는 443이 열려 있다(certbot → Let's Encrypt). 앱 포트·9091/9092는 바깥에 열지 않는다(`security_groups.tf`)
- [ ] EC2에 Docker Compose 플러그인이 있다: `docker compose version`. Amazon Linux 2023의 `docker` 패키지(25.0.18)에는 들어 있지 않았다(2026-11-29 확인). Docker 공식 릴리스의 정해진 판을 받아 **체크섬을 확인한 뒤** `/usr/local/lib/docker/cli-plugins/docker-compose`(0755)에 둔다
  - 설치한 판: `v5.7.2`(그때 최신 v5.8.1은 나온 지 이틀이라 바로 앞 판의 마지막 패치를 골랐다), 파일 `docker-compose-linux-x86_64`
  - SHA-256 `e14235d9c622c5bd57eb8adeed4a0f7308c7f3862e6812dd843f6fe27f1307cc`(GitHub 릴리스 API의 digest와 공식 `.sha256` 파일이 같은 값). 판을 바꾸면 이 두 줄을 같이 고친다
- [ ] 앱이 `127.0.0.1:<포트>`에만 묶여 있다(바깥 IP로 묶지 않는다). 첫 앱 주소는 `homestamp.env`의 `APP_UPSTREAM`

## 1. 설치 (인증서 없음 → HTTP 전용)

```sh
sudo mkdir -p /opt/homestamp /etc/letsencrypt /var/lib/letsencrypt /var/www/certbot /srv/homestamp/front
sudo cp -R <저장소>/infra/nginx /opt/homestamp/nginx
cd /opt/homestamp/nginx
sudo cp homestamp.env.example homestamp.env      # DOMAIN·PHOTOS_BUCKET 확인, HSTS_MAX_AGE는 비워 둔다
sudo ./render.sh homestamp.env                   # rendered mode=http 가 나와야 한다
sudo docker compose --env-file images.env up -d
sudo docker exec homestamp-nginx nginx -t
curl -sI http://homestamp.cloud/ | head -1        # 503 (HTTPS 준비 중)
```

인증서가 없을 때는 ACME 확인 파일만 내주고 나머지는 503이다. 우리 도메인이 아닌 Host(IP로 직접 등)는 응답 없이 끊는다.

## 2. 첫 인증서 받기

먼저 **시험 서버로 연습**한다(Let's Encrypt 발급 횟수 제한에 걸리지 않게). 이메일은 선택이다(Let's Encrypt는 2025-06-04에 만료 안내 메일을 끝냈다. 만료 확인은 5단계).
```sh
cd /opt/homestamp/nginx && source images.env
sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/lib/letsencrypt:/var/lib/letsencrypt \
  -v /var/www/certbot:/var/www/certbot "$CERTBOT_IMAGE" certonly --webroot -w /var/www/certbot \
  -d homestamp.cloud --agree-tos --register-unsafely-without-email --non-interactive --dry-run
```
연습이 성공하면 같은 명령에서 `--dry-run`만 빼고 실제로 받는다. 받은 뒤:
```sh
sudo ./render.sh homestamp.env                   # rendered mode=https
sudo docker exec homestamp-nginx nginx -t && sudo docker exec homestamp-nginx nginx -s reload
```

## 3. HTTPS 확인

```sh
curl -sI http://homestamp.cloud/x | grep -iE '^(HTTP|location)'        # 301 → https://homestamp.cloud/x
curl -sI https://homestamp.cloud/ | grep -iE '^(HTTP|x-content-type|referrer|content-security)'   # 화면 배포 전에는 500(아래)
echo | openssl s_client -connect homestamp.cloud:443 -servername homestamp.cloud 2>/dev/null \
  | openssl x509 -noout -subject -issuer -enddate                       # CN·발급자(Let's Encrypt)·만료일
curl -sS -o /dev/null -w '%{http_code}\n' --tlsv1.2 --tls-max 1.2 https://homestamp.cloud/   # 기준: 1.2만으로 연결 성공(200)
curl -sS -o /dev/null --tlsv1.1 --tls-max 1.1 https://homestamp.cloud/; echo "rc=$?"     # 1.1만: 서버가 거절하면 rc=35, 'alert protocol version'
curl -s -o /dev/null -w '%{http_code}\n' https://homestamp.cloud/actuator/health      # 404
```
- `https://homestamp.cloud/`가 500인 것은 **최초 구축 중 화면을 아직 한 번도 배포하지 않았을 때만** 예상되는 상태다(`/srv/homestamp/front/current`가 없음). 화면 첫 배포(배포-화면.md) 뒤에는 200이어야 하고, 그 뒤의 500은 장애다
- TLS 1.1 판단: `--tlsv1.1`은 최소, `--tls-max 1.1`은 최대 판이라 둘을 함께 주면 1.1만 시도한다. 같은 명령을 1.2로 바꾼 기준 연결이 성공해야 비교가 된다
  - 서버의 거절: 1.2는 성공하고, 1.1은 rc=35에 `alert protocol version`(서버가 보낸 경고)
  - 노트북 쪽 실패(판단 불가): `no protocols available`·`unsupported protocol` 등 연결 전에 끝난 오류. 노트북의 TLS 라이브러리가 1.1을 막은 것이라 서버를 보지 못했다. 다른 클라이언트로 다시 본다. 예: OpenSSL 3 이후의 `openssl s_client -tls1_1`은 이렇게 멈춰 `alert`가 나오지 않는다
  - 2026-12-01 확인(macOS curl 8.7·LibreSSL 3.3): 1.2 → 200, 1.1 → rc=35 `alert protocol version`. 같은 노트북의 OpenSSL 4.1 `s_client -tls1_1`은 `no protocols available`
- 외부 검사: SSL Labs 같은 공개 검사기로 체인·프로토콜을 한 번 확인한다(결과 등급만 대장에)

## 4. 자동 갱신 켜기

```sh
sudo cp systemd/homestamp-certbot-renew.service systemd/homestamp-certbot-renew.timer /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now homestamp-certbot-renew.timer
systemctl list-timers homestamp-certbot-renew.timer
sudo /opt/homestamp/nginx/renew.sh /opt/homestamp/nginx/homestamp.env   # 지금은 "바뀐 인증서 없음"
```
- 타이머는 매일 03:00 UTC(12:00 KST, 자동 일정으로 켜진 시간)에 돌고, 서버가 꺼져 놓치면 켜질 때 따라잡는다(`Persistent=true`). 갱신할지는 certbot이 만료일을 보고 정한다. Let's Encrypt는 인증서 수명을 줄인다(기본이 2027-02-10부터 64일, 2028-02-16부터 45일, Let's Encrypt 공지 "Decreasing Certificate Lifetimes to 45 Days"). 매일 도는 타이머는 그대로 쓰되, 그 전에 certbot을 올리며 갱신 시점을 다시 확인한다. 인증서가 바뀌었을 때만 `nginx -t` 뒤 reload한다
- 갱신 경로 연습: `certonly` 대신 `renew --dry-run --no-random-sleep-on-renew`(2단계 명령과 같은 볼륨). 터미널 없이(`docker run`에 `-t` 없음) 돌면 certbot이 갱신 전에 최대 몇 분을 일부러 쉬므로, 손으로 연습할 때는 이 옵션을 붙인다. 타이머(`renew.sh`)에는 붙이지 않는다

## 5. 만료 확인

- 주 1회(또는 배포 전): 3단계의 `openssl ... -enddate`. 남은 날이 20일보다 적으면 갱신이 실패하고 있는 것이다 → 6단계
- `sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt "$CERTBOT_IMAGE" certificates`로 만료일과 경로를 본다
- 만료 감시를 모니터링(Grafana 알림)에 넣는 것은 배포 후 개선

## 6. 갱신 실패와 장애 복구

| 증상 | 확인 | 조치 |
|---|---|---|
| 타이머 실패 | `systemctl status homestamp-certbot-renew.service`, `journalctl -u homestamp-certbot-renew.service -n 50` | 아래 원인 확인 뒤 `renew.sh` 다시 실행 |
| ACME 확인 실패(404·timeout) | `curl http://homestamp.cloud/.well-known/acme-challenge/x`가 nginx의 404인지, DNS가 EIP인지, 보안 그룹 80 | DNS·보안 그룹 바로잡기. nginx가 http 모드인지 https 모드인지와 상관없이 80의 이 경로는 열려 있다 |
| 발급 횟수 제한 | certbot 오류 문장 | 연습은 `--dry-run`으로만. 제한이 풀릴 때까지 기다린다 |
| reload 뒤 nginx가 안 뜸 | `docker logs homestamp-nginx`, `docker exec homestamp-nginx nginx -t` | 설정 오류면 저장소의 이전 판으로 `render.sh` 다시. 인증서 파일 문제면 `certbot certificates` |
| 인증서가 만료됨 | 3단계 만료일 | `renew.sh`를 손으로 실행(만료된 인증서도 갱신된다). 그동안 HTTPS 접속이 경고로 막힌다 |
| EC2가 오래 꺼져 있었음 | 켜진 뒤 `list-timers`의 마지막 실행 | `Persistent=true`가 켜질 때 따라잡는다. 꺼진 동안 만료되면 켜진 직후 위 "만료됨"과 같다 |

nginx가 죽어도 앱 컨테이너는 그대로다. `docker compose --env-file images.env up -d`로 다시 띄운다(`restart: unless-stopped`라 EC2가 켜질 때도 자동으로 뜬다).

## 7. 블루/그린과의 연결

배포 스크립트(아직 없음, 04 9장)의 마지막 단계만 이 폴더를 쓴다.
```
1. --migrate         0이 아니면 멈춤(새 앱으로 바꾸지 않음)
2. --apply-grants    0이 아니면 멈춤
3. green 시작        127.0.0.1:<green 앱 포트>, 관리 포트 9092
4. 헬스 체크         관리 포트의 /actuator/health, 120초
5. 전환              /opt/homestamp/nginx/switch-upstream.sh 127.0.0.1:<green 앱 포트>
6. blue 종료
```
- `switch-upstream.sh`는 주소 모양을 검사하고 `nginx -t`가 통과할 때만 reload한다. reload 신호 뒤 이전 작업 프로세스가 모두 끝나야(처리 중 요청을 마침, `worker_shutdown_timeout 30s`, 기다림 `RELOAD_WAIT` 45초) 0으로 끝난다. 검사·reload가 실패하거나 기다림을 넘기면 이전 주소로 되돌리고 0이 아닌 값으로 끝난다 → 배포 스크립트는 새 앱을 멈추고 남긴 채 이전 앱을 그대로 둔다. 기다림을 넘겨 되돌린 경우에는 되돌린 reload가 끝나기를 기다리지 않으므로, 새 주소를 쥔 작업 프로세스가 최대 30초 더 새 앱으로 보낼 수 있고 새 앱이 멈춘 뒤의 그 요청은 503(`@api_unavailable`)이 된다(받아들인 위험)
- `worker_shutdown_timeout 30s`: reload(전환·인증서 갱신) 때 30초를 넘게 처리 중인 요청은 끊긴다. 앱 응답 기다림 `proxy_read_timeout 60s`보다 짧다. 지금 API에는 30초를 넘는 요청과 오래 열어 두는 연결(SSE·WebSocket)이 없다. 생기면 이 값을 다시 정한다
- 전환 뒤 확인 헤더: `/api/`에 127.0.0.1에서 온 요청에만 `X-Homestamp-Upstream`(실제로 답한 앱 주소)을 붙인다. 앱이 보낸 같은 이름은 지우고, 밖의 요청에는 보내지 않는다(#205 `deploy.sh`가 새 슬롯이 답했는지 본다)
- 1~4 중 하나라도 실패하면 5를 부르지 않는다. **앞 단계에서 적용된 DB 변경(Migration)은 되돌리지 않는다**(스키마는 이전 앱과도 맞게, 04 8장)
- 앱 포트는 blue `127.0.0.1:8081`·green `127.0.0.1:8082`다(관리 포트 9091·9092와 짝, decisions 2026-11-25). 확정(#205)
- `switch-upstream.sh` 계약: 인자 `<host:port>` 하나(`--write-only`는 첫 설치용), 종료 0 성공·1 검사나 reload 실패(이전 주소로 되돌림, 처음이라 이전 파일이 없으면 되돌릴 것 없이 1)·2 주소 형식 오류(파일을 바꾸지 않음, 인자가 없으면 1). 지금 앱은 `run/upstream/upstream.conf`의 `server` 줄로 판단한다. 헬스는 다시 보지 않는다
- 화면(React)은 `deploy-front.sh`(`docs/runbooks/배포-화면.md`)가 `/srv/homestamp/front`에 설치하고 `current` 링크만 바꾼다. nginx reload는 하지 않는다(`open_file_cache`를 쓰지 않아 다음 요청부터 새 판). 자리:
  - `root /srv/homestamp/front/current`: `index.html`(`no-cache`)·SPA·해시 없는 공개 파일
  - `location /assets/` → 공용 `/srv/homestamp/front/assets/`(모든 릴리스가 같이 쓰는 해시 이름 파일. 200·304만 긴 캐시이고 없으면 404에 `no-store`: immutable 404가 남지 않게. 보안 헤더는 location마다 snippet을 넣어 그대로). 릴리스 폴더 안의 `assets`는 보지 않는다. 그래서 배포 뒤에도 이전 판을 연 브라우저가 옛 JS·CSS를 받는다
  - `location = /version.json` → `current/version.json`, `Cache-Control: no-store` 하나(없으면 404). 배포 확인이 지금 나가는 커밋을 이것으로 본다
  - `/api/`·블루/그린 전환은 그대로
- 요청 제한(04 3-2 `limit_req`: 로그인·인증 문자·링크 조회)은 이 PR에 넣지 않았다. 경로와 기준을 정하는 후속 작업으로 둔다. 로그인·인증 문자의 횟수 제한은 앱이 따로 한다(`RATE_LIMITED`·`DAILY_LIMIT`). 링크 조회의 IP 제한이 비어 있다

## 8. HSTS 켜기 (HTTPS가 잘 도는 것을 확인한 뒤)

처음부터 켜지 않는다. 인증서 갱신이 한 번 이상 성공하고 HTTPS 접속에 문제가 없을 때:
1. `homestamp.env`의 `HSTS_MAX_AGE=300`(5분) → `render.sh` → `nginx -t` → reload → 며칠 확인
2. 문제가 없으면 `HSTS_MAX_AGE=31536000`(1년). `includeSubDomains`·`preload`는 쓰지 않는다(다른 하위 도메인이 생길 수 있고 되돌리기 어렵다)
- 끄려면 값을 비우고 render·reload. 이미 받은 브라우저는 max-age 동안 기억한다

## 9. 개인 계정으로 옮길 때

- 같은 파일을 그대로 쓴다. `homestamp.env`의 `DOMAIN`·`PHOTOS_BUCKET`만 바꾼다(`render.sh`가 형식을 검사)
- 새 도메인의 A 레코드를 새 EIP로 → 1~4단계를 처음부터. **인증서와 키는 옮기지 않고 새로 받는다**
- 교육 계정의 `/etc/letsencrypt`는 정리할 때 EC2와 함께 지운다

## 10. 요청 제한 켜기 (IP별 `limit_req`, 시험 운전부터)

IP별 요청 제한(04 3-2)은 여섯 경로만 정확히 같은 주소로 잡는다: `/api/auth/login`, `/api/auth/phone-verifications`(인증 문자 보내기), `/api/me/password`, `/api/auth/reset-password`, `/api/public/links/view`, `/api/public/links/stop`(열람과 따로 셈). 탈퇴는 잡지 않는다(04 3-2). 수치(`nginx.conf`의 `rate`, 템플릿의 `burst`)는 **팀 합의 전 초기 후보**다. 바꾸면 이 런북과 04 3-2를 같이 고친다.

**지금 운영의 `homestamp.env`에는 `LIMIT_REQ_DRY_RUN`이 없다.** 새 `render.sh`는 이 값이 없거나 `on`·`off`가 아니면 아무것도 쓰지 않고 2로 끝난다(모르게 바로 막기 시작하지 않게). 그래서 **값 추가 → 파일 교체 → render** 순서를 지킨다. 이전 `render.sh`는 모르는 키를 읽지 않으므로 값을 먼저 넣어도 지금 설정에는 영향이 없다.

```sh
cd /opt/homestamp/nginx
sudo cp -a /opt/homestamp/nginx /opt/homestamp/nginx.bak-<날짜>     # 되돌릴 판(run/ 포함)
echo 'LIMIT_REQ_DRY_RUN=on' | sudo tee -a homestamp.env              # 1. 값 먼저(on = 시험 운전)
sudo cp -R <저장소>/infra/nginx/. /opt/homestamp/nginx/               # 2. 파일 교체(homestamp.env·run/은 저장소에 없어 그대로)
sudo docker exec homestamp-nginx grep limit_req_zone /etc/nginx/nginx.conf | diff - <(grep limit_req_zone <저장소>/infra/nginx/nginx.conf) && echo same   # 6구역 줄이 승인 파일과 같아야 한다(아래 "nginx.conf 먼저")
sudo ./render.sh homestamp.env                                         # 3. ... limit_req_dry_run=on 이 나와야 한다
sudo docker exec homestamp-nginx nginx -t && sudo docker exec homestamp-nginx nginx -s reload
curl -s -o /dev/null -w '%{http_code}\n' https://homestamp.cloud/api/   # 배포 전환 뒤 확인과 같은 경로, 앱이 답하는 401(nginx의 404·503·429가 아님)
```

- **nginx.conf 먼저**: 컨테이너는 `nginx.conf`를 파일 하나로 묶고(`compose.yaml`) 나머지는 `run/`에서 읽는다. 새 `nginx.conf` + 이전 `run/`은 `nginx -t`가 통과하고(영역만 정의, 제한 없음), **이전 `nginx.conf` + 새 `run/`은 실패한다**(없는 영역을 부름). 그래서 파일을 먼저 바꾸고 render한다. `nginx.conf`는 `cp`로 덮어쓴다(`mv`로 바꾸면 파일 하나 묶기가 이전 파일을 계속 본다). 위 비교가 같지 않으면 render하지 않는다. 개수만 보지 않는다: 2026-12-01 운영에서 이 줄의 옛 기준 "4"(구역 4개 때)로 멈춘 적이 있다. 지금 구역은 로그인·인증 문자·비밀번호 변경·비밀번호 재설정·링크 열람·링크 멈춤 6개다
- **실패해도 서비스는 그대로**: `render.sh`가 실패하면(값 없음·형식 오류) `run/`은 바뀌지 않는다. `nginx -t`가 실패하면 reload하지 않으므로 돌고 있는 nginx는 이전 설정 그대로다. 둘 중 하나라도 실패하면 거기서 멈추고 원인을 고친다. 이때 컨테이너를 다시 띄우지 않는다(다시 띄우면 지금 파일로 뜬다)
- **시험 운전(`on`) 동안**: 막지 않고 넘은 요청만 nginx 오류 로그에 남는다. `sudo docker logs homestamp-nginx 2>&1 | grep 'limiting requests, dry run'`으로 영역(`zone="homestamp_login"` 등)별로 세어 보고, 정상 사용자(같은 공유기·통신사 NAT 뒤 여러 사람)가 걸리는지 본다. 기간과 확인 결과는 대장에 적는다
- **막기(`off`)**: 팀이 수치를 정한 뒤 `homestamp.env`의 값을 `off`로 → `render.sh` → `nginx -t` → reload. 넘은 요청은 앱에 닿지 않고 429 Problem Details(`code: RATE_LIMITED`)와 `Retry-After`(초, 60 ÷ 분당 수)를 받는다. `Retry-After`는 "그쯤 한 자리가 빈다"는 뜻이지 다음 요청의 성공을 보장하지 않는다. 앱이 직접 낸 429는 그대로 지나간다
- **운영 문자 시범(`solapi` `team-only`) 전에는 반드시 `off`**: 범위 밖 인증 문자 거절은 인증 행을 만들지 않아 앱의 번호별 한도가 세지 않으므로, 인증 문자 구역(`homestamp_verify_send`)이 허용 목록을 짐작하는 시도 횟수를 제한하는 유일한 장치다(#635 A 답). 시험 운전(`on`)은 로그만 남기고 막지 않는다. 값은 여섯 구역에 함께 걸리므로 `off`로 바꾸면 모두 실제로 막는다. 바꾼 뒤 같은 IP에서 인증 문자 보내기를 4번 이어서 보내 4번째가 429와 `Retry-After: 12`인지 확인하고 대장에 적은 뒤에 `solapi`를 켠다(런북 배포-블루그린 "실환경 첫 배포 전" 11번)
- **되돌리기**: 막는 것만 멈추려면 `on`으로 바꾸고 render·`nginx -t`·reload. 제한 자체를 빼려면 백업 폴더의 `run/`을 먼저 되돌리고(`render.sh`로 다시 만들지 않는다) 그다음 `nginx.conf`를 되돌린 뒤 `nginx -t`·reload(순서를 거꾸로 하면 위 실패 조합이 된다)
- **세는 값의 수명**: reload·블루/그린 전환(`switch-upstream.sh`)에는 이어지고, nginx 컨테이너를 다시 띄우면 비워진다. 키는 실제 접속 주소(`$binary_remote_addr`)다. `X-Forwarded-For` 같은 헤더로 바꿀 수 없다
- 인증서 갱신(`renew.sh`)은 `render.sh`를 부르지 않으므로 이 값과 상관없다. 배포 헬스 확인은 슬롯 포트의 `/actuator/health`, 전환 뒤 확인은 `GET /api/`라 제한 경로가 아니다

## 시험 (로컬, AWS 없음)

```sh
mkdir -p /tmp/hs-nginx-work && infra/nginx/test/local-test.sh /tmp/hs-nginx-work   # 빈 폴더를 준다
```
운영과 같은 nginx 이미지·설정·컨테이너 보안 옵션으로, 시험용 자체 CA 인증서를 써서 확인한다(107개, API 점검 6개 포함: 앱이 없는 주소로 바꾸면 `/api/` 전체가 503 problem+json(502 아님)·화면 200·127.0.0.1 요청에만 점검 주소 헤더): HTTP 전용 모드·ACME·모르는 Host 끊기, HTTPS 체인·이름·TLS 1.2/1.3·1.1 거절·모르는 SNI 거절, 화면·SPA·캐시·공용 `/assets/`(릴리스 안 assets 404)·`/version.json`(`no-store`, 없으면 404)·reload 없는 `current` 전환, Actuator·점 파일 막기, 보안 헤더·HSTS 기본 꺼짐·`/api/`에서 앱 헤더 중복 없음(가짜 앱이 Spring Security 기본 헤더를 낸다)·503에도 보안 헤더, API 경로·가짜 X-Forwarded-* 덮어쓰기·413, 블루/그린 전환·실패 시 유지, 앱 꺼짐 503. 요청 제한(10장): 여섯 경로의 통과 수(재설정은 비밀번호 변경과, 그만 받기는 링크 조회와 따로, 탈퇴는 세지 않음)와 429 Problem Details·`Retry-After`·헤더, 제한된 요청이 앱에 닿지 않음, `//`·`%XX`·GET 변형도 같이 셈, 가짜 전달 헤더로 못 풂, 다른 IP는 따로, 제한 밖 API·앱이 낸 429는 그대로, reload·전환에 이어지고 재시작에 비워짐, 시험 운전은 막지 않고 로그만, 값이 없거나 틀리면 render 실패. 실제 Let's Encrypt·DNS·EC2·systemd는 시험하지 않는다.
