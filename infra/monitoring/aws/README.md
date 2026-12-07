# 모니터링 EC2 (`homestamp-monitoring`, 04 11장)

운영 앱과 성능 시험 앱의 지표를 모으는 t3.micro 1대예요(과정 승인 2026-11-14, "t3.micro에서 잘 도는지 충분히 시험"). 자원은 `infra/terraform/monitoring.tf`, 서버 안 구성은 이 폴더예요.

| 무엇 | 어떻게 |
|---|---|
| 서버 | t3.micro, 공개 서브넷 a, 보안 그룹 `homestamp-monitoring-sg`(들어오는 규칙 없음, 나가는 것은 443·80·앱 9091~9092) |
| 바깥 접근 | 없음. Grafana·Prometheus는 서버의 127.0.0.1에만 열고 **SSM 포트 포워딩**으로만 봐요 |
| 공인 IP | 자동 공인 IPv4(이미지·패키지·SSM으로 나가는 길. NAT 없음). 들어오는 규칙이 없어 바깥에서는 닿지 않아요 |
| 역할 | SSM 관리형 + SSM 세션 기록 쓰기. 파라미터는 `/homestamp/prod/monitoring` 밖 읽기 거부, Secrets Manager 거부 |
| 데이터 | 별도 EBS 10GB(`/data`). Prometheus 15일·6GB까지, Grafana 설정. 서버를 다시 만들어도 남아요 |
| 메모리 상한 | prometheus 450m, grafana 300m, node-exporter 64m, 스왑 2GB |
| 환경 구분 | 이름표 `env`: `prod`(운영 앱 9091·9092), `perf`(성능 시험 EC2), `monitoring`(이 서버). 대시보드 `HomeStamp (AWS, env별)`에서 env를 고르면 그 환경만 더해요 |

## 1. 만들기 (사람 승인 2번)
운영 state에는 적용을 미룬 변경(#781 ops 버킷 정책, #786 감사 확인 역할)이 함께 걸려 있어요. **모니터링 자원만 target으로** plan·apply해요.
```sh
cd infra/terraform
export AWS_PROFILE=homestamp; unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN
T=(); for r in aws_iam_role.monitoring aws_iam_role_policy.monitoring aws_iam_role_policy_attachment.monitoring_ssm_core \
  aws_iam_instance_profile.monitoring aws_instance.monitoring aws_ebs_volume.monitoring_data aws_volume_attachment.monitoring_data; do T+=("-target=$r"); done
terraform plan -input=false "${T[@]}" -out=monitoring.tfplan   # 승인 1: 7 to add, 0 change, 0 destroy
terraform apply -input=false monitoring.tfplan                  # 승인 2
```

## 2. 서버 안 구성 (SSM 세션)
1. 이 폴더를 서버로 옮겨요(저장소 내려받기 또는 세션에서 파일 붙여 넣기). 비밀값은 없어요
2. `sudo WEB_IP=<앱 EC2 사설 IP> bash up.sh` (성능 시험 EC2가 생기면 `PERF_IP=<사설 IP>`를 더해 다시)
3. Grafana 관리자 비밀번호는 서버의 `/data/conf/grafana-admin`(root만 읽음)에 처음 한 번 만들어져요. 화면·채팅·저장소에 옮기지 않아요
4. Grafana 비밀 키(`/data/conf/grafana-secret-key`)도 처음 한 번만 만들어지고, 다시 실행해도 바뀌지 않아요. **이미 기본 키로 떠 있던 `/data/grafana`에 처음 적용할 때**(이 판 이전 `up.sh`로 띄운 서버)는 실행 뒤 아래를 확인해요. 로컬에서 같은 순서(기본 키로 띄움 → 새 키 + 연락처 → 재시작)로 오류 0건과 연락처 복호화를 확인했지만(Grafana 12.1.0), 실제 볼륨에서도 봐요
   ```sh
   sudo docker logs grafana 2>&1 | grep -ciE 'decrypt|cipher'        # 0
   # 관리자 비밀번호는 명령 인자(프로세스 목록)에 두지 않고 curl 설정으로 표준 입력에 넘긴다
   sudo sh -c 'printf "user = \"admin:%s\"\n" "$(cat /data/conf/grafana-admin)" | curl -s -K - http://127.0.0.1:3000/api/datasources/uid/prometheus/health' # "OK"
   ```
   0이 아니면 키 파일을 지우거나 바꾸지 말고 멈춰요(바꿀수록 풀 수 없는 값이 늘어요). 데이터 소스에는 비밀값이 없어서 다시 만들 것은 provisioning 파일뿐이에요

## 3. 보기 (팀원 누구나, 계정 추가 없음)
팀원은 DB 읽기 때 쓰는 `homestamp-ops-read` 프로필(`docs/runbooks/운영-DB-읽기-접속.md` 1단계, 세션 이름 = GitHub ID) 그대로 써요. 이 역할은 `Project=homestamp` 태그가 붙은 우리 EC2에 포트 포워딩만 할 수 있고 셸은 못 열어요.
```sh
aws ssm start-session --profile homestamp-ops-read --target <monitoring_instance_id> --document-name AWS-StartPortForwardingSession \
  --parameters portNumber=3000,localPortNumber=3000   # 브라우저 http://localhost:3000 (Prometheus는 portNumber=9090)
```
- 로그인 없이 **보기 전용(Viewer)**으로 열려요. 대시보드·패널 시간 범위는 바꿀 수 있지만 저장·규칙 수정·묵음은 못 해요
- 고치기(묵음 걸기 포함)는 관리자 로그인만: 비밀번호는 서버의 `/data/conf/grafana-admin`(root만 읽음), 운영 담당이 관리 셸에서만 봐요
- 서버가 꺼져 있으면(과정 자동 일정 밖) 세션이 열리지 않아요

## 3-1. AWS 부하 시험은 한 사람이, 보기는 다 같이
- 환경이 하나(웹 EC2·RDS 1대씩)라 동시에 두 시험을 돌리면 서로의 결과가 섞여요. 시험 설정(SSM 시험 값·가짜 업체)과 시드(앱 EC2 안)는 관리 권한이 필요하고 실행마다 승인을 받아요(`infra/load/README.md` "기존 AWS 부하 시험")
- 그래서 회차는 운영 담당 한 사람이 열고, 팀원은 시나리오·조건을 요청하고, 시험 중에는 각자 위 3장으로 같은 대시보드를 봐요. 결과는 회차 기록에 남겨요
- 개발 중 각자 하는 부하 시험은 로컬(`infra/load`의 로컬 스크립트 + `infra/monitoring/local`)로 해요

## 4. t3.micro 확인 (부하 시험 중에도 같이 적어요)
- 수집: Prometheus `targets`의 `up`, `scrape_duration_seconds`, `prometheus_tsdb_head_series`
- 서버: node-exporter CPU·메모리·스왑·디스크(`/data` 사용량과 하루 증가량), `docker stats`, `docker events --filter event=oom`
- CPU 크레딧: CloudWatch `CPUCreditBalance`(팀 키로 `aws cloudwatch get-metric-statistics`). 이 역할에는 CloudWatch 권한을 주지 않았어요
- 재시작: `sudo reboot` 뒤 세 컨테이너가 다시 뜨고 이전 지표가 남는지
- small로 키우는 기준(04 11장 제안값): 메모리 80% 이상이 이어지거나 강제 종료. 그 전에 수집 간격·보관 기간·시계열 수부터 줄여요. 키우기는 따로 정해요

## 5. 운영 수집 켜기 (별도 PR·운영 배포 뒤)
운영 앱의 관리 포트 9091(prod 프로필, health·prometheus만)과 `deploy.sh`의 `METRICS_ADDRESS`(앱 EC2 사설 IP, blue 9091·green 9092로 내보냄)는 지표 수집 PR에서 더해요. 그 이미지가 배포되고 앱 EC2의 배포 설정에 `METRICS_ADDRESS`를 넣기 전까지 운영 `env=prod`는 `up=0`이에요.
- 꺼진 슬롯은 늘 `up=0`이에요(`color` 이름표로 구분, 04 11장)
- 배포 전환 중 두 슬롯이 잠깐 함께 떠요. 카운터는 슬롯별로 세어 더해도 맞고, DB 전체를 세는 값(아웃박스 대기·밀린 뒷일)은 대시보드가 `max`로 봐요

## 5-1. Slack 알림 (Grafana Alerting, 별도 Alertmanager 없음)
`alerting/`의 파일을 `up.sh`가 `provisioning/alerting/`에 놓아요.
| 무엇 | 내용 |
|---|---|
| 규칙 | ⓪ 앱 전체 꺼짐: `sum(up{job="homestamp-app",env="prod"}) < 1`이 2분(꺼진 한쪽 슬롯은 정상, 수집 대상이 아예 없으면 No Data도 꺼짐으로 봄) ⑤ 문자 하루 전체 한도 닿음: 5분 증가 > 0(없으면 정상) ⑥ 문자 결과 조회 밀림: `max(homestamp_delivery_poll_overdue)` > 0이 10분 ⑦ 결과 조회 실패: `homestamp_delivery_poll_failed_total`(`step`=begin·query·record, 0으로 미리 등록) 15분 증가 > 0 ⑧ 문자 운영 원인 실패: `homestamp_sms_delivery_operational_failed_total`(`cause`=operational·suspected, 결과 조회에서 받은 실패만. 발송 포기는 아웃박스 결과 지표에만 남음) 15분 증가 > 0 또는 15분 안에 새로 생김 ⑨ 묶음 ID 찾기 이상: `homestamp_sms_lookup_total{result!="found"}`(none·multiple·incomplete) 같은 방식. ⑥~⑨는 warning이고 No Data는 정상(앱이 다 꺼진 것은 ⓪, ⑧·⑨는 처음 생길 때까지 시계열이 없음), 읽지 못하면 다른 규칙처럼 `DatasourceError`(#370 Q10) |
| ⑥~⑨가 못 보는 것 | ⑥은 앱이 DB를 못 읽으면 NaN이라 울리지 않고, 앱이 떠 있는 채 이 지표 하나만 빠져도 No Data라 울리지 않아요. 두 경우 모두 앱은 떠 있어 ⓪도 울리지 않아요. 그래서 사람 점검(사람 읽기 역할 SQL로 `SENT` 1시간 넘은 수·전달 확인 기한 24시간·1시간 안 `SENT` 수, 앱 로그의 결과 조회 WARN·ERROR, 업체 콘솔 전달 수와 `DELIVERED`·`VIEWED` 수 대조)을 미확정 통지가 있으면 하루 두 번, 집중 시험 중 30분마다 해요. 업체가 정상으로 답하면서 결과를 주지 않는 누락은 어느 지표에도 보이지 않아요. ⑧·⑨는 같은 슬롯을 15분 안에 다시 띄운 뒤의 첫 실패를 놓칠 수 있어요. 이 빈칸은 런북 배포-블루그린 "밀림 확인"의 사람 점검(SQL·앱 WARN·업체 콘솔 대조)으로 메워요. 전체 보류는 이미 보낸 문자의 3일 전달 확인 기한을 멈추지 않아요 |
| ⑥~⑨만 되돌리기 | 파일에서 규칙을 빼도 Grafana에 남아요. 이전 폴더로 `up.sh`를 다시 실행한 뒤 `printf 'apiVersion: 1\ndeleteRules:\n' > f; for u in hs-delivery-poll-overdue hs-delivery-poll-failed hs-sms-operational-failed hs-sms-lookup-abnormal; do printf '  - orgId: 1\n    uid: %s\n' $u >> f; done`로 만든 파일을 `/data/conf/grafana/provisioning/alerting/`에 두고 `docker restart grafana`(다음 `up.sh`가 그 파일을 지워요). `APP_ALERTS=off`는 ⓪·⑤까지 모두 멈추니 이 용도로 쓰지 않아요 |
| 아직 없는 규칙 | ① 아웃박스 적체 ② 사진 거절 급증 ③ 5xx 비율 ④ 디스크: 04 11장 "기준값은 부하 테스트 뒤 정한다". 기준선 측정 뒤 값과 함께 더해요 |
| 언제 평가 | 앱 규칙은 `APP_ALERTS=on`일 때만(운영 수집 `METRICS_ADDRESS`를 켠 뒤). 그 전에는 prod가 늘 `up=0`이라 멈춰 둬요 |
| 세 가지 구분 | 앱 슬롯이 다 꺼짐 → ⓪(값 0) / 수집 대상이 아예 없음(설정 고장) → `DatasourceNoData` / Prometheus를 읽지 못함 → `DatasourceError`. 로컬에서 셋 다 확인했고, 한 슬롯만 떠 있을 때(`sum=1`)는 알리지 않아요 |
| `up`의 뜻 | Prometheus가 VPC 안에서 앱 관리 포트(9091·9092)를 읽었다는 뜻이에요. nginx·TLS·공개 주소 `https://homestamp.cloud`가 열리는지는 보지 않아요(06 SLO-1 "외부 접근 실패"는 따로). 모니터링 EC2 자체가 꺼지면 아무 알림도 오지 않아요 |
| 묵음·반복 | 같은 규칙은 한 묶음, 4시간마다 다시. 개발 중에는 자동 일정 밖(`Asia/Seoul` 기준 평일 10:00~19:00 밖, 주말 전체)만 묵음이에요(06 SLO "개발 중"). `[시험]` 규칙에는 적용하지 않아요 |
| 부하 시험 묵음 | **예상되는 알림만**, 그 알림 이름(`alertname`)으로, **끝나는 시각을 정해** Grafana의 Silences에서 걸어요(끝나면 저절로 풀림). ⓪·`DatasourceError`·`DatasourceNoData`는 묵음으로 두지 않아요(시험 중 실제 꺼짐도 알아야 함). 시험이 일찍 끝나면 그 묵음을 바로 끝내고(Expire) 회차 기록에 시작·끝·이름을 적어요 |
| 받는 곳 | 운영 담당(D)의 Slack DM. 과정 워크스페이스에서 팀 채널은 다른 워크스페이스 소유라 웹훅을 붙일 수 없고 팀이 채널을 만들 수 없어서(2026-12-04). 팀원은 3장의 보기 전용 대시보드로 같은 상태를 봐요. 팀 채널이 생기면 새 웹훅으로 SSM 값만 바꿔요 |
| 웹훅 | SSM `/homestamp/prod/monitoring/slack-webhook`(SecureString, 기본 `aws/ssm` 키). 이 서버 역할이 읽을 수 있는 유일한 경로라 새 IAM이 필요 없어요. 값은 사람이 콘솔이나 프롬프트로 넣고 화면·채팅·저장소에 적지 않아요. 서버에서는 root·grafana만 읽는 파일로만 두고, Grafana DB에는 `/data/conf/grafana-secret-key`로 암호화돼요 |
| 웹훅 바꾸기·끄기 | 값을 바꾸려면 SSM 값을 바꾸고 `up.sh`를 다시 실행해요(같은 연락처가 새 값으로). 끄려면 SSM 파라미터를 지우고 다시 실행하면 정책을 기본으로 돌리고 연락처를 지워요. SSM을 읽다가 그 밖의 오류(권한·KMS·네트워크·형식)가 나면 **아무것도 바꾸지 않고 멈춰요**(일시 오류로 알림이 끊기지 않게). 파일로 만든 연락처는 Grafana 화면에서 하나만 고치거나 지울 수 없어요(정책이 가리키면 409). 급할 때는 관리자가 알림 설정 전체 초기화로 지울 수 있지만 다음 `up.sh` 실행 때 다시 생기므로 SSM도 함께 지워요 |
| 프로젝트 끝 | ① Slack에서 웹훅을 폐기(앱 설정에서 삭제, 값이 남아도 쓸 수 없게) ② SSM 파라미터 삭제 ③ 서버가 남아 있으면 `up.sh` 다시 실행(연락처 삭제) ④ 서버를 지우면 `/data`의 Grafana DB(암호화된 웹훅)도 데이터 EBS와 함께 지워져요(04 13-5 체크리스트) |
| 시험 | `ALERT_TEST=1`로 다시 실행하면 서비스와 무관한 `[시험]` 규칙이 10분마다 5분 FIRING·5분 RESOLVED. 끝나면 `ALERT_TEST` 없이 다시 실행(규칙이 지워져요) |

## 6. 정리
`terraform destroy`에 같은 7개 target을 줘요(별도 승인). 데이터 EBS도 함께 지워지니 남길 지표는 먼저 내보내요.
