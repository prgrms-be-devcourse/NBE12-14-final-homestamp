# ADR-18 인프라·배포·운영 접근

- 상태: 채택 (중간에 바뀐 결정 2줄 포함)
- 결정 시기: 2026-11-05 ~ 2026-12-04
- 묶은 결정: `decisions.md` 46줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

교육 과정의 공유 AWS 계정과 지원 금액 안에서, 키를 어디에도 두지 않고 운영해야 했다. 여러 팀이 한 계정을 쓴다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| ECS·EKS 컨테이너 오케스트레이션† | 이 규모에 비해 운영 비용·학습 비용이 크다 |
| Redis·메시지 큐 추가† | 횟수 제한은 DB(`rate_counter`), 통지는 아웃박스로 충분(ADR-07) |
| EC2 한 대 + RDS PostgreSQL + S3, nginx 하나, 블루/그린 배포 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

비밀값은 EC2 역할 + Parameter Store, CI는 OIDC. RDS 마스터 비밀번호는 RDS 관리형. 자동 배포는 `deploy.yml` + Environment 승인. 운영 접근은 읽기(포트 포워딩만, 셸 없음)와 관리(1명)로 나눈다. 릴리스는 검증된 커밋에서 릴리스 브랜치로 낸다. 출시 전에는 운영 주소로 부하 시험을 한다.

## 이유

같은 키를 넷이 가져서 인원 제한을 기술로 지킬 수 없어 사람별 세션 이름으로 남게 했다. dev가 검증 후보보다 앞서 나가 dev 전체를 올리면 검증 안 한 변경이 섞여 릴리스 브랜치를 만들었다.

## 대가와 한계

서버가 하나라 그 서버가 죽으면 서비스가 멈춘다. 공용 팀 사용자 권한은 IAM으로 막을 수 없어 팀 약속과 기록으로 지킨다.

## 근거

`04-인프라-아키텍처.md`, 현실 부하 400호실에서 앱 CPU 최대 5%·먼저 막힌 곳은 연결 풀 10개(`infra/load/README.md` 12/02)

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-15 [114줄](../decisions.md?plain=1#L114): (2026-11-15 결정을 바꿈) 운영 접근은 읽기와 관리로 나눈다. 읽기(homestamp-ops-read, 포트 포워딩만, 셸 없음)는 팀원 3명, 관리(homestamp-ops-admin, 셸, 장애 대응·운영 명령)는 운영 담당 1명. 세션…
- 2026-11-19 [178줄](../decisions.md?plain=1#L178): (2026-11-05 ~ 11-10 결정을 바꿈) 개발·팀 시연 중 서버는 과정 자동 일정(평일 10~19시, 수료식 뒤 기준)에 더해 필요하면 손으로 켜고 끈다. 실제 서비스는 24시간 운영을 목표로 하고, 서비스 규칙·코드·SLO는 운영 시간을 …

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-05 ~ 11-10 | AWS EC2 한 대 + RDS PostgreSQL + S3, nginx 하나, Redis 없음(횟수는 DB rate_counter), 서버는 평일 9~18시만 켬. 비밀값은 EC2 역할 + Pa… | [27](../decisions.md?plain=1#L27) |
| 2026-11-12 | 블루/그린 배포는 3주차(밀리면 12/3 통합 테스트 전). 스키마는 "먼저 더하고 다음 배포에 지우기"를 1주차부터 | [46](../decisions.md?plain=1#L46) |
| 2026-11-13 | AWS 리소스 이름은 [프로젝트 이름]-[컴포넌트]로 homestamp- 접두어를 쓴다(Terraform prefix = homestamp, 태그 Team = devcos-team07) | [76](../decisions.md?plain=1#L76) |
| 2026-11-13 | PostgreSQL은 18로 고정한다(RDS 18.x 최신 마이너, 로컬·CI는 postgres:18.6 이미지, 세 곳의 주 버전을 같게) | [90](../decisions.md?plain=1#L90) |
| 2026-11-14 | 앱 EC2는 t3.small, 모니터링 EC2는 t3.micro로 시작해 04 3-1·11장의 측정 기준을 넘으면 키우고, 키울 때 측정값과 비용을 과정 채널·노션에 공유한다 | [105](../decisions.md?plain=1#L105) |
| 2026-11-14 | 과정 답변(2026-11-14)대로 운영 버킷·모니터링 EC2를 더하고 OIDC·운영 역할·CloudTrail·RDS 로그 내보내기를 쓴다. Terraform 상태는 버전 관리를 켠 운영 버킷에 … | [106](../decisions.md?plain=1#L106) |
| 2026-11-15 | AWS 그림 원본은 docs/images/의 draw.io 파일로 두고 노션에는 PNG 사본만 붙이며, 고칠 때는 04 → 그림 원본 → 노션 순서로 한다 | [107](../decisions.md?plain=1#L107) |
| 2026-11-15 | 팀원의 AWS 접근은 과정이 준 팀 IAM 사용자 하나의 키를 함께 쓰고, 사람 구분은 운영 역할의 세션 이름(이름 목록으로 제한)과 SSM 세션 기록으로 한다 | [111](../decisions.md?plain=1#L111) |
| 2026-11-15 | (2026-11-15 결정을 바꿈) 운영 접근은 읽기와 관리로 나눈다. 읽기(homestamp-ops-read, 포트 포워딩만, 셸 없음)는 팀원 3명, 관리(homestamp-ops-admin,… | [114](../decisions.md?plain=1#L114) |
| 2026-11-19 | (2026-11-05 ~ 11-10 결정을 바꿈) 개발·팀 시연 중 서버는 과정 자동 일정(평일 10~19시, 수료식 뒤 기준)에 더해 필요하면 손으로 켜고 끈다. 실제 서비스는 24시간 운영을 … | [178](../decisions.md?plain=1#L178) |
| 2026-11-24 | 교육 과정의 공유 AWS 계정에서는 과정 관리자와 다른 팀 Admin의 권한을 지금 신뢰 경계의 잔여 위험으로 인정하고, 우리 IAM 정책으로 완전히 격리한다고 주장하지 않는다. 우리 앱 역할은 … | [231](../decisions.md?plain=1#L231) |
| 2026-11-24 | 운영 웹 EC2 역할은 Parameter Store /homestamp/prod/app/만 읽는다. 그 밖의 파라미터 읽기 4종(GetParameter·GetParameters·GetParamet… | [232](../decisions.md?plain=1#L232) |
| 2026-11-25 | 운영 DB의 사람 읽기 접근은 NOLOGIN 읽기 그룹 homestamp_human_read 하나에만 권한을 주고(grants.sql의 Human 대상), 사람마다 LOGIN·NOINHERIT 역… | [233](../decisions.md?plain=1#L233) |
| 2026-11-25 | Migration 실행(--migrate·--apply-grants)의 설정은 SSM이 아니라 호스트가 준비한 전용 비밀 파일 4개(/run/secrets/homestamp-migration/, … | [235](../decisions.md?plain=1#L235) |
| 2026-11-25 | 교육 계정이 끝나면 팀원 4명이 각자 저장소와 AWS 계정으로 나눈다. 코드와 인프라 설계는 같이 쓰고, AWS 계정·IAM·OIDC 공급자와 역할·Terraform 상태와 backend 설정·S… | [236](../decisions.md?plain=1#L236) |
| 2026-11-24 | 운영 웹 EC2 역할은 Parameter Store /homestamp/prod/app/만 읽는다. 그 밖의 파라미터 읽기 4종(GetParameter·GetParameters·GetParamet… (중복: 232줄과 같음) | [237](../decisions.md?plain=1#L237) |
| 2026-11-25 | RDS(PostgreSQL 18, 과정 계정 db.t4g.micro 단일 AZ)의 마스터 비밀번호는 RDS 관리형(manage_master_user_password = true)으로 둔다. RDS… | [291](../decisions.md?plain=1#L291) |
| 2026-11-25 | (2026-11-25 RDS 관리형 마스터 비밀번호 결정의 "승인된 운영 관리자에게만 … 준다"를 바꿈) 마스터 Secret 읽기의 표준 절차는 homestamp-ops-admin AssumeRo… | [292](../decisions.md?plain=1#L292) |
| 2026-11-26 | 앱 DB 주소 /homestamp/prod/app/spring.datasource.url(String)은 Terraform이 RDS 엔드포인트로 만든다(sslmode=verify-full&sslr… | [293](../decisions.md?plain=1#L293) |
| 2026-11-26 | 운영 앱 SSM 설정(#165): ① 허용 목록 12개(최신 dev의 app.keys.upload-ticket·app.keys.link-token·photo.s3.bucket 포함) 밖의 앱 경로… | [306](../decisions.md?plain=1#L306) |
| 2026-11-26 | 운영 Migration 실행(#173): BackApplication은 --migrate(또는 migrate 프로필)면 Spring 컨텍스트를 띄우지 않고 MigrationMode로 끝낸다. 설정… | [310](../decisions.md?plain=1#L310) |
| 2026-11-25 | 입구 nginx와 certbot은 앱 EC2에서 태그+digest로 고정한 공식 컨테이너로 돌린다(nginx network_mode: host, 읽기 전용 루트·no-new-privileges·최… | [311](../decisions.md?plain=1#L311) |
| 2026-11-25 | RDS Role Bootstrap 접속은 운영 담당 노트북 → SSM 포트 포워딩(앱 EC2 중계) → RDS 5432로 한다. 범용 AWS-StartPortForwardingSessionToRe… | [313](../decisions.md?plain=1#L313) |
| 2026-11-25 | (2026-11-25 Bootstrap 접속 결정의 "Secret 교체를 누가 하는지 아직 정하지 않았다"를 정함) Bootstrap 뒤 마스터 비밀번호 즉시 교체는 RDS의 즉시 교체(modif… | [314](../decisions.md?plain=1#L314) |
| 2026-11-25 | 블루/그린 배포는 infra/deploy/deploy.sh 하나로 한다. 앱 슬롯 포트를 blue 127.0.0.1:8081·green 127.0.0.1:8082(→ 컨테이너 8080)로 확정한다… | [315](../decisions.md?plain=1#L315) |
| 2026-11-26 | 운영 이미지의 RDS 인증서는 AWS 공식 지역 묶음(https://truststore.pki.rds.amazonaws.com/ap-northeast-2/ap-northeast-2-bundle.p… | [318](../decisions.md?plain=1#L318) |
| 2026-11-25 | 자동 배포는 deploy.yml(main에서 digest를 넣어 시작, Environment production 승인)로 한다. 승인 전에 Environment·승인자·배포 브랜치 main 규칙이… | [345](../decisions.md?plain=1#L345) |
| 2026-11-27 | CI의 Gradle(러너와 Docker 빌드 안 모두)은 init 스크립트 .github/gradle/ci-mirror.init.gradle로 Google의 Maven Central 미러(mave… | [357](../decisions.md?plain=1#L357) |
| 2026-11-27 | 화면은 백엔드와 따로 배포한다(deploy.yml 입력 component: back·front). 화면은 전용 SSM 문서 homestamp-deploy-front가 해시를 고정한(deploy_f… | [362](../decisions.md?plain=1#L362) |
| 2026-11-27 | nginx는 화면의 /assets/를 릴리스 폴더가 아니라 공용 /srv/homestamp/front/assets/에서 내고(200·304만 긴 캐시, 없으면 404에 no-store), = /v… | [363](../decisions.md?plain=1#L363) |
| 2026-11-27 | prod 프로필에서 terms.gate.enabled=false면 앱이 시작하지 않는다. 테스트 클래스패스의 끄기 설정은 prod가 아닌 프로필에만 둔다 | [365](../decisions.md?plain=1#L365) |
| 2026-11-28 | 운영 DB 역할 이름을 Owner hs_owner, Migration hs_migrator, App hs_app, Purge hs_purge, Human 읽기 그룹 hs_human_read로 정한… | [388](../decisions.md?plain=1#L388) |
| 2026-11-28 | 운영 Migration 비밀 파일 4개는 호스트 /etc/homestamp/migration(암호화 EBS. 상위 경로 root·그룹/남 쓰기 없음, 폴더 10002·0500, 파일 10002·0… | [391](../decisions.md?plain=1#L391) |
| 2026-11-30 | (04 9-3, 이미지-발행 런북) GHCR 패키지 homestamp-back·homestamp-front를 공개로 둔다. 승인: 팀 2026-11-29, 과정 관리자(조직의 공개 전환 차단 해제… | [477](../decisions.md?plain=1#L477) |
| 2026-11-30 | (배포-자동화·배포-블루그린) 첫 운영 배포: main b90b5ad6(#482)의 이미지로 백엔드(Migration V1~V17, GRANT, 활성 green)와 화면을 배포했다. 태그 v0.1… | [478](../decisions.md?plain=1#L478) |
| 2026-11-30 | (#618 배포 차단 조건) prod에서 사진 파일 삭제 작업자(app.photo-erase.worker.enabled)가 정확히 true가 아니면 앱이 시작하지 않는다(S3DeleteWorker… | [511](../decisions.md?plain=1#L511) |
| 2026-11-30 | (#588, 06 1장 정정) 솔라피 발송 키는 직접 지정한 허용 IP가 필요하다("고정 IP 불필요"는 틀림). 허용 IP는 운영 EC2 탄력적 IP 하나(aws_eip.web)로 두고, 허용 … | [519](../decisions.md?plain=1#L519) |
| 2026-11-30 | (#588 허용 목록 값) 운영 문자 허용 목록의 번호 HMAC은 운영 이미지의 일회성 명령 --print-phone-hmac으로 만든다. 번호는 실제 터미널(docker run -it)에서 보이… | [521](../decisions.md?plain=1#L521) |
| 2026-11-30 | (#626 설계 7270714409) 전환 뒤 확인이 실패했을 때 이전 판으로 되돌릴지는 배포마다 CD 입력 previous_rollback(safe/unsafe, 기본값 없음, safe는 근거 … | [524](../decisions.md?plain=1#L524) |
| 2026-11-30 | (#370 Q10 결과 조회 밀림, #674) 결과 조회가 멈추거나 조회 처리가 계속 실패하는 것을 보는 지표를 둔다: homestamp.delivery.poll.overdue(작업자가 가져가는 … | [538](../decisions.md?plain=1#L538) |
| 2026-12-01 | (2026-11-28 Migration 비밀 줄의 "운영 담당만 접근하는 암호화된 관리 수단"을 정함, 04 6장) app.keys.phone-hmac·link-token의 복구 사본은 같은 계정… | [539](../decisions.md?plain=1#L539) |
| 2026-12-01 | (#721) v0.2 배포는 ops 셸에서 설치된 deploy.sh --previous-rollback unsafe --maintenance <승인 digest>로 한다(계획된 API 점검: 50… | [561](../decisions.md?plain=1#L561) |
| 2026-12-02 | (2026-11-15 운영 접근 결정에 v0.2 임시 예외, 기존 줄은 그대로) 탈퇴 파기 손 실행의 백업 담당 1명(A cheeerry0, 주담당 D)은 읽기 역할(homestamp-ops-re… | [625](../decisions.md?plain=1#L625) |
| 2026-12-03 | (2026-11-25 배포 헬스 체크 결정에 더함, #880) prod 앱은 Actuator를 관리 포트 9091로 떼고(노출 health·prometheus만), 배포 헬스 체크 주소는 앱 포트… | [630](../decisions.md?plain=1#L630) |
| 2026-12-03 | (2026-11-25 운영 문자 모드 줄의 "부하 테스트는 격리가 구현·확인되기 전에는 하지 않고"와 2026-12-02 로그인 동시 확인 줄의 "(운영에서 부하 시험은 하지 않는다)"를 바꿈. … | [636](../decisions.md?plain=1#L636) |
| 2026-12-03 | (2026-11-25 운영 문자 모드 줄의 "운영 DB는 초기화하지 않는다"를 바꿈) 실제 사용자를 받기 전까지는 성능 시험 뒤(쓰기 회차를 같은 조건으로 다시 잴 때 포함) 앱 데이터를 초기화한… | [637](../decisions.md?plain=1#L637) |
| 2026-12-04 | (#929) 모니터링 장애 알림(04 11장)은 운영 담당 D의 Slack DM으로 받는다. 웹훅 주소는 SSM /homestamp/prod/monitoring/slack-webhook(Secur… | [644](../decisions.md?plain=1#L644) |
