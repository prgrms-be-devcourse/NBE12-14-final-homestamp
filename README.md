# homestamp

**입주부터 퇴거까지 집 수리를 함께 남기는 기록**

세입자와 집주인이 한 집의 입주 점검, 거주 중 수리, 수리비, 퇴거 정산을 하나의 기록에 함께 남기는 반응형 웹 서비스예요.
누가 언제 무엇을 알렸고 상대가 언제 확인했는지가 고칠 수 없는 기록으로 남아서, 퇴거할 때 쌓인 기록이 그대로 정산의 근거가 돼요.

| | |
|---|---|
| 서비스 | https://homestamp.cloud |
| 발표 자료 | 12/7 제출 전 추가 |
| 시연 영상 (YouTube) | 12/7 제출 전 추가 |
| API 호출 시연 영상 | 12/7 제출 전 추가 |

---

## 어떤 문제를 푸나요

원룸·다가구에는 아파트 관리소처럼 수리를 접수하고 기록하는 창구가 없어요.
하자가 생기면 연락이 부동산, 관리인, 집주인 사이에서 끊기고, 퇴거 때는 "원래 있던 하자인지, 누가 수리비를 내기로 했는지"를 근거 없이 다투게 돼요.
사진과 메시지는 각자의 휴대폰에 흩어져 있고, 누구에게 언제 알렸는지는 남지 않아요.

homestamp에서는 세입자가 하자를 사진과 함께 올리면 집주인에게 문자 링크가 가고, 언제 열어 봤고 언제 확인했는지가 기록으로 남아요.

## 주요 기능

```mermaid
flowchart LR
    A["집 등록<br/>상대 초대"] --> B["입주 점검<br/>함께 확인"]
    B --> C["수리<br/>하자 등록 · 진행 · 수리비"]
    C --> D["퇴거<br/>퇴거 점검"]
    D --> E["정산<br/>보증금 · 공제 항목 · 송금"]
```

| 기능 | 내용 |
|---|---|
| 입주·퇴거 점검 | 집 상태를 사진과 함께 남기고 상대에게 확인을 요청해요 |
| 수리 기록 | 하자 등록부터 수리 진행, 끝났는지 확인까지 한 건으로 이어요 |
| 수리비와 정산 | 누가 얼마를 낼지 제안하고 합의해요. 퇴거 때 보증금에서 뺄 항목과 송금을 정리해요 |
| 문자 알림과 확인 기록 | 상대가 가입하지 않아도 문자 링크로 기록을 볼 수 있고, 열어 본 시각이 남아요. 답이 없으면 다시 알리고, 그래도 없으면 "확인 없음"으로 표시해요 |
| 기록 내려받기 | 기록과 원본 사진을 한 번에 내려받아 따로 보관할 수 있어요 |
| 개인정보 보호 | 공유를 그만두거나 탈퇴할 수 있고, 개인정보가 담긴 사진은 지울 수 있어요 |

더 자세한 흐름은 [이야기로 보는 흐름](docs/rules/01-이야기로-보는-흐름.md)과 [사용자 시나리오](docs/rules/02-사용자-시나리오.md)에 있어요.

## 설계에서 지킨 것

1. **기록은 덧붙이기만 해요.** 모든 변화는 "누가, 언제, 무엇을 했나"로 쌓이고 고치거나 지우지 않아요. 지금 상태는 쌓인 기록에서 만들어요.
2. **사실은 혼자 남길 수 있지만, 합의는 혼자 만들 수 없어요.**
3. **서비스는 누가 옳은지 판정하지 않아요.** 양쪽이 같은 안에 동의했는지만 봐요.
4. **기다림에는 끝이 있어요.** 응답이 없을 때 언제 다시 알리고 언제 "확인 없음"이 되는지 정해져 있어요.
5. **시각은 서버 시각만 써요.**

기록을 믿을 수 있도록 이렇게 만들었어요.

- 서버 앱의 DB 계정은 기록을 고치거나 지울 권한이 없고, DB에서도 한 번 더 막아요
- 한 집의 기록은 순서대로 해시로 이어져 있어서, 누군가 DB에서 기록을 고치면 검증 명령이 몇 번째 기록이 바뀌었는지 찾아내요
- 같은 버튼을 두 번 눌러도 기록은 한 번만 남고, 두 사람이 같은 기록을 동시에 바꾸면 먼저 저장된 쪽만 반영돼요

규칙 전체는 [상태와 규칙](docs/rules/03-상태와-규칙.md), 결정과 그 이유는 [결정 기록](docs/decisions.md)에 있어요.

## 기술 스택

| 영역 | 사용 |
|---|---|
| 백엔드 | Java 25 · Spring Boot 4.1 · Spring Data JPA · Flyway · PostgreSQL |
| 프론트엔드 | React 19 · Vite · TypeScript · Tailwind CSS 4 · shadcn/ui(Base UI) |
| 인프라 | AWS(EC2 · RDS · S3 · Parameter Store) · nginx 블루/그린 배포 · Terraform |
| CI/CD | GitHub Actions(OIDC) · GitHub Container Registry |
| 문자 | 솔라피 |
| 관측·부하 시험 | Spring Actuator · Prometheus · Grafana · k6 |

## 아키텍처

```mermaid
flowchart LR
    U["사용자<br/>휴대폰 브라우저"] -- HTTPS --> NG["nginx<br/>화면 · API 프록시<br/>블루/그린 전환"]
    NG --> APP["Spring Boot 서버"]
    U -- "사진은 직접 올리고 받기" --> S3[("S3 사진 저장소")]
    APP --> DB[("PostgreSQL")]
    APP --> S3
    APP -- "문자 발송" --> SOL["솔라피"]
    GH["GitHub Actions"] -- "이미지 빌드 · 배포" --> APP
```

- 서버 한 대와 PostgreSQL로 동시성, 재시도, 문자 대기열을 처리해요. Redis나 메시지 큐는 쓰지 않았어요
- 비밀값은 코드와 서버 어디에도 두지 않고, AWS 역할과 Parameter Store로 읽어요
- 자세한 구성은 [인프라 아키텍처](docs/rules/04-인프라-아키텍처.md), 패키지 구조는 [프로젝트 구조](docs/rules/09-프로젝트-구조.md)에 있어요

## 팀

| 이름 | GitHub | 맡은 부분 |
|---|---|---|
| 황희리 | [@cheeerry0](https://github.com/cheeerry0) | 회원·인증, 집 등록과 초대, 입주·퇴거 점검 |
| 유시헌 | [@yoo-sihun](https://github.com/yoo-sihun) | 행동 기록과 해시 체인, 수리 기록, 기록 고치기·내려받기, AI 협업 환경 |
| 이세진 | [@jinni1](https://github.com/jinni1) | 수리비 제안·지불, 정산, 사진 |
| 백혜승 | [@dewyflowers](https://github.com/dewyflowers) | 문자 알림과 확인 기다림, 공유 링크, CI/CD·배포 |

## 품질

| 항목 | 위치 |
|---|---|
| API 명세 | [요구사항 명세](docs/rules/06-요구사항-명세.md) 4장. 로컬 실행 때만 Swagger UI(http://localhost:8080/swagger-ui/index.html, 운영에서는 꺼짐) |
| API 호출 예시 | [Postman 컬렉션](docs/postman/) |
| 테스트 커버리지 | JaCoCo. 줄 80%·분기 70%에 못 미치면 CI가 PR을 막아요 |
| CI/CD | [GitHub Actions 워크플로](.github/workflows/): PR마다 테스트·커버리지·DB 마이그레이션·이미지·보안 검사, 승인 뒤 배포 |
| 모니터링 | Prometheus + Grafana. [모니터링 EC2 구성](infra/monitoring/aws/)(SSM 포트 포워딩으로만 접근)과 [로컬 구성](infra/monitoring/local/) |
| 부하 시험 | [k6 시나리오](infra/load/). 결과 수치는 정리 뒤 추가 |
| 기록 위변조 검증 | 행동 해시 체인 검증 명령(`--verify-chain`). 방식은 [인프라 아키텍처](docs/rules/04-인프라-아키텍처.md) 4장 "해시 체인", 실행법은 [운영 절차](docs/runbooks/DB-보관-삭제.md) "행동 체인 검증" |

## 로컬에서 실행하기

```sh
cd back && ./gradlew bootRun   # 로컬 DB가 Docker로 함께 떠요 (Windows는 gradlew.bat)
cd front && npm ci && npm run dev   # npm ci는 처음 한 번, package-lock.json이 바뀌었을 때
```

처음 설정은 [처음 설정](docs/setup.md) 문서를 따라요.

## 문서

기획·설계 문서는 [`docs/`](docs/README.md)에 있어요. 개발 기준은 [요구사항 명세](docs/rules/06-요구사항-명세.md)예요.

## AI와 함께 개발한 방식

Claude Code와 Codex가 같은 팀 규칙([`AGENTS.md`](AGENTS.md))을 읽고 일했어요.
이슈·PR·커밋·코드 리뷰·문서 점검은 [스킬](.agents/skills/)로 정해진 형식을 따르고, 위험한 명령은 [훅](scripts/hooks/)이 막아요.
AI가 반복한 실수는 [기록](docs/failure-memory.md)으로 남겨 다음 작업에서 먼저 읽어요.
