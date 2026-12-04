# ADR-04 ActionPipeline 하나로 상태 바꾸기·호실 잠금·멱등

- 상태: 채택 (중간에 바뀐 결정 2줄 포함)
- 결정 시기: 2026-11-12 ~ 2026-11-29
- 묶은 결정: `decisions.md` 17줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

임대인·세입자가 같은 호실 기록을 동시에 바꿀 수 있다. 버튼마다 잠금·멱등·행동 기록·상태 저장 순서를 각자 쓰면 빠뜨리기 쉽고, 해시 체인 번호에 빈틈이 생기면 안 된다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 도메인 서비스마다 `ActionWriter`를 직접 부른다 | 잠금·멱등·`apply`·기록 순서를 버튼마다 써야 해 빠뜨리기 쉬움(11-16 기록) |
| Redis 분산 락† | 서버가 하나 늘고, 우리 요청 패턴(호실당 2명)에서는 충돌이 드물다 |
| 상태를 바꾸는 모든 요청을 `ActionPipeline` 하나로: 호실 행 잠금 → 호실 단위 거절 → 멱등 확인 → 규칙 → 저장·기록 | **채택** |
| 잠그기 전에 읽은 호실 상태를 도메인에 넘긴다 | 잠금을 기다리는 사이 정산 완료·공유 중단이 끼어들어 옛 값으로 판단(#57 리뷰) |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

상태를 바꾸는 요청은 모두 `ActionPipeline.executeAll`을 지난다. pipeline이 트랜잭션 경계를 맡고, 호실 기록 행을 잠근 뒤 읽은 값으로만 판단한다. 멱등 키(`Idempotency-Key`)가 같으면 처음 결과를 다시 돌려준다. 조회의 `availableActions`도 실제 요청과 같은 함수로 계산한다.

## 이유

규칙을 문서로만 지키게 하면 도메인마다 순서를 어긴다. 구조로 막으면 새 기능도 같은 길로만 기록을 남긴다.

## 대가와 한계

한 호실의 쓰기는 한 줄로 선다(초당 약 50건에서 막힘). 쓰기 API에 요청 수 제한이 없어, 한 계정이 같은 호실에 스크립트로 몰아 보내면 연결 풀을 잡아 다른 호실도 느려진다(기록만 하고 고치지 않음).

## 근거

`infra/load/README.md` 12/02: 동시 쓰기 15,278건 = 행동 15,278개, 같은 키 동시 1,459쌍 모두 행동 하나, `TRY_AGAIN` 0건 / 현실 부하 400호실(800명) 쓰기 p95 481ms·실패 0% / 정상 사용 범위(VUS 5) 몰림 p95 133ms

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-17 [158줄](../decisions.md?plain=1#L158): (2026-11-17 결정을 바꿈) 도메인은 RoomAccess를 바꿔 넘기지 않는다. action에 RoomGateReader.lockAndRead(호실 기록 ID, Actor)를 두고 room이 구현해, pipeline이 호실 기록 행을 잠근 뒤…
- 2026-11-18 [173줄](../decisions.md?plain=1#L173): (2026-11-16 결정을 바꿈) pipeline 호실 단위 거절은 정산 완료 → 거주 종료(REGISTER만, ROOM_ENDED) → 합류 전 기록(JOINED_RECORD) → 본인 공유 중단 순서로 보고, 공유를 그만둔 사람은 ActionT…

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | 같은 멱등 키로 다시 오면 처음 성공과 같은 코드 + 현재 상태 + Idempotent-Replayed. 키를 다른 내용에 쓰면 422 | [43](../decisions.md?plain=1#L43) |
| 2026-11-13 | 퇴거 점검 마침은 작성자만, 지불 중복은 상대의 확인 전 기록이면 막고 30일 안 비슷한 기록이면 묻고 남길 수 있게, 멱등 재요청은 처음과 같은 상태 코드로 | [78](../decisions.md?plain=1#L78) |
| 2026-11-16 | 상태를 바꾸는 모든 요청은 ActionPipeline.executeAll 하나로 처리한다(행동 하나면 execute 바로가기). 각 도메인은 XxxState·XxxTransitions·XxxSta… | [125](../decisions.md?plain=1#L125) |
| 2026-11-18 | action에 request_id(요청마다 서버가 만든 UUID v7, FK 없음)를 더해 한 요청의 행동을 묶는다(V3). 다시 온 요청은 첫 행동을 (주체, 키)로 찾고 나머지를 request… | [135](../decisions.md?plain=1#L135) |
| 2026-11-17 | ActionPipeline은 B 초안(11/16) 모양을 따른다: 입구 executeAll(ActionBatch)와 바로가기 execute(ActionCommand, StateStore, Tran… | [157](../decisions.md?plain=1#L157) |
| 2026-11-17 | (2026-11-17 결정을 바꿈) 도메인은 RoomAccess를 바꿔 넘기지 않는다. action에 RoomGateReader.lockAndRead(호실 기록 ID, Actor)를 두고 room… | [158](../decisions.md?plain=1#L158) |
| 2026-11-17 | 트랜잭션 경계는 ActionPipeline이 맡는다. 도메인 서비스는 pipeline 바깥에 @Transactional을 두지 않고, 같은 키가 동시에 와 제약에 걸리면 pipeline이 되돌린 … | [165](../decisions.md?plain=1#L165) |
| 2026-11-17 | 호실을 만드는 요청(CREATE_ROOM)은 ActionBatch.newRoom으로 연다. 잠금·공통 거절을 건너뛰고, 저장이 돌려준 새 호실의 첫 행동(room_seq 1)으로 남긴다 | [166](../decisions.md?plain=1#L166) |
| 2026-11-17 | pipeline 대상은 행동 기록을 남기는 요청(06 4-0 Idempotency-Key 필수)이다. apply의 입력은 ActionEntry.payload로 받고 도메인은 payloadAs(자기… | [167](../decisions.md?plain=1#L167) |
| 2026-11-17 | 미리 아는 조건은 ActionStep.when(잠근 뒤 읽은 상태로 판단, 거짓이면 그 단계를 기록 없이 건너뜀)으로, 단계 도중에 생기는 서버 기록은 ActionFollowUps.add(같은 호… | [168](../decisions.md?plain=1#L168) |
| 2026-11-18 | (2026-11-16 결정을 바꿈) pipeline 호실 단위 거절은 정산 완료 → 거주 종료(REGISTER만, ROOM_ENDED) → 합류 전 기록(JOINED_RECORD) → 본인 공유 … | [173](../decisions.md?plain=1#L173) |
| 2026-11-19 | StateStore.save와 그 안에서 동기로 도는 리스너는 이 요청의 행동 시각·request_id를 ActionRequestContext로 읽는다(pipeline이 save를 부르는 동안에만… | [198](../decisions.md?plain=1#L198) |
| 2026-11-24 | 상세 조회의 availableActions는 실제 요청과 같은 함수로 계산한다: 호실 단위 거절은 RoomGate.rejection(type)(pipeline 3단계와 같은 함수), 도메인 규칙은… | [224](../decisions.md?plain=1#L224) |
| 2026-11-25 | pipeline 요청에 붙이는 현재 접근 검증은 ActionBatch.accessCheck(한 요청에 하나, 두 번 붙이면 개발 오류)다. 접근 검증이 붙은 요청은 호실을 잠근 뒤 멱등 조회보다 … | [243](../decisions.md?plain=1#L243) |
| 2026-11-27 | POST /api/me/agreements는 {acknowledgements: [{kind, textVersion}]}를 받아 200 + 내 정보를 준다. 이미 그 판으로 확인한 항목은 줄을 더하… | [351](../decisions.md?plain=1#L351) |
| 2026-11-28 | 호실의 SETTLED는 정산 행동(CONFIRM_FINISH·FINISH_ALONE·AUTOCLOSE)의 결과로 본다. 판단은 SettlementTransitions, 행 쓰기는 RoomSettl… | [409](../decisions.md?plain=1#L409) |
| 2026-11-29 | 초대·연결·번호 고쳐 다시 초대의 공유 동의 문구 판은 pipeline의 처음 실행 검사(ActionBatch.firstRunCheck)에서 지금 판과 맞춰 보고, 다르면 VERSION_CONFL… | [419](../decisions.md?plain=1#L419) |
