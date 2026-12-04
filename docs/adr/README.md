# 설계 결정 기록 (ADR)

> `decisions.md`의 결정 한 줄 한 줄을 주제별로 묶어 "왜 이렇게 만들었나"를 한 장씩 풀어 쓴 것이에요. 결정의 원본은 여전히 `decisions.md`이고, 이 폴더는 그 색인이자 설명이에요.

## 이 폴더를 읽는 법

- 장마다 **맥락 → 고려한 선택지 → 결정 → 이유 → 대가와 한계 → 근거 → 바뀐 결정 → 관련 결정 전체** 순서예요.
- 2026-12-04에 결정이 끝난 뒤 회고로 정리했어요. 당시 비교 기록이 없는 대안에는 †를 붙였어요.
- 새 결정은 지금처럼 `/decide`로 `decisions.md`에 한 줄 더해요. ADR은 주제가 새로 생기거나 결정이 크게 바뀔 때 고쳐요.

## 결정이 흩어지지 않게 한 흐름

```mermaid
flowchart LR
  A[회의·이슈·PR 리뷰·AI와 대화] -->|정한 것| B["/decide 스킬"]
  B --> C[decisions.md 한 줄<br/>날짜·결정·이유]
  C -->|같은 PR| D[규칙 문서 06 기준<br/>03·05·08·09]
  D --> E[doc-check·doc-sync 스킬<br/>문서끼리 어긋난 곳 찾기]
  C --> F[ADR 21장<br/>주제별 색인·설명]
  G[AI 실수] --> H[failure-memory.md] --> I[훅·AGENTS.md 규칙]
```

- 결정은 코드와 **같은 PR**에 들어가 같이 리뷰돼요. 바뀐 결정은 지우지 않고 "(○○ 결정을 바꿈)"을 단 새 줄로 남겨요.
- 여러 PR이 표 끝에 줄을 더해 생기는 충돌은 `.gitattributes`의 `merge=union`이 풀어요.
- Claude·Codex 모두 `AGENTS.md` 하나를 읽고, 작업 전에 `failure-memory.md`를 읽어요.

## 숫자로 보기 (2026-12-04)

| 항목 | 값 |
|---|---|
| `decisions.md` 결정 | 624줄 (2026-11-05 ~ 12-04, 똑같은 줄 8개 포함) |
| 그중 이전 결정을 바꾼 줄 | 20줄 |
| 늘 지키는 원칙 | 9개 |
| ADR | 21장 |
| 결정이 가장 많았던 날 | 2026-11-30 81줄, 2026-12-01 65줄, 2026-11-26 55줄 |
| AI 실수 기록 | 16건 (`failure-memory.md`) |
| 팀 스킬·훅 | 스킬 9개, 훅 4개 + 테스트 |

## 목록

| ADR | 주제 | 결정 줄 | 바뀐 줄 | 핵심 |
|---|---|---:|---:|---|
| [01](01-scope-and-principles.md) | 범위와 늘 지키는 원칙 | 7 | 0 | 세입자(핵심)와 집주인(보조) 두 당사자만, 판정·송금·외부 OCR/CDN/분석 도구·주민등록번호 없이, MVP 세 기능(호… |
| [02](02-append-only-records.md) | 행동 기록만 쌓고 고칠 때도 새 기록으로 | 12 | 0 | 기록 수정·삭제 API를 두지 않는다 |
| [03](03-hash-chain.md) | 해시 체인으로 위변조 감지 | 16 | 0 | 호실마다 행동 번호와 이전 해시를 잇는 체인을 둔다 |
| [04](04-action-pipeline-room-lock.md) | ActionPipeline 하나로 상태 바꾸기·호실 잠금·멱등 | 17 | 2 | 상태를 바꾸는 요청은 모두 ActionPipeline.executeAll을 지난다 |
| [05](05-table-kinds-and-db-grants.md) | 테이블 A·B·C와 Flyway·DB 권한 | 14 | 0 | A·B는 UPDATE·TRUNCATE를 거절하고, DELETE는 소유자 권한과 purge 플래그가 함께 있어야 한다 |
| [06](06-domain-packages-and-ports.md) | 도메인 패키지와 포트로 경계 나누기 | 9 | 0 | 도메인별 패키지, 안은 controller/dto/service/entity/rule/repository |
| [07](07-transactional-outbox.md) | 통지는 아웃박스로, 문자는 결과까지 확인 | 58 | 4 | 통지는 기록과 같은 트랜잭션에서 아웃박스 줄로 넣고 작업자가 보낸다 |
| [08](08-waiting-has-an-end.md) | 기다림에는 끝이 있다: 응답 요청·혼자 진행 | 50 | 1 | 응답은 기록마다 respond 하나(맞아요 / 아니에요·더 필요해요) |
| [09](09-sharing-stop-withdrawal-visibility.md) | 공유 중단·다시 공유·탈퇴와 보이는 범위 | 60 | 2 | 공유를 그만둔 사람은 나만 보는 기록만 남기고 공동 절차에서 빠진다(이사·거주 종료 답은 예외) |
| [10](10-repair-two-lines.md) | 수리 건 두 줄 상태와 하자·진행 상황 | 21 | 0 | 수리 시작은 누구든 언제든, 종료는 상대 확인(또는 정해진 경우 혼자) |
| [11](11-money-by-agreement.md) | 돈: 지불·수리비 부담·정산은 합의로만 | 68 | 2 | 돈은 제안과 합의로만 정한다 |
| [12](12-inspection-lock.md) | 입주·퇴거 점검은 양쪽 확인으로 잠금 | 27 | 0 | 빠뜨린 하자는 새 항목으로 더하고 더하지 않은 쪽이 확인한다 |
| [13](13-photos-s3.md) | 사진은 S3에, 지울 때는 DB 키로만 | 48 | 0 | 앱 역할에 photos/ 목록 권한을 주지 않는다 |
| [14](14-auth-and-privacy.md) | 인증·회원·개인정보 보호 | 32 | 0 | 비밀번호는 BCrypt, 리프레시 토큰은 HMAC으로 회전하고 재사용될 때만 묶음을 지운다 |
| [15](15-room-as-unit.md) | 관리 단위는 호실: 호실·초대·부위·거주 종료 | 59 | 2 | 관리 단위는 호실이다(원칙 6) |
| [16](16-home-and-screen-wording.md) | 홈·알림·화면 문구 | 24 | 1 | 홈은 맨 위 층(respond)에서 여러 도메인 값을 모아 만든다 |
| [17](17-download-and-timeline.md) | 내려받기·경과로 기록을 다시 보기 | 5 | 0 | 내려받기(download)와 경과(timeline)는 같은 ActionVisibility·ActionPhotos를 쓴다 |
| [18](18-infra-single-ec2.md) | 인프라·배포·운영 접근 | 46 | 2 | 비밀값은 EC2 역할 + Parameter Store, CI는 OIDC |
| [19](19-measure-then-fix.md) | 성능은 재고 고친다 | 2 | 0 | DB 연결에 잠금 대기 3초·문장 15초 제한을 건다 |
| [20](20-collaboration-docs-ai-harness.md) | 협업 규칙·문서 기준·AI 하네스 | 37 | 4 | 정한 것은 /decide 스킬로 decisions.md 맨 아래에 한 줄(날짜·결정·이유)로 남기고, 바뀌면 지우지 않고 "… |
| [21](21-api-error-contract.md) | API 계약과 오류 응답 | 4 | 0 | 예상 못 한 예외는 500 INTERNAL_ERROR, Spring이 직접 처리하는 예외도 상태에 맞는 code를 준다 |

## 정리하다 찾은 것

- `decisions.md`에 똑같은 줄이 두 번 들어간 곳이 8줄 있어요(`merge=union`이 양쪽 줄을 모두 남긴 흔적으로 보여요). ADR 표에는 "중복"으로 표시했고 `decisions.md`는 고치지 않았어요: 96줄(= 84줄), 97줄(= 85줄), 98줄(= 86줄), 99줄(= 87줄), 100줄(= 88줄), 101줄(= 89줄), 237줄(= 232줄), 549줄(= 537줄)
