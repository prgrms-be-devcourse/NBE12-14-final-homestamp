# ADR-06 도메인 패키지와 포트로 경계 나누기

- 상태: 채택
- 결정 시기: 2026-11-12 ~ 2026-12-02
- 묶은 결정: `decisions.md` 9줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

네 사람이 도메인을 나눠 동시에 만든다. 도메인끼리 서로 부르면 순환 의존이 생기고, 같은 뜻의 타입이 도메인마다 생긴다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 전역 계층형 패키지(`controller`/`service`/`repository`)† | 도메인 경계가 안 보이고 누구 코드인지 흐려진다 |
| 도메인별 패키지 + 부르는 방향(위→아래) + 다른 도메인은 ID·포트로만 + ArchUnit 검사 | **채택** |
| 도메인 안을 `api/application/domain/infra` 네 층으로 | 팀에 낯설고 `domain`이 업무 도메인과 말이 겹쳐 6폴더로 바꿈(11-16) |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

도메인별 패키지, 안은 `controller/dto/service/entity/rule/repository`. 아래층이 위층을 알아야 할 때는 아래층이 포트 인터페이스를 두고 위층이 구현한다. 여러 도메인이 쓰는 enum·DTO는 `global/common`. 롬복은 세 가지만 허용한다.

## 이유

순환 의존과 동시 수정 경합을 사람의 주의가 아니라 테스트로 막으려고.

## 대가와 한계

포트 인터페이스가 많아지고(11/29 기준 32개) 한 번 더 건너 부른다.

## 근거

`docs/rules/09-프로젝트-구조.md`, ArchUnit 테스트, `.github/CODEOWNERS`

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | 패키지 이름: record → action, money → payment·settlement, waiting+notify → notification, photo는 그대로. 확인 기록 테이블은 me… | [49](../decisions.md?plain=1#L49) |
| 2026-11-12 | 패키지는 도메인별(+ correction, respond), 의존은 위→아래, 다른 도메인은 ID로만 참조, ArchUnit으로 검사. 모든 행동은 호실 행을 먼저 잠금 | [50](../decisions.md?plain=1#L50) |
| 2026-11-16 | 도메인 안 폴더를 api/application/domain/infra 네 층에서 controller/dto/service/entity/rule/repository 여섯 폴더로 바꾼다. 엔티티는 e… | [124](../decisions.md?plain=1#L124) |
| 2026-11-16 | 두 도메인 이상이 같은 뜻으로 쓰는 enum·요청 DTO(Answer·AckState·ClosedReason·RespondRequest·ReasonRequest 등)는 global/common, … | [126](../decisions.md?plain=1#L126) |
| 2026-11-17 | 기록 대상 종류 TargetKind는 global/common에 두고 ActionTarget과 notification의 요청 대상이 같이 쓴다 | [160](../decisions.md?plain=1#L160) |
| 2026-11-18 | 롬복을 쓰되 @Getter·@NoArgsConstructor(access = PROTECTED)·@RequiredArgsConstructor만 허용하고, @Setter·@Data·@EqualsAn… | [182](../decisions.md?plain=1#L182) |
| 2026-11-19 | 도메인은 member를 불러 가린 이름을 읽는다(member ← 모두, 09 3장, MemberQueryService). notification은 member를 부르지 않고 가린 이름(문자 본문 … | [184](../decisions.md?plain=1#L184) |
| 2026-11-23 | app.origin이 http(s)://host[:port] 모양이 아니면(끝의 /, 경로, 쿼리, 기본 포트 https의 443·http의 80, 대문자 host 등) 앱이 시작하지 않는다 | [205](../decisions.md?plain=1#L205) |
| 2026-12-02 | (#537 D) 자동 마감 작업자는 global/scheduler가 아니라 settlement(AutocloseWorker·AutocloseScheduler)에 둔다. 마감은 autoclose:<… | [610](../decisions.md?plain=1#L610) |
