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

## 3. 보기
```sh
aws ssm start-session --target <monitoring_instance_id> --document-name AWS-StartPortForwardingSession \
  --parameters portNumber=3000,localPortNumber=3000   # 브라우저 http://localhost:3000 (Prometheus는 9090)
```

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

## 6. 정리
`terraform destroy`에 같은 7개 target을 줘요(별도 승인). 데이터 EBS도 함께 지워지니 남길 지표는 먼저 내보내요.
