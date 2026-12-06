# ADR-16 홈·알림·화면 문구

- 상태: 채택 (중간에 바뀐 결정 1줄 포함)
- 결정 시기: 2026-11-12 ~ 2026-12-04
- 묶은 결정: `decisions.md` 24줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

사용자는 "지금 내가 답할 것"을 먼저 봐야 한다. 서버 상태 이름을 그대로 보이면 이해하기 어렵다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 서버가 문구까지 내려준다† | 문구 하나 바꾸는 데 백엔드 배포가 필요하다 |
| 서버는 코드(`nextStep`·주제)를 주고 문구는 화면이 고른다 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

홈은 맨 위 층(`respond`)에서 여러 도메인 값을 모아 만든다. PWA는 서비스 워커 없이(`display: browser`) 지난 상태를 캐시로 보여 주지 않는다. 홈은 확인 카드와 "다음 할 일" 한 줄에 집중한다.

## 이유

화면 테스트 피드백(호실 카드에 묻혀 다음 할 일이 안 보임)을 백엔드 변경 없이 바로 반영하려고.

## 대가와 한계

화면과 서버의 판단이 어긋나지 않게 버튼 가능 여부는 서버 `availableActions`로 받는다(ADR-04).

## 근거

`08-화면-기본-틀.md`, 테스트 피드백 PR(#663·#892·#950)

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-27 [364줄](../decisions.md?plain=1#L364): (2026-11-27 약관 확인 전 막지 않는 주소 결정을 바꿈) 알림 읽음 POST /api/me/notifications/{id}/read(NOTI-7)도 막지 않는다. 번호 변경 POST /api/me/phone은 막는다

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | PWA는 display: browser, 서비스 워커 없음 | [45](../decisions.md?plain=1#L45) |
| 2026-11-13 | 화면 부품 표기는 shadcn(Base UI)로 쓴다 | [71](../decisions.md?plain=1#L71) |
| 2026-11-17 | 홈(GET /api/me/home)은 D가 respond(맨 위 층)에서 조립한다. 07 홈 틀(1인-일)을 B에서 D로 옮긴다 | [162](../decisions.md?plain=1#L162) |
| 2026-11-25 | 가입 확인 항목 세 개의 문구 판(ageTextVersion·termsTextVersion·privacyNoticeTextVersion)은 프론트가 모두 v1로 보내고, 판을 정식으로 관리하는 일… | [245](../decisions.md?plain=1#L245) |
| 2026-11-26 | 홈(S-03)의 호실 영역은 지금 보는 호실 카드 하나만 보여 주고("사는 집" / "관리하는 호실" 목록을 뺌), 다른 호실은 옆 메뉴·상단 바의 호실 고르기와 [전체 ○곳]에서 고른다 | [263](../decisions.md?plain=1#L263) |
| 2026-11-27 | (2026-11-25 문구 판 두 줄의 "CONS-4에서 한다"를 정함) 지금 문구 판은 서버 설정값 terms.version.age14·terms·privacy-notice·share-conse… | [347](../decisions.md?plain=1#L347) |
| 2026-11-27 | 처리방침이 바뀌었을 때의 서비스 안 알림(CONS-4c)은 #116의 D 공통 계약(주제·InfoCommand·저장)을 따르고 CONS-4에서 따로 만들지 않는다. 처리방침 판 설정값도 그때 더한다 | [350](../decisions.md?plain=1#L350) |
| 2026-11-27 | (2026-11-27 약관 확인 전 막지 않는 주소 결정을 바꿈) 알림 읽음 POST /api/me/notifications/{id}/read(NOTI-7)도 막지 않는다. 번호 변경 POST /… | [364](../decisions.md?plain=1#L364) |
| 2026-11-28 | 약관 다시 확인 화면: 메뉴는 S-18 설정 화면이 생기기 전까지 "내 계정" 창에 둔다. 403 TERMS_UPDATE_REQUIRED로 확인 창을 연 뒤 확인해도 거절됐던 요청은 자동으로 다시… | [369](../decisions.md?plain=1#L369) |
| 2026-11-28 | DUPLICATE_PAYMENT 응답(409)에는 code 외에 duplicateOf(기존 지불 ID)와 similar를 싣는다. similar = false면 상대의 확인 전 기록(1a)이라 화… | [378](../decisions.md?plain=1#L378) |
| 2026-11-28 | 서비스 안 알림(U3-1, #116)은 state.in_app_notification에 저장하고(부르는 업무 트랜잭션에 참여만, 문구 저장 없음, 주제 topic은 V16 CHECK), 만료(ex… | [414](../decisions.md?plain=1#L414) |
| 2026-11-30 | rebase가 무엇이든 내리면(head가 바뀌면) ProposalStateStore.saveRebased가 두 당사자에게 InAppTopic.REPAIR_TOTAL_CHANGED(INFO, 호실 … | [442](../decisions.md?plain=1#L442) |
| 2026-11-29 | 처리방침 변경 알림 주제는 PRIVACY_POLICY_CHANGED(서비스 안내, 계정 알림, 호실·대상·요청 ID 없음, 묶지 않음)다. 이 주제를 더하는 V 파일은 #499(REQUEST_UN… | [485](../decisions.md?plain=1#L485) |
| 2026-11-30 | (통합 검증 결함, v0.1 목록 500) 서비스 안 알림의 topic·target_kind는 엔티티가 원본 글자로 읽고(topicCode·targetKindCode), 이 앱이 아는 값만 get… | [495](../decisions.md?plain=1#L495) |
| 2026-11-30 | 홈은 "지금 보는 호실" 카드를 두지 않는다. 호실 이름·사는 상태·상대 연결은 머리말 한 줄, "다음 할 일"은 확인 카드 바로 아래에 문장 + 그 화면으로 가는 버튼 하나(할 일이 없거나 읽기… | [527](../decisions.md?plain=1#L527) |
| 2026-12-01 | (#711, 2026-11-27 화면 이미지 줄의 "실제 API 모드" 설정을 바꿈) 화면은 목업 모드 없이 늘 서버(HTTP)로 동작한다. VITE_API_MODE와 src/api/mock/을 … | [558](../decisions.md?plain=1#L558) |
| 2026-12-01 | (#471, A 7302831215) WaitQuery가 주는 RequestView에 요청 ID(requestId)를 더하고, 홈 toAnswer 줄도 그 ID를 준다. 화면은 그 줄을 그린 뒤에… | [573](../decisions.md?plain=1#L573) |
| 2026-12-02 | (#801, D 계약 06 4-2, 팀 확인은 PR 리뷰) 알림 목록 GET /api/me/notifications도 홈 toAnswer와 같은 parent(진행 기록·지불 → 상위 수리 건)를 … | [603](../decisions.md?plain=1#L603) |
| 2026-12-02 | (#778, C 7332781665) 수리 목록 카드의 처리 완료 건 "고침 · 수리비 정리 남음"/"끝남"은 서버 홈 moneyLeft(06 4-2)에 그 수리 건이 있는지로 고른다. 그 호실을… | [611](../decisions.md?plain=1#L611) |
| 2026-12-02 | (#537, A 7333005172 합의) 호실 상세(GET /api/rooms/{id})가 정산 자동 마감 예정 시각 autocloseDueAt을 준다. 값은 room_record.autoclo… | [617](../decisions.md?plain=1#L617) |
| 2026-12-02 | (#537, A 7333005172 합의) 호실 상세(GET /api/rooms/{id})가 정산 자동 마감 예정 시각 autocloseDueAt을 준다. 값은 room_record.autoclo… | [619](../decisions.md?plain=1#L619) |
| 2026-12-02 | (#537) 정산 자동 마감 예고(AUTOCLOSE_SOON) 알림의 [다시 공유하기]는 알림 목록이 설정 공유 내역(GET /api/me/sharing)의 그 호실 availableActions… | [621](../decisions.md?plain=1#L621) |
| 2026-12-02 | (#794) 홈의 확인 요청과 호실 상태별 행동을 한 할 일 영역에 모으고, 수리 현황은 남은 수리 건수와 최근 수리 최대 두 건으로 요약한다. 수리 상세는 하자 기록·수리비·진행·이력 탭으로 내… | [624](../decisions.md?plain=1#L624) |
| 2026-12-04 | (03 926 공유 중단 결과 알림, OPS-6 #924) 알림의 "다른 의견은 권리 요청 창구로 10일 안에 답"을 "다른 의견은 개인정보·권리 요청 안내의 창구로 보낸다"로 고치고, 결과 통지… | [641](../decisions.md?plain=1#L641) |
