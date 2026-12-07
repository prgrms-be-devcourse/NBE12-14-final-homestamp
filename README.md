<h1 align="center">HomeStamp</h1>

<p align="center">
  원룸·다가구 세입자와 집주인이 입주 점검부터 수리, 수리비, 퇴거 정산까지 한 기록에 남기는 웹 서비스다.<br>
  누가 언제 알렸고 상대가 언제 확인했는지가 고칠 수 없는 기록으로 남아, 퇴거 때 정산의 근거가 된다.
</p>

<p align="center">
  <img src="docs/images/readme/01-home.png" width="200" alt="홈: 내 호실과 진행 중인 수리">
  <img src="docs/images/readme/02-room.png" width="200" alt="호실 상태: 수리 현황과 손볼 곳">
  <img src="docs/images/readme/03-repair.png" width="200" alt="수리 건: 하자 확인·수리 끝·수리비 합의">
  <img src="docs/images/readme/04-timeline.png" width="200" alt="활동 이력: 누가 언제 무엇을 했는지">
</p>

| 항목 | 내용 |
|---|---|
| 서비스 | https://homestamp.cloud |
| 기간·인원 | 2026.11.11 ~ 2026.12.07, 4명 |
| 발표 자료 | [프로젝트 결과보고서](https://canva.link/x20rniz96s6x6cs) |
| 시연 영상 (YouTube) | [UI 시연 영상](https://www.youtube.com/watch?v=39UKdzT6Gzs) |
| API 호출 시연 영상 | [API 호출 시연 영상](https://www.youtube.com/watch?v=_JjRnqAwhT0) |

---

## 문제

원룸·다가구에는 아파트 관리소처럼 수리를 접수하고 기록하는 창구가 없다.
하자가 생기면 연락이 부동산, 관리인, 집주인 사이에서 끊기고, 퇴거 때는 원래 있던 하자인지, 누가 수리비를 내기로 했는지를 근거 없이 다투게 된다.
사진과 메시지는 각자의 휴대폰에 흩어지고, 누구에게 언제 알렸는지는 남지 않는다.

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
| 입주·퇴거 점검 | 집 상태를 사진과 함께 남기고 상대에게 확인을 요청 |
| 수리 기록 | 하자 등록부터 수리 진행, 끝났는지 확인까지 한 건으로 이어짐 |
| 수리비와 정산 | 누가 얼마를 낼지 제안하고 합의. 퇴거 때 보증금에서 뺄 항목과 송금을 정리 |
| 문자 알림과 확인 기록 | 상대가 가입하지 않아도 문자 링크로 기록을 보고, 연 시각과 확인한 시각이 남음 |
| 기록 내려받기 | 기록과 원본 사진을 한 번에 내려받아 따로 보관 |
| 개인정보 보호 | 공유 그만두기·탈퇴, 개인정보가 담긴 사진 지우기 |

## 핵심 특징

- **고칠 수 없는 기록**: 앱의 DB 계정에는 기록을 고치거나 지울 권한이 없고, 한 집의 기록은 해시로 이어져 있어 DB에서 고친 기록을 찾아낸다 ([04 4-0](docs/rules/04-인프라-아키텍처.md#4-0-데이터-모델-원칙-행동-기록이-원본))
- **가입 없이 문자 링크로 확인**: 상대가 링크를 연 시각과 확인한 시각이 남는다. 답이 없으면 다시 알린 뒤 "확인 없음"으로 정리한다(운영 서버는 설정으로 켠 뒤부터) ([03 상태와 규칙](docs/rules/03-상태와-규칙.md))
- **동시 요청에도 한 번만 반영**: 같은 버튼을 두 번 눌러도, 두 사람이 동시에 바꿔도 기록이 어긋나지 않는다 ([04 4-0](docs/rules/04-인프라-아키텍처.md#4-0-데이터-모델-원칙-행동-기록이-원본))
- **단순하지만 안전한 운영**: 서버 한 대와 PostgreSQL로 문자 대기열까지 처리하고(Redis·메시지 큐 없음), 비밀값은 AWS 역할과 Parameter Store로만 읽으며, 블루/그린으로 무중단 배포한다 ([04 인프라 아키텍처](docs/rules/04-인프라-아키텍처.md))

서비스는 누가 옳은지 판정하지 않는다. 사실은 한쪽이 남길 수 있지만, 합의는 양쪽이 같은 안에 동의해야만 생긴다.

## 기술 스택

| 영역 | 사용 |
|---|---|
| 백엔드 | ![Java](https://img.shields.io/badge/Java_25-ED8B00?logo=openjdk&logoColor=white) ![Spring Boot](https://img.shields.io/badge/Spring_Boot_4.1-6DB33F?logo=springboot&logoColor=white) ![Spring Data JPA](https://img.shields.io/badge/Spring_Data_JPA-6DB33F?logo=spring&logoColor=white) ![Flyway](https://img.shields.io/badge/Flyway-CC0200?logo=flyway&logoColor=white) ![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?logo=postgresql&logoColor=white) |
| 프론트엔드 | ![React](https://img.shields.io/badge/React_19-20232A?logo=react&logoColor=61DAFB) ![Vite](https://img.shields.io/badge/Vite-646CFF?logo=vite&logoColor=white) ![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?logo=typescript&logoColor=white) ![Tailwind CSS](https://img.shields.io/badge/Tailwind_CSS_4-06B6D4?logo=tailwindcss&logoColor=white) ![shadcn/ui](https://img.shields.io/badge/shadcn%2Fui_%28Base_UI%29-000000?logo=shadcnui&logoColor=white) |
| 인프라 | ![AWS](https://img.shields.io/badge/AWS_EC2·RDS·S3·Parameter_Store-232F3E?logo=amazonwebservices&logoColor=white) ![nginx](https://img.shields.io/badge/nginx_블루%2F그린-009639?logo=nginx&logoColor=white) ![Terraform](https://img.shields.io/badge/Terraform-844FBA?logo=terraform&logoColor=white) |
| CI/CD | ![GitHub Actions](https://img.shields.io/badge/GitHub_Actions_%28OIDC%29-2088FF?logo=githubactions&logoColor=white) ![GHCR](https://img.shields.io/badge/GitHub_Container_Registry-181717?logo=github&logoColor=white) |
| 문자 | ![SOLAPI](https://img.shields.io/badge/솔라피-4B5563) |
| 관측·부하 시험 | ![Spring Actuator](https://img.shields.io/badge/Spring_Actuator-6DB33F?logo=spring&logoColor=white) ![Prometheus](https://img.shields.io/badge/Prometheus-E6522C?logo=prometheus&logoColor=white) ![Grafana](https://img.shields.io/badge/Grafana-F46800?logo=grafana&logoColor=white) ![k6](https://img.shields.io/badge/k6-7D64FF?logo=k6&logoColor=white) |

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

데이터 구조는 [ERD 전체 그림](docs/rules/05-ERD-초안.md#1-전체-그림)에 있다.

## 팀

<table>
  <tr>
    <th width="120">이름</th>
    <th>GitHub</th>
    <th>맡은 부분</th>
  </tr>
  <tr>
    <td width="120">황희리 (팀장)</td>
    <td><a href="https://github.com/cheeerry0">@cheeerry0</a></td>
    <td>회원·인증, 집 등록과 초대, 입주·퇴거 점검</td>
  </tr>
  <tr>
    <td width="120">유시헌</td>
    <td><a href="https://github.com/yoo-sihun">@yoo-sihun</a></td>
    <td>행동 기록과 해시 체인, 수리 기록, 기록 고치기·내려받기, AI 협업 환경</td>
  </tr>
  <tr>
    <td width="120">이세진</td>
    <td><a href="https://github.com/jinni1">@jinni1</a></td>
    <td>수리비 제안·지불, 정산, 사진</td>
  </tr>
  <tr>
    <td width="120">백혜승</td>
    <td><a href="https://github.com/dewyflowers">@dewyflowers</a></td>
    <td>문자 알림과 확인 기다림, 공유 링크, CI/CD·배포</td>
  </tr>
</table>

## 품질

<table>
  <tr>
    <th width="110">항목</th>
    <th>내용</th>
  </tr>
  <tr>
    <td width="110">API 명세</td>
    <td><a href="docs/rules/06-요구사항-명세.md">요구사항 명세</a> 4장에 전체 목록, 로컬 실행 뒤 Swagger UI, <a href="docs/postman/">Postman 컬렉션</a>으로 호출 예시</td>
  </tr>
  <tr>
    <td width="110">CI/CD</td>
    <td>PR마다 테스트·DB 마이그레이션·보안 검사, 줄 커버리지 80%·분기 70% 미만이면 머지를 막음. 승인 뒤 블루/그린 배포 (<a href=".github/workflows/">워크플로</a>)</td>
  </tr>
  <tr>
    <td width="110">모니터링</td>
    <td>Prometheus·Grafana로 서버 지표 수집 (<a href="infra/monitoring/aws/">운영 EC2 구성</a> · <a href="infra/monitoring/local/">로컬 구성</a>)</td>
  </tr>
  <tr>
    <td width="110">부하 시험</td>
    <td><a href="infra/load/">k6 시나리오</a>로 로컬과 AWS에서 따로 측정 (아래 <a href="#부하-시험-결과">부하 시험 결과</a>)</td>
  </tr>
</table>

### 부하 시험 결과

기준은 [06 요구사항 명세](docs/rules/06-요구사항-명세.md) 6장: 읽기 p95 ≤ 300ms(NFR-PERF-1), 쓰기 p95 ≤ 1s(NFR-PERF-2).

**대표 수치**

| 환경 | 시나리오 | 결과 |
|---|---|---|
| 로컬 | 동시에 쓰이는 호실 400개(800명, 약 250 요청/초) | 읽기 p95 203ms · 쓰기 p95 481ms · 실패 0% |
| AWS | 사진 1장 하자 등록 + 읽기 초당 20회 | 등록 p95 374ms · 읽기 p95 108ms · 실패 0 |
| AWS | 사진 5장 하자 등록 | 등록 p95 652ms · 서버 등록 요청 실패 0 |

- 로컬은 500호실에서 기준을 넘었고, 먼저 막히는 곳은 DB 연결 풀(10개)이었다
- 동시성: 6가지 경우(상태 바꾸기 겨룸·양쪽 진행 기록·같은 키 두 번)를 동시에 보낸 4,588번이 모두 기대대로 끝났다(기대와 다른 결과 0, 5xx 0, 실패 0%). 짝 호실 600개에서 `room_seq` 빈틈·시각 역순·같은 키 중복도 0이었다

**측정 조건과 한계**
- 로컬: Windows 데스크톱 한 대에 앱·PostgreSQL·k6를 함께 띄웠다(2026-12-02). 운영 서버(t3.small)·RDS 왕복은 들어가지 않는다
- AWS: 2026-12-06, 운영 환경 EC2·RDS·S3, v0.3 `81f5e05e`, 문자는 가짜 업체로, 회차 60초·초당 1회. 처리 한계를 잰 시험이 아니라 동시 사용자 한계는 로컬 값만 있다
- AWS 사진 5장 회차에서 측정 노트북이 S3로 바로 올리는 요청 2건이 끊겨, 등록 흐름 60번 중 1번(1.67%)이 등록 요청 전에 멈췄다. 원인을 확인하지 못해 "통과"가 아닌 관찰로 남겼다
- 근거: 로컬은 [`infra/load/README.md`](infra/load/README.md) "action·repair 부하 검증 2026-12-02", AWS는 [v0.4 릴리스 PR #968](https://github.com/prgrms-be-devcourse/NBE12-14-final-homestamp/pull/968) "성능"

## 로컬에서 실행하기

준비물: JDK 25, Docker Desktop(켜 둔 상태), Node 22

터미널 1 (백엔드, 로컬 DB가 Docker로 함께 뜬다):

```sh
cd back
./gradlew bootRun   # Windows는 gradlew.bat bootRun
```

터미널 2 (프론트):

```sh
cd front
npm ci        # 처음 한 번, package-lock.json이 바뀌었을 때
npm run dev
```

- 화면: http://localhost:5173 · 서버: http://localhost:8080 · Swagger UI: http://localhost:8080/swagger-ui/index.html
- 테스트 계정은 따로 없다. 화면에서 가입하면 로컬은 문자를 보내지 않고, 인증번호가 백엔드 터미널에 `[로컬 전용] 인증번호 123456` 모양으로 찍힌다
- 자세한 설정은 [처음 설정](docs/setup.md) 7장

## 문서

| 궁금한 것 | 문서 |
|---|---|
| 왜, 누구를 위해 만들었나 | [00 개요](docs/rules/00-개요.md) |
| 실제로 어떻게 쓰이나 | [01 이야기로 보는 흐름](docs/rules/01-이야기로-보는-흐름.md) · [02 사용자 시나리오](docs/rules/02-사용자-시나리오.md) |
| 기능·API·오류 코드 | [06 요구사항 명세](docs/rules/06-요구사항-명세.md) (기준 문서) |
| 상태 전이와 권한 규칙 | [03 상태와 규칙](docs/rules/03-상태와-규칙.md) |
| 데이터 모델 | [05 ERD](docs/rules/05-ERD-초안.md) |
| 인프라와 배포 | [04 인프라 아키텍처](docs/rules/04-인프라-아키텍처.md) |
| 패키지 구조 | [09 프로젝트 구조](docs/rules/09-프로젝트-구조.md) |
| 왜 그렇게 정했나 | [결정 기록](docs/decisions.md) |

읽는 순서는 [docs 안내](docs/README.md)에 있다.

## AI와 함께 개발한 방식

Claude Code와 Codex가 같은 팀 규칙([`AGENTS.md`](AGENTS.md))을 읽고, 이슈·PR·커밋·리뷰는 [스킬](.agents/skills/) 형식을 따른다.
위험한 명령은 [훅](scripts/hooks/)이 막고, AI가 반복한 실수는 [기록](docs/failure-memory.md)으로 남겨 다음 작업에서 먼저 읽는다.
