# ADR-20 협업 규칙·문서 기준·AI 하네스

- 상태: 채택 (중간에 바뀐 결정 4줄 포함)
- 결정 시기: 2026-11-12 ~ 2026-12-03
- 묶은 결정: `decisions.md` 37줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

네 사람과 AI 도구(Claude·Codex)가 3주 동안 하루 수십 개의 PR을 만든다. 결정이 회의·채팅·PR 댓글에 흩어지면 AI도 사람도 옛 규칙으로 코드를 짠다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 노션·회의록에 결정을 적는다† | 코드와 떨어져 있어 PR에서 같이 바뀌지 않고 AI가 읽지 못한다 |
| 기획 문서마다 결정 번호를 단다 | 기록이 둘이면 누락·레거시가 생기고 에이전트가 읽을 양이 늘어남(11-12 기록) |
| 저장소의 `decisions.md` 한 파일 + 기준 문서 06 + 팀 하네스(`AGENTS.md`·스킬·훅) | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

정한 것은 `/decide` 스킬로 `decisions.md` 맨 아래에 한 줄(날짜·결정·이유)로 남기고, 바뀌면 지우지 않고 "(○○ 결정을 바꿈)"을 단 새 줄을 더한다. 문서끼리 다르면 06이 기준이고 틀린 쪽을 고친다. 규칙 원본은 `AGENTS.md` 하나를 Claude·Codex가 함께 읽는다. 스킬 8개(브랜치·커밋·이슈·PR·결정·리뷰·문서 점검·테스트)는 AI가 때를 보고 스스로 쓰되, 커밋·push·이슈·PR 생성은 사람이 확인한 뒤에만 한다. AI 실수는 `failure-memory.md`에 남기고 훅·규칙으로 막는다.

## 이유

결정을 코드와 같은 PR에 넣어야 같이 리뷰되고 같이 바뀐다. 같은 끝 줄을 여러 PR이 더해 생기는 충돌은 `merge=union`으로 푼다.

## 대가와 한계

`decisions.md`가 624줄(약 55만 자)로 커져 한 번에 읽기 어렵다. 이 ADR 묶음이 그 색인 역할을 한다. union 병합으로 같은 줄이 두 번 들어간 곳이 있다(아래 목차의 "중복 줄").

## 근거

`AGENTS.md`, `.agents/skills/`(스킬 9개), `scripts/hooks/`(훅 4개 + 테스트), `docs/failure-memory.md`(AI 실수 16건), `.github/CODEOWNERS`, 머지된 PR 582개(12/04)

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-12 [63줄](../decisions.md?plain=1#L63): (2026-11-12 결정을 바꿈) 컨벤션은 팀 하네스(AGENTS.md) 기준: 브랜치 {타입}/{back/front/common}/{설명}, 커밋·PR 제목 타입: 내용(범위 없음, 50자 이내), 릴리스 PR 제목 chore: v0.N 릴리스
- 2026-11-13 [74줄](../decisions.md?plain=1#L74): (2026-11-12 결정을 바꿈) 문서끼리 다르면 06-요구사항-명세.md가 기준점이다. 서로 다르면 06 → 03 → GLOSSARY → 05 → 08 순서로 앞의 것이 맞고, 06에 없는 자세한 움직임은 03 등 주제별 문서가 채운다
- 2026-11-15 [108줄](../decisions.md?plain=1#L108): (2026-11-13 결정을 바꿈) 06을 기준 문서로 두고, 내용마다 적는 곳을 한 곳으로 정한다(06 0장 "주제별로 더 깊게"). 다른 문서는 같은 내용을 다시 쓰지 않고 위치만 가리킨다. 문서끼리 다르면 순서로 한쪽을 고르지 않고 틀린 곳으로…
- 2026-11-24 [214줄](../decisions.md?plain=1#L214): (2026-11-13 결정을 바꿈) pr-body가 리뷰어를 정할 때 07 0장에 주인이 없는 곳이 바뀌었거나(global/ 나머지, 프론트 공통 부품, 새 테이블, 주인 없는 기능 ID 등), 작성자를 빼면 남는 리뷰어가 없으면(작성자가 주인인 하…

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | *Service·*Transitions 커버리지 줄 80%·분기 70%, 불변식 테스트는 @Tag("invariant-NN") | [47](../decisions.md?plain=1#L47) |
| 2026-11-12 | 브랜치 type/(영역/)이름, PR 제목 type(도메인): 내용, 스쿼시 병합, CI가 둘 다 검사 | [48](../decisions.md?plain=1#L48) |
| 2026-11-12 | 결정 기록은 이 파일 하나. 기획 문서에는 결정 번호를 달지 않음 | [51](../decisions.md?plain=1#L51) |
| 2026-11-12 | 기획 문서를 이 저장소 docs/로 옮김. 이제부터 여기가 원본 | [53](../decisions.md?plain=1#L53) |
| 2026-11-12 | 기본 브랜치는 dev. 개발 PR은 dev로(CI만), dev → main 릴리스 PR(주 1회, 부하 테스트 전, 발표 전, 급한 수정)이 병합될 때만 배포 + 태그 v0.N | [58](../decisions.md?plain=1#L58) |
| 2026-11-12 | 브랜치 영역에 common(여러 영역이 함께 쓰는 공통 뼈대), PR 제목 도메인에 respond를 더함 | [59](../decisions.md?plain=1#L59) |
| 2026-11-12 | 기능 → dev는 스쿼시, dev → main 릴리스는 병합 커밋. 릴리스 PR 제목은 맨 위 줄, base main이면 head는 dev만. 오타만 고친 문서 PR은 라벨 no-decision | [61](../decisions.md?plain=1#L61) |
| 2026-11-12 | 커밋 메시지·이슈·PR 본문에 AI 도구 서명(Co-Authored-By, Generated with …)을 넣지 않는다. Claude는 attribution 설정, Codex는 AGENTS.md… | [62](../decisions.md?plain=1#L62) |
| 2026-11-12 | (2026-11-12 결정을 바꿈) 컨벤션은 팀 하네스(AGENTS.md) 기준: 브랜치 {타입}/{back/front/common}/{설명}, 커밋·PR 제목 타입: 내용(범위 없음, 50자 이… | [63](../decisions.md?plain=1#L63) |
| 2026-11-12 | 브랜치·PR 제목 검사와 결정 기록 검사는 paths 필터 없이 모든 PR에서 | [64](../decisions.md?plain=1#L64) |
| 2026-11-12 | 문서끼리 다를 때 기준을 주제별로(규칙 03, 용어 GLOSSARY, 테이블 05, API·수용 기준 06, 화면 08, 컨벤션 AGENTS.md) | [65](../decisions.md?plain=1#L65) |
| 2026-11-13 | AI는 문서를 근거로 답할 때 근거 위치와 읽은 범위를 밝히고, 문서끼리 다르면 알리고 기준 문서를 따랐다고 적는다 | [67](../decisions.md?plain=1#L67) |
| 2026-11-13 | 규칙 문서 폴더를 docs/planning/에서 docs/rules/로 옮긴다(결정 기록 검사도 docs/rules/를 본다) | [70](../decisions.md?plain=1#L70) |
| 2026-11-13 | (2026-11-12 결정을 바꿈) 문서끼리 다르면 06-요구사항-명세.md가 기준점이다. 서로 다르면 06 → 03 → GLOSSARY → 05 → 08 순서로 앞의 것이 맞고, 06에 없는 자… | [74](../decisions.md?plain=1#L74) |
| 2026-11-13 | 서식·커버리지 도구 버전을 고정한다: Spotless 8.11.0 + google-java-format 2.0.0(1.37.0 대신), JaCoCo 0.8.16, 프론트 Prettier 3.10.… | [75](../decisions.md?plain=1#L75) |
| 2026-11-13 | 06 기준점의 예외: decisions.md "늘 지키는 원칙"·03 5장 불변식·03 권한 표와 06이 다르면 어느 쪽도 자동으로 이기지 않고 /decide로 정한 뒤 고친다 | [81](../decisions.md?plain=1#L81) |
| 2026-11-13 | CI는 job별로 나누고 ci-result 하나만 규칙 세트의 통과 필수로 건다. gitleaks는 실행 파일(v8.30.1, 체크섬)로, AI 서명은 PR 본문과 커밋 메시지를 모두 본다. Do… | [91](../decisions.md?plain=1#L91) |
| 2026-11-13 | 다른 도메인의 코드나 공통 계약(05 ERD 테이블·06 API·V*.sql·공개 인터페이스·공통 DTO)을 바꾸면 그 주인을 리뷰어로 넣는다. 주인은 07 0장 기준. 도메인 코드(백엔드 패키지… | [103](../decisions.md?plain=1#L103) |
| 2026-11-14 | 이슈·PR에 제목 타입과 같은 라벨(feat 파랑 #2563EB, fix 빨강 #D73A4A, test 초록 #22A06B, docs 청록 #0E8A9E, refactor 보라 #8B5CF6, c… | [104](../decisions.md?plain=1#L104) |
| 2026-11-15 | (2026-11-13 결정을 바꿈) 06을 기준 문서로 두고, 내용마다 적는 곳을 한 곳으로 정한다(06 0장 "주제별로 더 깊게"). 다른 문서는 같은 내용을 다시 쓰지 않고 위치만 가리킨다. … | [108](../decisions.md?plain=1#L108) |
| 2026-11-24 | 팀 스킬 8개(git-convention·issue·pr-body·decide·code-review·doc-check·doc-sync·test-writer)의 disable-model-invoca… | [213](../decisions.md?plain=1#L213) |
| 2026-11-24 | (2026-11-13 결정을 바꿈) pr-body가 리뷰어를 정할 때 07 0장에 주인이 없는 곳이 바뀌었거나(global/ 나머지, 프론트 공통 부품, 새 테이블, 주인 없는 기능 ID 등), … | [214](../decisions.md?plain=1#L214) |
| 2026-11-26 | 회원 이름 변경의 내부 기록(05 2-3 "계정(호실 밖)")은 테이블을 만들지 않고 앱 로그 한 줄로 남긴다. 변경이 커밋된 뒤에만 회원 ID(04 로그 규칙대로 앞 8자리)와 변경 사실만 남기… | [283](../decisions.md?plain=1#L283) |
| 2026-11-25 | 백엔드 이미지는 image-publish.yml로 빌드(linux/amd64)·검사하고, 발행은 main + 저장소 변수 IMAGE_PUBLISH_ENABLED=true + IMAGE_REPOSI… | [317](../decisions.md?plain=1#L317) |
| 2026-11-27 | CI 백엔드 검사(#335): Docker 이미지 빌드는 back에서 떼어 같은 ci.yml의 back-image job으로 동시에 돌리고 ci-result가 함께 본다. spotlessCheck… | [344](../decisions.md?plain=1#L344) |
| 2026-11-27 | (2026-11-25 자동 배포 결정에 더함) deploy.yml의 시간 제한은 전달 60초 < SSM 문서 실행 2400초 < 결과 기다림 2700초 < job 50분 < OIDC 세션 3600… | [346](../decisions.md?plain=1#L346) |
| 2026-11-27 | 테스트 클래스패스 설정은 약관 확인 전 막기를 끈다(terms.gate.enabled: false, 운영 기본값은 켬). 막기는 TermsGateApiTest가 켜서 본다 | [352](../decisions.md?plain=1#L352) |
| 2026-11-27 | CI에서 MigrationRunnerIntegrationTest는 back에서 빼고(-PexcludeTests) 같은 ci.yml의 back-migration job으로 동시에 돌린다. ci-re… | [353](../decisions.md?plain=1#L353) |
| 2026-11-27 | 화면(React)은 백엔드와 따로 빌드·검사·발행한다(front/Dockerfile, front-image-publish.yml). 이미지는 FROM scratch에 /site(Vite 결과 + … | [354](../decisions.md?plain=1#L354) |
| 2026-11-27 | PR의 백엔드 이미지 빌드·Trivy 검사는 ci.yml back-image 한 곳에서만 한다(image-publish는 PR 트리거를 빼 main·수동만). Trivy 단계는 continue-o… | [356](../decisions.md?plain=1#L356) |
| 2026-11-27 | 06 맨 아래 "변경 기록" 표에서 판 번호 칸을 없애고 날짜·바뀐 ID·내용만 맨 아래에 더한다(P-9). 이미 있는 줄의 내용은 그대로 둔다 | [361](../decisions.md?plain=1#L361) |
| 2026-11-28 | 화면 표현(화면 말·배치·강조·스타일)은 백엔드 설계가 아니라서 사용자에게 더 잘 읽히는 쪽이 이긴다. 08·06 부록 A·기존 토큰은 시안의 출발점이고, 더 나은 표현이 있으면 시안에 쓰고 PR… | [395](../decisions.md?plain=1#L395) |
| 2026-11-29 | 백엔드 테스트 JVM(back/build.gradle의 test) 최대 힙을 Gradle 기본 512MB에서 1GB로 올리고, 메모리가 부족하면 그 JVM을 바로 끝낸다(-XX:+ExitOnOut… | [401](../decisions.md?plain=1#L401) |
| 2026-11-30 | (#494) 릴리스 PR(dev → main)의 서명 검사 예외는 CI 도입 전에 병합된 #1 커밋 1b2f993 하나만 전체 해시로 둔다. gitleaks 오탐 예외(.gitleaksignore… | [479](../decisions.md?plain=1#L479) |
| 2026-12-01 | docs/decisions.md는 .gitattributes에 merge=union을 걸어, 표 끝에 줄을 덧붙여 생기는 충돌을 로컬 git merge·rebase가 양쪽 줄을 모두 남겨 자동으로… | [563](../decisions.md?plain=1#L563) |
| 2026-12-01 | (#750·이 PR) 운영 릴리스는 dev → main 말고 릴리스 브랜치 chore/common/release-vX-Y도 쓴다. dev가 검증 후보(v0.2 3852336c)보다 앞서 나가 de… | [568](../decisions.md?plain=1#L568) |
| 2026-12-03 | (#557) CI front job에 npm test(vitest)를 lint → format:check → test → build 순서로 넣는다. 필수 검사(규칙 세트)는 바꾸지 않고 지금처럼 … | [635](../decisions.md?plain=1#L635) |
