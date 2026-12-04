# ADR-15 관리 단위는 호실: 호실·초대·부위·거주 종료

- 상태: 채택 (중간에 바뀐 결정 2줄 포함)
- 결정 시기: 2026-11-12 ~ 2026-12-03
- 묶은 결정: `decisions.md` 59줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

같은 사람이 호실마다 세입자도 되고 집주인도 된다. 권한·잠금·기록·정산을 무엇 단위로 묶을지 정해야 했다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 회원(계정) 단위† | 한 사람이 여러 역할이라 권한이 섞인다 |
| 호실 단위: 가입 때가 아니라 호실을 만들 때 쪽을 고른다 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

관리 단위는 호실이다(원칙 6). 잠금·해시 체인·보이는 범위 모두 호실마다다. 주소는 법정동 코드와 별칭만 저장한다. 초대는 링크 포트(`InviteLinks`)로, 부위는 6구역 29개 기본 목록으로 시작한다. 거주 종료 전에 초대받은 상대는 정산 완료 전까지 연결할 수 있다.

## 이유

"서울시"·"서울특별시"처럼 글자가 갈리면 같은 집을 못 찾는다. 이사 나갈 때가 보증금 정산을 함께 확인할 때라 연결을 막으면 혼자 정산하게 된다.

## 대가와 한계

호실을 넘는 기능(여러 호실 홈)은 호실마다 읽어 묶어야 한다(ADR-19의 N+1이 여기서 나왔다).

## 근거

원칙 6, `06` ROOM 장, 법정동코드 전체자료(Flyway)

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-17 [138줄](../decisions.md?plain=1#L138): (2026-11-11 결정을 바꿈) 공유를 그만둔 사람은 나만 보는 기록(진행 상황·사진)만 남기고 확인·고치기·제안·돈 기록·상태 변경·초대는 하지 않는다. 예외는 세입자 측 [이사했어요]와 거주 종료 요청 보내기·답하기
- 2026-11-25 [259줄](../decisions.md?plain=1#L259): 거주 중 초대 링크는 notification의 포트 InviteLinks로 만들고 닫는다(link가 구현, room이 pipeline save 안에서 같은 트랜잭션으로 부름). issueInvite(호실, 받는 자리, 기록 또는 null, 초대한 회…

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | 연결 전 상대에게는 돈 확인 요청을 보내지 않고 혼자 기록. 링크에는 돈이 있다는 것만 | [38](../decisions.md?plain=1#L38) |
| 2026-11-13 | 거주 종료가 되는 트랜잭션에서 열린 하자 확인·진행 상황 묻기·상황 변화 확인은 "거주 종료로 닫힘"(ROOM_ENDED)으로 닫는다 | [94](../decisions.md?plain=1#L94) |
| 2026-11-13 | 호실 주소는 법정동 코드(region_code)와 별칭만 저장하고, 코드표 region은 법정동코드 전체자료로 Flyway에 넣는다(외부 주소 API 없음, 없어진 동은 active=false) | [95](../decisions.md?plain=1#L95) |
| 2026-11-13 | 상대가 없는 호실은 수리 건마다 표시하지 않고 호실 맨 위에 한 번 "혼자 기록하고 있어요 · [상대 초대하기]"로 보인다(08 8장 기준, 06 ROOM-7a·사용자 말 표를 맞춤) | [102](../decisions.md?plain=1#L102) |
| 2026-11-16 | 링크 무효 시각·사유는 함께 기록하고 이후 둘 다 바꾸지 않는다. 사유는 REINVITED/CONNECTED/RESIDENCE_ENDED/ISSUER_WITHDRAWN/SHARING_STOPPED… | [118](../decisions.md?plain=1#L118) |
| 2026-11-16 | 정산 항목의 부위는 수동 항목만 저장하고 수리 건 후보는 원래 수리 건의 부위를 따른다. 묶음 알림의 group_key·group_count는 함께 존재하고 일반 알림에서는 둘 다 비운다 | [123](../decisions.md?plain=1#L123) |
| 2026-11-17 | (2026-11-11 결정을 바꿈) 공유를 그만둔 사람은 나만 보는 기록(진행 상황·사진)만 남기고 확인·고치기·제안·돈 기록·상태 변경·초대는 하지 않는다. 예외는 세입자 측 [이사했어요]와 거… | [138](../decisions.md?plain=1#L138) |
| 2026-11-18 | 거주 종료가 되는 트랜잭션에서 양쪽에 거주 종료 안내 서비스 안 알림을 하나 만든다(문자 없음). 내용은 거주 종료 사실·날짜, 정산을 마무리한다는 것, 받는 사람이 요청했다가 닫힌 확인 건수, … | [151](../decisions.md?plain=1#L151) |
| 2026-11-19 | 링크 열람(LINK_VIEW)에는 호실 상태 허용 표시를 달지 않는다. 링크 열람(links/view)은 호실이 정산 완료·합류 전 기록이면 link가 pipeline을 부르기 전에 LINK_IN… | [181](../decisions.md?plain=1#L181) |
| 2026-11-19 | 기록 없이 호실만 초대한 링크(link의 repair_case_id·inspection_id가 모두 NULL)를 열면 안내만 보인다: 시·구·동, 받는 측. 이름·기록·사진·돈이 있는지는 보이지 … | [191](../decisions.md?plain=1#L191) |
| 2026-11-19 | 상태 칸이 없는 행동도 대상을 남길 수 있게 ActionBatch.record(종류, 대상, payload)를 둔다(링크 열람은 링크, 모두 확인은 점검). 다시 온 요청은 다른 단계처럼 대상까지… | [199](../decisions.md?plain=1#L199) |
| 2026-11-23 | 숨긴 부위는 다시 보이게 할 수 있다(POST /api/rooms/{id}/parts/{partId}/show, 행동 SHOW_PART, V5에서 ck_action_type에 추가). 숨긴 동안에… | [206](../decisions.md?plain=1#L206) |
| 2026-11-23 | 하자 등록의 제목·설명은 행동 payload에 넣지 않고 판(repair_content)에만 둔다. 서비스가 요청마다 RepairStateStore.registering(부위, 제목, 설명)으로 … | [207](../decisions.md?plain=1#L207) |
| 2026-11-23 | 기본 부위 목록(part_template)은 6구역 29개로 정한다: 현관 3(현관문·도어락, 신발장, 바닥), 방 8(벽, 천장, 바닥, 창문·창틀, 방충망, 붙박이장, 조명, 콘센트·스위치),… | [210](../decisions.md?plain=1#L210) |
| 2026-11-23 | 하자 등록이 부르는 부위 조회(RoomQueryService.findPart)와 자리 상태(CounterpartReader)는 room에 진짜 구현(JpaRoomQueryService·JpaCou… | [211](../decisions.md?plain=1#L211) |
| 2026-11-24 | 링크의 돈 기록 존재 여부는 link → payment 방향으로 PaymentService.hasMoney(호실 기록 ID, 수리 건 ID)를 불러 읽는다 | [222](../decisions.md?plain=1#L222) |
| 2026-11-24 | 법정동 단계 선택(GET /api/regions?parent=)은 세 단계 모두 {code, name} 목록을 코드 순으로 주고, 시·군·구가 없는 세종특별자치시는 parent=36일 때 이름이 … | [225](../decisions.md?plain=1#L225) |
| 2026-11-24 | 부위 추가는 V7 6구역(현관·방·주방·욕실·설비·가전·기타) 중 하나와 글자까지 같은 구역에 이름 1~50자(앞뒤 공백 자름, 같은 이름 허용)로 하고 그 구역 맨 뒤에 둔다. 켜고 끔은 원하는… | [228](../decisions.md?plain=1#L228) |
| 2026-11-24 | 부위 목록 GET /api/rooms/{id}/parts는 {asOf, parts}로 준다. 공유를 그만둔 뒤(어느 쪽이든, 보는 사람의 상대가 탈퇴하면 풀림)에는 그 시각까지의 부위 행동과 보는… | [229](../decisions.md?plain=1#L229) |
| 2026-11-25 | 공유를 그만둔 사람은 부위 추가·숨김·다시 보이기·켜고 끔(ADD_PART·HIDE_PART·SHOW_PART·TOGGLE_PART)을 하지 못한다(SHARING_STOPPED, ActionTyp… | [239](../decisions.md?plain=1#L239) |
| 2026-11-25 | 하자 등록의 부위 검사는 등록하는 사람에게 보이는 부위 상태로 한다. room이 RoomQueryService.findPartAsSeenBy(호실, 부위, 회원)를 열고 부위 목록과 같은 계산(P… | [240](../decisions.md?plain=1#L240) |
| 2026-11-25 | 거주 중 초대 링크는 notification의 포트 InviteLinks로 만들고 닫는다(link가 구현, room이 pipeline save 안에서 같은 트랜잭션으로 부름). issueInvit… | [259](../decisions.md?plain=1#L259) |
| 2026-11-25 | 초대·연결의 기록 공유 동의 문구 판(consentVersion)은 가입 확인 항목 판과 같은 방식으로 본다: 초대·연결 화면을 만들 때 프론트는 v1을 보내고, 서버는 비지 않았고 20자 이하인… | [260](../decisions.md?plain=1#L260) |
| 2026-11-26 | 아직 연결하지 않은 초대받은 회원의 연결·거절은 pipeline에서 초대 자리로 잠근다(ActionBatch.asInvitee(partyId) → RoomGateReader.lockAndReadA… | [265](../decisions.md?plain=1#L265) |
| 2026-11-26 | 번호를 고쳐 다시 초대할 때 옛 링크의 보내지 않은 문자는 notice(REQUESTED → CANCELLED)와 outbox(PENDING → CANCELLED, 문자 줄만)를 번호 고치기 트랜… | [277](../decisions.md?plain=1#L277) |
| 2026-11-26 | 받은 초대 연결·거절(06 4-3 connect·reject)은 초대됨이 아니거나 요청한 회원이 이미 그 호실의 다른 자리에 있으면 INVALID_STATE, 인증 번호가 초대 번호와 다르거나 없… | [281](../decisions.md?plain=1#L281) |
| 2026-11-26 | 연결·거절 응답의 roomRecordId는 그 자리에 연결된 회원이 요청한 회원일 때만 준다 | [282](../decisions.md?plain=1#L282) |
| 2026-11-28 | 링크로 공유한 점검은 LinkRecordResponse.items에 항목마다 {partName, description, statusLine, photos}로 묶어 주고 항목 ID는 내보내지 않는다… | [334](../decisions.md?plain=1#L334) |
| 2026-11-27 | 상대를 초대할 때 초대 문자는 room이 아니라 notification의 InviteRequestLinker.onInvite가 넣는다(room은 초대 save에서 issueInvite 바로 뒤, … | [335](../decisions.md?plain=1#L335) |
| 2026-11-27 | 링크 열람의 호실 값은 room이 RoomLinkQuery.forLink(호실, 자리) → Optional<RoomForLink>(받는 측·시·구·동·자리 상태·호실 상태·정산 완료·합류 전 기록… | [343](../decisions.md?plain=1#L343) |
| 2026-11-27 | 번호만(NUMBER_ONLY) 자리에 호실을 만들 때 적은 번호와 다른 번호로 초대하면 거절하지 않고 초대 번호(party.invite_phone)를 이번에 보낸 번호로 덮어쓴다(06 4-3 PO… | [372](../decisions.md?plain=1#L372) |
| 2026-11-28 | 초대(POST /api/rooms/{id}/invite)의 phone은 번호만(NUMBER_ONLY) 자리에서 비워 둘 수 있고, 그러면 호실을 만들 때 저장한 번호로 초대한다(넣으면 2026-1… | [374](../decisions.md?plain=1#L374) |
| 2026-11-28 | 호실 상세(GET /api/rooms/{id})에 counterpartMaskedPhone(앞 세 자리·뒤 네 자리만 남긴 010--5678, PhoneNumber.mask)을 더한다. 보는 사람… | [375](../decisions.md?plain=1#L375) |
| 2026-11-28 | 거주 종료(06 4-3 move-out)에서 집주인 측의 바로 거주 종료는 room이 따로 판단하지 않고 WaitService.canGoSoloDirectly(END_REQUEST)만 따른다(지금… | [376](../decisions.md?plain=1#L376) |
| 2026-11-28 | (같은 날 거주 종료 결정의 "세입자 자리가 연결 전(INVITED)·거절·탈퇴이면 D 확인 전까지 INVALID_STATE" 중 연결 전을 바꿈, D-1) 바로 혼자 진행(SoloRule.dir… | [383](../decisions.md?plain=1#L383) |
| 2026-11-28 | 회원 탈퇴(KEEP-4)가 자기 트랜잭션에서 부를 D 계약 셋을 더한다(#424 7236503642 합의): ① WaitService.closeAll(호실, 이유, 종류, at)(3인자와 같은 범… | [385](../decisions.md?plain=1#L385) |
| 2026-11-28 | 탈퇴(POST /api/me/withdraw)는 행동 기록이 아니다. auth WithdrawService가 비밀번호를 잠금 없이 먼저 확인하고, 한 트랜잭션에서 호실(ID 순) 잠금 → 회원 행… | [396](../decisions.md?plain=1#L396) |
| 2026-11-28 | 호실 상세(GET /api/rooms/{id})에 거주 종료 행동(move-out·confirm·reject, 실제 요청과 같은 판단)과 endRequest·endedAt·endSoloReason… | [398](../decisions.md?plain=1#L398) |
| 2026-11-28 | 상대 번호 고쳐 다시 초대(POST /api/rooms/{id}/counterpart-phone)는 초대됨(INVITED)·거절됨(REJECTED) 자리만 받는다(번호만 자리는 invite가 번호… | [400](../decisions.md?plain=1#L400) |
| 2026-11-28 | 초대 거절(REJECTED)은 혼자 진행 사유다(새 SoloReason INVITE_REJECTED, 실행은 [혼자 잠그기] 같은 사용자 선택). 거절 트랜잭션에서 초대한 측이 거절된 자리로 보낸… | [405](../decisions.md?plain=1#L405) |
| 2026-11-28 | 부위 바꾸기 버튼(더하기·숨김·다시 보이기·켜고 끔)은 호실 상세 availableActions의 parts 하나로 그린다. 네 행동(ADD_PART·HIDE_PART·SHOW_PART·TOGGL… | [406](../decisions.md?plain=1#L406) |
| 2026-11-29 | 링크 열람(public/links/view)은 초대 링크(INVITE, 호실 초대·점검·수리 건 링크)를 보낸 측이 지금 공유를 그만둔 상태면 열지 않는다(LINK_INVALID, 열람 기록·전달… | [422](../decisions.md?plain=1#L422) |
| 2026-11-29 | 초대 거절(REJECT_INVITE, 자리 REJECTED)의 D 지원 계약. (1) 이유 값 INVITE_REJECTED를 solo_reason·closed_reason·link.invalida… | [434](../decisions.md?plain=1#L434) |
| 2026-11-29 | (2026-11-25·26 운영 문자 모드의 번호 조회 부분을 바꿈, NOTI-8, #83 (ㄱ)) JpaRecipientDirectory(room)는 문자 방식(app.sms.mode)과 상관없… | [436](../decisions.md?plain=1#L436) |
| 2026-11-29 | 초대 거절 저장(room PartyStateStore Rejecting.save)은 같은 트랜잭션에서 ① WaitService.closeRequestedBy(호실, 초대한 측, INVITE_REJ… | [446](../decisions.md?plain=1#L446) |
| 2026-11-29 | (06 NOTI-8a를 구현하며 정한 세부, #83) 링크 발급 때 받는 자리의 초대 번호 HMAC을 link.phone_hmac(V23)에 남기고, 문자 그만 받기는 지금 자리 번호가 아니라 이… | [452](../decisions.md?plain=1#L452) |
| 2026-11-30 | (#370 SV-05, B 답·D 동의) 상대 없이 남긴 수리 건의 확인 요청은 상대를 초대할 때 연다. repair가 notification 포트 RepairsAwaitingConfirm.of(… | [472](../decisions.md?plain=1#L472) |
| 2026-11-30 | (#83, 계약 7258751441) SoloRule.direct가 문자를 그만 받아 번호를 비운 초대됨 자리(PartyFacts.optedOut, #568)를 수신 거부(OPTED_OUT, 03… | [488](../decisions.md?plain=1#L488) |
| 2026-11-30 | (#532 (가)) 연결 뒤에 이어지는 일은 notification 포트 ConnectionFollowUp.onConnected(호실, 연결된 자리 id) 한 곳에 모으고(MANDATORY), r… | [494](../decisions.md?plain=1#L494) |
| 2026-12-01 | (#698 D 리뷰 6124485747 2번·B 리뷰 6123632099) 공유 그만두기는 상대 자리가 연결됨·공유 중단·초대됨일 때만 된다. 비어 있음·번호만·거절됨·탈퇴면 INVALID_STA… | [553](../decisions.md?plain=1#L553) |
| 2026-12-01 | (#717 후속, A 7302051494 (나)) 가입 전 상대(초대 번호)에게 갈 문자도 보낼 때 번호가 수신 거부면 회원과 같이 통지와 줄을 보내기 전 취소(CANCELLED)로 끝낸다(위 #… | [572](../decisions.md?plain=1#L572) |
| 2026-12-01 | (#752) 호실 정보 고치기(호실을 만든 뒤 내 쪽·주소·별칭 바꾸기, 옛 06 ROOM-1c·1d)는 이번 프로젝트에서 만들지 않는다(Won't). 03 A 줄·06 시나리오·4-3 POST … | [575](../decisions.md?plain=1#L575) |
| 2026-12-01 | (#754, D 7308036482) 초대 번호가 그만 받기를 하면 같은 번호로 초대된 다른 호실의 INVITED·REJECTED 자리(정산 완료·합류 전 호실 빼고)도 번호를 비운다. 그만 받기… | [582](../decisions.md?plain=1#L582) |
| 2026-12-01 | (#754 D 연결, A 7310615740) 다른 호실 자리 비우기는 그만 받기 트랜잭션에서 찾은 자리마다 아웃박스 OPT_OUT_SEAT 줄(V40)을 남기고, 작업자가 줄 하나 = 트랜잭션 … | [584](../decisions.md?plain=1#L584) |
| 2026-12-02 | (#821, A 7334773263·7334886772) 거주 종료 안내(RESIDENCE_ENDED)는 거주 종료가 되는 트랜잭션(RoomEndStateStore.end)에서 연결된 양쪽 회원에… | [620](../decisions.md?plain=1#L620) |
| 2026-12-02 | (#163 3-1, 팀 최종 합의 전 임시 정책을 확정) 거주 종료 전에 초대받은 상대는 정산 완료 전까지 연결할 수 있다. 조건은 거주 중 연결과 같다(자리 초대됨, 인증 번호가 초대 번호와 같… | [623](../decisions.md?plain=1#L623) |
| 2026-12-03 | (F-2, 통합 QA, CONS-2c) 공유 동의 판이 바뀌면 그 호실에서 내 마지막 SHARE_CONSENT가 옛 판이고 연결됨인 사람에게 호실 상세·공유 내역 availableActions의 … | [632](../decisions.md?plain=1#L632) |
| 2026-12-03 | (REP-5d 재발, #918) 하자 등록에 previousCaseId(선택)를 받아 기존 repair_case.previous_case_id로 잇는다. 이전 건은 같은 호실의 처리 완료(양측) … | [638](../decisions.md?plain=1#L638) |
| 2026-12-03 | (#916, 06 4-6 GET /api/rooms/{id}/repair-cases) 수리 목록 줄 content에 roomPartId(보이는 판의 부위, 상세 content.roomPartId와… | [642](../decisions.md?plain=1#L642) |
