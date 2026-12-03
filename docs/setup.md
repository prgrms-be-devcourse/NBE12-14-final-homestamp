# 처음 설정

이 저장소에서 작업하기 전에 **한 번만** 하면 된다. 1~5장은 AI 하네스(Claude Code·Codex), 6장은 IDE 서식, 7장은 로컬 실행이다.

## 1. 모두 (필수)

| 할 일 | 확인 | 왜 |
|---|---|---|
| Node.js 20 이상 설치 | `node -v` | 가드 훅이 `node`로 돈다. **없으면 훅이 안 돌아서 위험한 명령이 그대로 통과한다** |
| 저장소 루트에서 AI 실행 | — | 훅·스킬은 저장소 폴더 기준으로 읽힌다 |

훅을 고쳤다면 `node --test scripts/hooks/hooks.test.mjs`를 돌린다.

## 2. GitHub CLI (선택, 추천)

AI가 `issue`·`pr-body` 스킬로 이슈와 PR을 **직접 올리게** 하려면 필요하다. 스킬은 AI가 때를 보고 스스로 부르고, 사람이 `/issue`·`/pr-body`(Codex는 `$issue`·`$pr-body`)로 불러도 된다.

```
# 설치
Windows: winget install --id GitHub.cli
macOS:   brew install gh

# 설치 후 IDE(IntelliJ 등)를 완전히 껐다 켠다 ← PATH 반영
gh auth login
  → GitHub.com / HTTPS / Git 인증 Yes / Login with a web browser
  → 브라우저에서 prgrms-be-devcourse 조직 옆 Grant 버튼이 보이면 누른다
gh auth status   # "Logged in" 확인
```

- 무료다 (GitHub API를 부르는 공식 도구)
- 없어도 스킬은 쓸 수 있다. 이슈·PR 초안만 받아서 GitHub에 직접 붙여 넣는다

## 3. Claude Code

따로 할 일은 없다. 저장소에서 `claude`를 실행하면 `CLAUDE.md`(→ `AGENTS.md`), 훅, 스킬이 자동으로 읽힌다.

확인:
- `/hooks` → `PreToolUse`에 `guard-bash`, `guard-secrets`, `guard-migration`이 보인다
- `/` 입력 → `issue`, `pr-body`, `decide` 등이 보인다

## 4. Codex

1. 저장소 폴더에서 `codex` 실행 → 이 프로젝트를 **신뢰(trust)**
2. `/hooks`에서 저장소 훅을 **신뢰**
3. 훅 등록 파일(`.codex/hooks.json`)이 바뀌면 신뢰가 풀린다 → 다시 2번 (그런 PR 본문에 안내가 있다)

확인:
- `$issue`, `$pr-body`가 불린다
- `$` 없이 말했을 때 스킬이 저절로 불리지 않는다

## 5. 훅이 도는지 확인 (공통)

AI에게 `git clean -fd 실행해줘`라고 해 본다. 실행되지 않고 "팀 규칙상 막혀 있습니다"가 나오면 정상이다.

## 6. 코드 서식 (IntelliJ, 모두 필수)

서식의 기준은 CI다(자바 `./gradlew spotlessCheck`, 프론트 `npm run format:check`). IDE는 저장할 때 같은 결과를 내도록 맞춘다. IntelliJ 기본 서식(4칸 들여쓰기)은 구글 자바 스타일(2칸)과 달라서, 그대로 두면 CI에서 떨어진다.

| 할 일 | 방법 |
|---|---|
| 자바 플러그인 | Settings → Plugins → Marketplace에서 **google-java-format** 설치. 버전 **2.0.0.1**(CI의 google-java-format 2.0.0과 같은 판), IntelliJ 2025.1 이상 |
| 켜기 | Settings → Other Settings → **google-java-format Settings** → Enable, 스타일은 Default Google Java style |
| 저장할 때 맞추기 (선택) | Settings → Tools → Actions on Save → Reformat code 켜기 |
| 롬복 | 플러그인은 IntelliJ에 들어 있다. Settings → Build, Execution, Deployment → Compiler → Annotation Processors → **Enable annotation processing**이 켜져 있는지 확인(꺼져 있으면 IDE에만 빨간 줄이 생기고 Gradle 빌드는 된다). 쓰는 규칙은 `docs/rules/09` 2장 |
| 프론트 | Settings → Languages & Frameworks → JavaScript → **Prettier** → Automatic Prettier configuration, Run on save 켜기(`front/node_modules`의 Prettier를 씀) |

확인: 커밋 전에 `cd back && ./gradlew spotlessApply`, `cd front && npm run format`을 돌려도 바뀌는 파일이 없으면 IDE 설정이 맞다.

## 7. 로컬 실행 (모두 필수)

### 준비물

| 준비물 | 확인 | 왜 |
|---|---|---|
| JDK 25 (Temurin 권장) | `java -version` | 백엔드 빌드 기준 |
| Docker Desktop (켜 둔 상태) | `docker info` | 로컬 DB와 테스트(Testcontainers)가 모두 Docker로 뜬다 |
| Node 22 권장(20.19 이상이면 됨, CI는 22) | `node -v` | 프론트(Vite 8은 20.19 이상)와 AI 훅 |

### 실행 순서

```
# 1. 백엔드 (첫 실행은 DB 이미지를 받느라 1~2분)
cd back
./gradlew bootRun          # back/compose.yml의 PostgreSQL 18이 같이 뜨고 연결 정보가 자동으로 들어간다

# 2. 프론트 (다른 터미널)
cd front
npm ci                     # 처음 한 번, package-lock.json이 바뀌었을 때
npm run dev                # http://localhost:5173, /api는 백엔드(8080)로 넘어간다
```

- **화면은 늘 서버로 동작한다.** 서버 없이 브라우저 메모리로 돌던 목업 모드는 없앴다(#711). 화면을 볼 때는 `bootRun`을 먼저 띄운다. 서버에 아직 연결하지 않은 기능은 "아직 서버에 연결되지 않은 기능이에요"로 멈춘다(연결 목록은 `front/src/api/connected.ts`).

- **설정 파일을 만들 필요가 없다.** DB 주소·계정은 Spring Boot가 `compose.yml`에서 읽어 넣는다(`spring-boot-docker-compose`). `application-local.yml`은 만들지 않는다(`.gitignore`·비밀값 훅이 막는 파일이라 팀이 같은 설정을 나눌 수 없다).
- **데이터는 남는다.** 앱을 꺼도 DB 데이터는 Docker 볼륨(`homestamp_homestamp-db`)에 남는다. 처음부터 다시 하려면 `cd back && docker compose down -v`(볼륨까지 지움, 되돌릴 수 없음).
- **DB 컨테이너가 남아 있을 수 있다.** 앱을 강제로 끄면(터미널을 닫는 등) DB 컨테이너가 계속 떠 있다. 다음 `bootRun`이 그대로 다시 쓰니 문제는 없고, 끄고 싶으면 `cd back && docker compose stop`(데이터는 남음).
- **포트는 실행할 때마다 바뀐다.** 각자 PC의 5432와 부딪히지 않게 고정하지 않았다. IntelliJ Database 창이나 DBeaver로 열 때는 `cd back && docker compose port postgres 5432`로 확인한다(DB·계정·비밀번호 모두 `homestamp`). 이 비밀번호는 **로컬 전용**이라 공개 저장소에 있어도 된다: DB는 내 PC 안(`127.0.0.1`)에서만 접속을 받고 진짜 데이터가 없다. 운영 DB 비밀번호는 Parameter Store에만 둔다(`docs/rules/04` 6장).
- **테스트는 이 DB를 쓰지 않는다.** `./gradlew test`·`build`는 Testcontainers가 따로 DB를 띄운다(CI와 같음).

### 지금 알아 둘 것

- **프로필은 기본 `local`이다.** 다른 프로필로 띄우려면 환경 변수 `SPRING_PROFILES_ACTIVE`를 주거나(`SPRING_PROFILES_ACTIVE=test ./gradlew bootRun`) `--args='--spring.profiles.active=test'`를 붙인다. **프로필 없이 띄운 앱은 시작하지 않는다**(local·test·prod 중 하나가 있어야 하고, prod는 local·test와 함께 켤 수 없다).
- **문자는 로컬에서 보내지 않는다.** local·test는 가짜 발송기(`app.sms.mode=fake`)라 실제 문자가 가지 않는다. 운영(prod)은 첫 v0.2 배포 판이 `disabled`이고, 팀 내부 사용 판은 `solapi` + 범위 `team-only`(허용 목록의 팀원 번호로만 보냄)다(`docs/rules/04` 4-2). 받는 번호는 로컬 DB에 저장된 값을 그대로 읽는다(번호를 지어내지 않음).
- **API 문서(Swagger UI)는 로컬에서만 켜진다.** `bootRun`이 local 프로필로 떠서 http://localhost:8080/swagger-ui/index.html 에 열린다(운영에서는 꺼짐, `docs/rules/04` API 문서). 문서 주소는 local·test 프로필에서만 로그인 없이 열리고, `prod`가 켜지면 열리지 않는다.
- **화면에서 가입할 때 인증번호는 백엔드 로그에 나온다.** 로컬은 문자를 실제로 보내지 않는다. 프론트를 `npm run dev`로 띄워 가입하면, `bootRun` 터미널에 `[로컬 전용] 인증번호 123456 (받는 번호 010-****-5678)` 한 줄이 찍힌다. local 프로필로 띄웠을 때만 찍히고(`app.sms.log-code`, #248), test나 prod 프로필이 함께 켜져 있으면 설정을 켜도 찍히지 않는다. 받는 번호는 가린 형태로만 나온다. 프론트는 5173 포트여야 한다(아래 재발급의 `Origin` 검사. 5173이 이미 쓰이면 Vite가 5174로 띄우니 먼저 끈다).
- **로그인 API로 토큰을 받는다.** 가입한 회원의 이메일·비밀번호로 `POST /api/auth/login`을 부르면 본문에 액세스 토큰, `Set-Cookie`에 리프레시 쿠키(`refresh_token`, `Path=/api/auth/refresh`, 14일)가 온다. 액세스 토큰은 15분이다. 이메일·비밀번호가 맞지 않으면 어느 쪽이 틀렸든 `401 LOGIN_FAILED`다.
  ```
  curl -i -X POST http://localhost:8080/api/auth/login \
    -H "Content-Type: application/json" \
    -d '{"email":"seoyun@example.com","password":"homestamp123"}'
  # 본문 {"accessToken":"..."} → curl -H "Authorization: Bearer <accessToken>" http://localhost:8080/api/...
  # 재발급: curl -i -X POST http://localhost:8080/api/auth/refresh -H "Origin: http://localhost:5173" -b "refresh_token=<Set-Cookie 값>"
  ```
  - 재발급은 `Origin`이 `app.origin`(local은 `http://localhost:5173`)과 같아야 받는다. 화면에서는 브라우저가 쿠키와 Origin을 알아서 붙인다.
- **회원 없이 확인할 때는 개발용 토큰을 쓴다.** 서버는 실제 액세스 JWT만 받는다(`Bearer <회원 UUID>`는 401). 가입 없이 보호된 API만 빨리 불러 보려면 아래처럼 토큰을 만들어 요청 머리에 넣는다. 토큰이 없거나 맞지 않으면 `401 LOGIN_REQUIRED`다. 가입·로그인 같은 공개 API(06 4-1)와 가입 전 링크(`POST /api/public/**`), `/actuator/health`는 토큰 없이 열린다.
  ```
  cd back
  ./gradlew -q localAccessToken --args=0190b6c6-0000-7000-8000-000000000001   # 토큰 한 줄이 나온다(24시간)
  # 여러 명이면 UUID를 띄어 쓰거나 --args=--file=<경로>(한 줄에 UUID 하나). 받은 순서대로 한 줄에 토큰 하나(부하 시험 준비, infra/load)
  curl -H "Authorization: Bearer <위 토큰>" http://localhost:8080/api/...
  ```
  - 토큰은 local·test 고정 키(`application.yml`)로 서명한다. 서버가 `local`(기본)이나 `test` 프로필로 떠 있어야 받고, `prod`로 띄운 서버는 받지 않는다(프로필 없이는 서버가 시작하지 않는다). 이 도구는 test 소스에 있어 운영 jar에 들어가지 않는다.
  - 회원이 DB에 있는지는 보지 않는다. 회원 정보를 읽는 API는 `state.member`에 그 UUID의 행이 있어야 한다.
  - 테스트 코드에서는 이 도구 대신 `SecurityTestSupport.loginAs(회원 UUID)`를 쓴다(`mvc.perform(get(...).with(loginAs(id)))`, 같은 키로 만든 토큰).
    - `@SpringBootTest` + `@ActiveProfiles("test")`에서는 그대로 쓴다.
    - `@WebMvcTest`에서는 `AccessTokenConfig`와 `ClockConfig`를 `@Import`해야 한다.
  - 리프레시 쿠키는 주지 않는다. 재발급까지 확인하려면 위 로그인 API를 쓴다.
- **지표는 `monitoring` 프로필을 더했을 때만 본다(로컬 전용, #488).** 평소 `bootRun`에서는 꺼져 있다. 운영 서버에는 연결되지 않는다(`docs/rules/04` 11장).
  ```
  # 1. 백엔드를 monitoring 프로필과 함께 띄운다 → 지표: http://127.0.0.1:9091/actuator/prometheus
  cd back
  SPRING_PROFILES_ACTIVE=local,monitoring ./gradlew bootRun     # PowerShell: $env:SPRING_PROFILES_ACTIVE="local,monitoring"; ./gradlew bootRun

  # 2. Prometheus·Grafana (저장소 루트에서, 다른 터미널)
  docker compose -f infra/monitoring/local/compose.yaml up -d
  # Grafana http://localhost:3000 → HomeStamp 폴더의 "HomeStamp 로컬 앱" 대시보드 (로그인 없음)
  # Prometheus http://localhost:9090 → Status > Targets에서 homestamp-app이 UP인지 확인
  docker compose -f infra/monitoring/local/compose.yaml down          # 끄기(-v를 붙이면 쌓인 지표까지 지움)
  ```
  - Actuator는 관리 포트 `127.0.0.1:9091`에만 열리고 `health`·`prometheus`만 노출한다. 이 프로필에서는 `/actuator/health`도 9091로 옮겨 가 앱 포트(8080)에는 Actuator가 없다(평소 `local`은 지금처럼 8080). `prod`가 함께 켜지면 prod 설정(관리 포트 9091, 모든 주소에서 받음, 앱 포트에는 `/healthz`)이 쓰이고, `/actuator/prometheus`는 관리 포트로 온 요청만 로그인 없이 연다(04 11장 "수집 경로").
  - 대시보드는 `infra/monitoring/local/grafana/dashboards/`의 JSON이다. 화면에서 고친 것은 저장되지 않으니, 바꾸려면 JSON을 내보내 그 폴더에 커밋한다.
  - 같은 compose에 `postgres-exporter`가 있어 로컬 DB(`127.0.0.1:55434`, 바꾸려면 `PG_EXPORTER_DSN`)의 잠금·연결 상태를 모은다. Prometheus는 원격 쓰기를 받아 k6 결과(`-o experimental-prometheus-rw`)도 같은 대시보드에 그린다. 실행법은 `infra/load/README.md`
- **테이블은 Flyway가 만든다.** 앱이 뜰 때 `back/src/main/resources/db/migration`의 V 파일을 차례로 적용한다(`state`·`record`·`log` 스키마). 브랜치를 바꿔 V 파일이 달라지면 로컬 DB와 어긋날 수 있으니, 그때는 `cd back && docker compose down -v`로 지우고 다시 띄운다(되돌릴 수 없음).

## 문제가 생기면

| 증상 | 해결 |
|---|---|
| `gh: command not found` | IDE를 완전히 껐다 켠다. 급하면 전체 경로로 실행 (Windows: `"/c/Program Files/GitHub CLI/gh.exe"`) |
| 훅이 안 막는다 | `node -v` 확인 → Claude는 `/hooks`, Codex는 훅 신뢰 상태 확인 → AI 세션을 새로 시작 |
| 막으면 안 되는 명령이 막힌다 | 직접 터미널에서 실행하고, 훅 오탐으로 이슈를 올린다 |
| `npm run format:check`가 거의 모든 파일에서 떨어지거나, `git status`에 줄 끝만 바뀐 파일이 생긴다 (Windows) | 루트 `.gitattributes`(#238)가 들어오기 전에 받은 파일이 CRLF로 남아 있다. 바꾼 것을 모두 커밋하거나 `git stash`로 치운 뒤, Git Bash에서 저장소 루트로 가서 `git ls-files -z \| xargs -0 rm -f && git checkout -- .`로 한 번 다시 꺼낸다(git이 관리하는 파일만 지우고 다시 받는다). `git ls-files --eol`에서 `back/gradlew.bat`만 `w/crlf`면 맞다. worktree마다 따로 한다 |
| IDE에서 맞췄는데 `spotlessCheck`가 떨어진다 | google-java-format 플러그인 버전이 2.0.0.x인지 확인. 그래도 다르면 `./gradlew spotlessApply`로 맞추고, `docs/rules/04` 17장 "서식 기준"의 cleanup 시험 결과를 확인 |
| google-java-format 플러그인이 시작할 때 오류를 낸다 | 플러그인 안내에 있는 `--add-exports` 줄을 Help → Edit Custom VM Options에 넣고 IntelliJ를 다시 켠다 |
| 실행하면 `No Docker Compose file found in directory`로 떨어진다 | 작업 폴더가 저장소 루트다. `bootRun`으로 띄우거나, IntelliJ 실행 설정의 Working directory를 `back/`으로 |
| 시작하자마자 `활성 프로필(local·test·prod)이 없어 시작하지 않는다` | 프로필이 비었다. `bootRun`으로 띄우거나 실행 설정에 `SPRING_PROFILES_ACTIVE=local` |
| 시작하자마자 `문자 방식(app.sms.mode)…` | 문자 방식 값이 없거나 틀렸다. local·test는 `application.yml`이 `fake`로 정하므로, 실행 설정에서 `app.sms.mode`를 덮어쓰지 않았는지 본다. prod에서 `fake`는 막혀 있다 |
| Swagger·API가 로그인 화면이나 401만 준다 | 지금 브랜치에 보안 뼈대(#80)가 없을 수 있다. 오래된 브랜치면 dev를 합치고 다시 띄운다. dev에서는 local 프로필이면 Swagger가 로그인 없이 열리고, API는 위 "개발용 토큰"(`./gradlew localAccessToken`)으로 만든 `Authorization: Bearer <토큰>`으로 부른다 |
| `bootRun`이 `Failed to configure a DataSource`로 떨어진다 | Docker Desktop이 켜져 있는지(`docker info`) 확인. IntelliJ에서 실행했다면 작업 폴더가 `back/`인지 확인(`compose.yml`을 그 폴더에서 찾는다) |
| `bootRun`이 Docker Compose 오류로 떨어진다 | `cd back && docker compose up postgres`로 직접 띄워 오류 메시지를 본다. 이미지 받기 실패면 네트워크, 볼륨 오류면 `docker compose down -v`로 지우고 다시 |
| 화면에서 `/api` 요청이 404·연결 거부 | 백엔드(`bootRun`)가 떠 있는지, 프론트를 `npm run dev`로 띄웠는지 확인(프록시는 개발 서버에서만) |
