# ADR-11 돈: 지불·수리비 부담·정산은 합의로만

- 상태: 채택 (중간에 바뀐 결정 2줄 포함)
- 결정 시기: 2026-11-05 ~ 2026-12-03
- 묶은 결정: `decisions.md` 68줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

수리비·보증금·정산은 다툼이 가장 큰 곳이다. 서버가 금액을 정하면 판정이 되고, 실제 송금을 하면 금융 규제가 붙는다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 서버가 과실·금액을 판정한다 | 원칙 3(판정하지 않는다) 위반 |
| 실제 송금(PG)까지 한다 | 범위·규제 밖(ADR-01) |
| 제안·동의·이견만 기록하는 "돈 안건" 장치 하나를 수리비·정산 항목·보증금이 같이 쓴다 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

돈은 제안과 합의로만 정한다. 기다리는 안은 하나, [바꾸기]는 새 제안, 화면이 본 안 ID(`seenProposalId`)가 지금과 다르면 거절한다. 혼자 남긴 [받았어요]는 상대가 확인해야 합계에 들어간다. 반대가 이어지면 거주 종료 90일 뒤 자동 마감한다.

## 이유

바뀐 금액에 모르고 동의하는 일을 막고, 끝이 있게 하려고.

## 대가와 한계

실제 돈은 앱 밖에서 오간다. 안건 세 종류가 같은 장치를 써서 장치 하나를 고칠 때 셋을 다 봐야 한다.

## 근거

원칙 2·3, `03` G-1·I, `06` MONEY·SET 장

## 바뀐 결정

결정은 지우지 않고 새 줄로 바꿨다. 이 주제에서 바뀐 줄:

- 2026-11-19 [194줄](../decisions.md?plain=1#L194): 확인 요청을 열 수 있는지는 호실 단계로 정한다(RequestOpening): 거주 중은 모두, 거주 종료 뒤는 점검 확인·고친 내용 확인·정산 끝내기·반환 수령·돈 안건·지불 금액 확인만, 정산 완료 뒤는 없음. 호실 단계는 CounterpartR…
- 2026-11-29 [424줄](../decisions.md?plain=1#L424): (2026-11-26 "기다리는 안이 있으면 내 안이든 상대 안이든 INVALID_STATE" 결정을 바꿈) 돈 안건 제안 요청은 화면이 본 기다리는 안 ID seenProposalId(없었으면 비움)를 함께 보내고, 잠근 뒤 지금 기다리는 안과 다…

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-05 ~ 11-10 | 판정하지 않음(책임·과실·금액), 실제 송금 없음, 외부 OCR·CDN·분석 도구 없음, 주민등록번호 받지 않음 | [23](../decisions.md?plain=1#L23) |
| 2026-11-12 | 정산 항목 [바꾸기]는 새 제안, 한쪽당 걸린 제안 하나. 정산 끝내기는 같은 판에서만 끝나고, 반대가 이어지면 거주 종료 90일 뒤 자동 마감 | [36](../decisions.md?plain=1#L36) |
| 2026-11-12 | 받은 쪽이 혼자 남긴 [받았어요(혼자)]는 보낸 쪽이 [맞아요]를 눌러야 송금 합계에 들어감 | [57](../decisions.md?plain=1#L57) |
| 2026-11-13 | 처리 완료(양측 확인)된 수리 건의 내용(부위·제목·설명)은 고치지 않는다(CLOSED_BY_BOTH). 지불·부담 합의는 정산 완료 전까지 그대로 | [73](../decisions.md?plain=1#L73) |
| 2026-11-16 | 지불 기록 API(/repair-cases/{id}/payments)는 RepairController가 받아 이 호실의 수리 건인지 확인한 뒤 PaymentService.record를 부른다. 지… | [128](../decisions.md?plain=1#L128) |
| 2026-11-17 | 머리(수리 건·점검 항목·지불·정산 송금)의 현재·확인 판이 그 머리의 판인지는 서비스가 아니라 V1의 지연 복합 FK(판 UNIQUE(id, 머리_id, room_record_id))로 막는다.… | [131](../decisions.md?plain=1#L131) |
| 2026-11-18 | 서로를 가리키는 머리·판 네 쌍(수리 건·점검 항목·지불·정산 송금과 각 판)은 Hibernate 생성 대신 앱이 UUID v7을 먼저 만들어 생성자로 넣는다. 나머지 엔티티는 그대로 Hibern… | [134](../decisions.md?plain=1#L134) |
| 2026-11-18 | 다시 공유해서 만드는 확인 요청은 그때 호실 단계에서 보낼 수 있는 종류만이다. 거주 중이면 모든 종류, 거주 종료 뒤면 정산을 마무리하는 요청만(정산 항목·보증금·송금, 두 점검, 고친 내용 확… | [150](../decisions.md?plain=1#L150) |
| 2026-11-17 | 지불 금액 확인으로 합의가 풀리는 ProposalService.rebase는 행동으로 남기지 않고 원인 행동(RESPOND_AMOUNT 등)에 딸린 일로 둔다 | [169](../decisions.md?plain=1#L169) |
| 2026-11-17 | 수리비 부담 제안(POST /api/repair-cases/{id}/proposals)은 RepairController가 받아 이 호실의 수리 건인지 확인한 뒤 ProposalService.pro… | [172](../decisions.md?plain=1#L172) |
| 2026-11-19 | 돈 안건의 이견(/dispute)과 역제안(/counter)은 사유가 필수이고, 없으면 REASON_REQUIRED로 거절한다. 사유는 행동 기록의 reason에 남긴다 | [190](../decisions.md?plain=1#L190) |
| 2026-11-19 | 확인 요청을 열 수 있는지는 호실 단계로 정한다(RequestOpening): 거주 중은 모두, 거주 종료 뒤는 점검 확인·고친 내용 확인·정산 끝내기·반환 수령·돈 안건·지불 금액 확인만, 정산… | [194](../decisions.md?plain=1#L194) |
| 2026-11-23 | 지불의 응답 전 상태를 NONE에서 PENDING으로 바꾼다. 기존 저장값·기본값·CHECK는 새 V6에서 함께 바꾸고, 정산 송금은 이번 변경 대상에서 뺀다 | [209](../decisions.md?plain=1#L209) |
| 2026-11-24 | 돈 안건 head(current_*_proposal_id·agreed_*_proposal_id·status)는 proposal이 정의한 AgendaHeadStore(kind·load·save)로만… | [218](../decisions.md?plain=1#L218) |
| 2026-11-24 | 수리비 나누기 기준 금액(확인된 지불의 합)에서 받는 사람이 상대 당사자(COUNTERPART)인 지불은 뺀다. 그 돈은 정산 후보 계산의 순 지출에서 센다(03 1-2 "금액", 05 2-5) | [220](../decisions.md?plain=1#L220) |
| 2026-11-24 | PaymentAmountConfirmed는 roomRecordId·repairCaseId·paymentId만 담고, 기준 금액은 듣는 쪽이 PaymentService.confirmedTotal로 … | [221](../decisions.md?plain=1#L221) |
| 2026-11-24 | 새 기록을 만드는 행동에 같은 키가 다시 오면 행동 종류와 호실만 비교하고, 부모 ID(지불의 수리 건 등 payload 값)는 비교하지 않는다. 같은 호실의 다른 수리 건에 같은 키로 지불을 보… | [230](../decisions.md?plain=1#L230) |
| 2026-11-26 | 돈 안건의 "기다리는 안"은 안건 head의 current_*_proposal_id만으로 정한다. 그래서 기다림이 끝나는 행동(동의·이견·거둠·금액이 바뀌어 합의가 풀림)은 같은 트랜잭션에서 늘 … | [267](../decisions.md?plain=1#L267) |
| 2026-11-26 | 돈 안건 답(agree·dispute)의 응답은 처리한 제안 ID와 replayed만 주고 agenda(합의·이력)는 비운다. 화면은 수리 건 상세를 다시 불러온다. 안건 조립은 상세 조회의 돈 … | [268](../decisions.md?plain=1#L268) |
| 2026-11-26 | 합의 뒤 바꾸자는 안에 이견을 남기면 기다리는 안만 닫히고 합의와 그 상태(AGREED·NO_COST)는 그대로다. 합의가 없을 때만 DISPUTE가 된다 | [269](../decisions.md?plain=1#L269) |
| 2026-11-26 | 돈 안건 이견 사유는 비었거나 공백뿐이면 없는 것으로 보고 REASON_REQUIRED로 거절한다 | [270](../decisions.md?plain=1#L270) |
| 2026-11-26 | 수리비 부담 제안(POST /api/repair-cases/{id}/proposals)은 기다리는 안(head의 current_proposal_id)이 없을 때만 받는다. 미정·이견이면 PENDI… | [271](../decisions.md?plain=1#L271) |
| 2026-11-26 | 수리비 부담 제안은 비용 없음이 아닌데 줄 금액의 합계가 0원이면 VALIDATION_FAILED로 거절한다. 돈이 들지 않는 건은 비용 없음(noCost)으로만 제안하고, [나눠서]에서 한쪽 줄… | [272](../decisions.md?plain=1#L272) |
| 2026-11-27 | 공유를 그만둔 뒤 수리 건의 부담 상태(money.status)는 ProposalService.statusAsSeen(호실, 안건, 보이는지)로 다시 계산한다: 그 안건의 제안 행동(제안·동의·이… | [323](../decisions.md?plain=1#L323) |
| 2026-11-27 | 정산 송금의 응답 전 상태를 지불과 같은 PENDING으로 맞춘다. 새 마이그레이션에서 기존 NONE과 DB 기본값·CHECK를 함께 바꾼다(05 2-7) | [327](../decisions.md?plain=1#L327) |
| 2026-11-26 | 수리 건 목록의 lastActionAt("N일째"·홈의 오래 멈춘 건)은 수리 건·그 건의 진행 상황·원인 설명·고친 내용이 대상인 당사자 행동만 센다. 수리비 제안·지불 같은 돈 쪽 행동과 서버… | [337](../decisions.md?plain=1#L337) |
| 2026-11-28 | 지불 중복 판단(06 MONEY-1a·1c)의 "방향"은 낸 사람·받는 사람의 종류 쌍이고 관계 설명(label)은 비교하지 않는다. "확인 전"은 상대 응답이 ACK가 아닌 모든 상태(PENDI… | [377](../decisions.md?plain=1#L377) |
| 2026-11-28 | 지불을 남기면 상대가 연결된 회원이고 공유 중단 제한이 없을 때 그 지불에 금액 확인 요청(AMOUNT_CONFIRM)을 연다. 초대만 했거나(연결 전) 자리가 비었으면 요청 없이 혼자 기록한다.… | [379](../decisions.md?plain=1#L379) |
| 2026-11-28 | 지불 증빙 사진(PAYMENT, 단계 EVIDENCE)은 수리 건 카드 한도(photo.max.repair)에 함께 센다. 한도 대상 목록은 repair의 RepairPhotos.quota 한 곳… | [380](../decisions.md?plain=1#L380) |
| 2026-11-28 | 호실의 정산은 GET /api/rooms/{id}/settlement로 찾고(응답은 정산 상세와 같음), 퇴거 점검 시작은 같은 요청에서 SettlementService.openStep()으로 정… | [394](../decisions.md?plain=1#L394) |
| 2026-11-28 | 정산 송금 기록은 로그인한 사람의 측으로 보낸 기록과 [받았어요(혼자)]를 가른다(요청에 구분 칸 없음). 송금 합계는 상대가 맞아요를 누른 판만 더하고, 같은 송금으로 묶인 두 기록은 한 번만 … | [407](../decisions.md?plain=1#L407) |
| 2026-11-28 | 정산 완료는 settlement가 RoomSettlement.settle(SETTLED + retention.after-settled 삭제 기한)을 부르고 같은 트랜잭션에서 closeAll(SET… | [408](../decisions.md?plain=1#L408) |
| 2026-11-28 | Correctable에 기본 메서드 pendingChanged(대상)을 더한다. correction이 도장 뒤 고친 내용 요청·다시 요청·거절(판은 그대로)의 save 안에서 부르고, 정산 송금은… | [410](../decisions.md?plain=1#L410) |
| 2026-11-29 | 정산 완료 때 돈 안건의 기다리던 제안은 head의 기다리는 안(current_*_proposal_id)만 비우고 안건 상태·합의는 그대로 둔다. 합의 대기(PENDING)는 미합의로 남고, 합의… | [411](../decisions.md?plain=1#L411) |
| 2026-11-29 | 정산 후보는 세입자·집주인 사이만 계산한다(03 I "제3자 몫 제외"를 정함): 측마다 남은 몫 = 합의한 부담 − 순 지출이고, 한쪽은 덜 냈고 다른 쪽은 더 냈을 때만 두 크기 중 작은 쪽이… | [412](../decisions.md?plain=1#L412) |
| 2026-11-29 | (03 I "돈이 미정·이견인 수리 건은 바로 확인 대기 칸"을 좁힘) 돈이 미정·합의 대기·이견이어도 지불 기록이 하나도 없는 수리 건(확인 전 지불 포함)은 정산에 올리지 않는다. 그 수리 건… | [413](../decisions.md?plain=1#L413) |
| 2026-11-29 | (2026-11-28 D-1 줄의 "정산 끝내기는 정산 계약과 함께 따로"를 정함) 바로 혼자 진행(SoloRule.direct)은 상대가 연결 전(INVITED)이면 정산 끝내기(SETTLE_F… | [416](../decisions.md?plain=1#L416) |
| 2026-11-29 | (2026-11-26 "기다리는 안이 있으면 내 안이든 상대 안이든 INVALID_STATE" 결정을 바꿈) 돈 안건 제안 요청은 화면이 본 기다리는 안 ID seenProposalId(없었으면 … | [424](../decisions.md?plain=1#L424) |
| 2026-11-29 | 돈 안건 철회(POST /api/proposals/{id}/withdraw, WITHDRAW)는 기다리는 안이 내 안일 때 안건 상태와 상관없이 받는다(합의 대기, 합의 뒤 바꾸자는 안, 미확인 … | [425](../decisions.md?plain=1#L425) |
| 2026-11-29 | 바탕 금액이 같이 확인돼 바뀌면(ProposalService.rebase) 합이 새 전체 금액과 맞지 않는 안을 모두 내린다: 합의한 안이 다르면 합의를 풀고(이전 합의는 참고), 기다리는 안이 … | [426](../decisions.md?plain=1#L426) |
| 2026-11-29 | (03 1-2·E·06 MONEY-3b·3e의 "합의가 풀리면 합의 대기"를 바꿈) 돈 안건은 합의 대기이면 기다리는 안이 있다. 기다림이 끝나는 행동(동의·이견·철회·금액이 바뀌어 닫힘)으로 기… | [427](../decisions.md?plain=1#L427) |
| 2026-11-29 | 수리비 나누기는 확인된 지불(상대가 [맞아요]를 누른 지불)이 있을 때만 금액 줄로 제안한다. 그 전에는 비용 없음만 제안할 수 있다(서버 동작은 그대로) | [428](../decisions.md?plain=1#L428) |
| 2026-11-29 | (2026-11-19의 /counter 경로와 위 "역제안을 제안 경로로 합칠지는 #224에서 정함"을 정함) 돈 안건 역제안은 POST /api/proposals/{id}/counter를 따로 … | [429](../decisions.md?plain=1#L429) |
| 2026-11-29 | 보증금(SET-1, #512)은 돈 안건 장치의 DEPOSIT 안건이다. head는 settlement의 DepositAgendaHeadStore가 settlement의 deposit_status… | [432](../decisions.md?plain=1#L432) |
| 2026-11-29 | 부담 제안(PROPOSE, [바꾸기] 포함)은 상대에게 물을 수 있을 때만 PROPOSAL 응답 요청을 열거나(open) 같은 요청에 묶는다(restart). 조건은 지불의 금액 확인 요청(202… | [435](../decisions.md?plain=1#L435) |
| 2026-11-29 | 정산 항목(SET-2, #513)은 돈 안건 장치의 SETTLEMENT_ITEM 안건이다. 직접 입력은 한 요청에 항목 행(ADD_SETTLEMENT_ITEM, settlement)과 첫 안(PR… | [444](../decisions.md?plain=1#L444) |
| 2026-11-30 | (03 1-2 "철회"·05 proposal ⑤·06 MONEY-3g를 정산 항목에 맞춰 좁힘, #523 리뷰) 정산 항목 안은 합의가 있을 때만(합의 뒤 바꾸자는 안) 거둔다. 합의 없는 안을 … | [445](../decisions.md?plain=1#L445) |
| 2026-11-30 | (#510 A 리뷰 (나)) 홈 toAnswer 줄에 parent를 더한다. 대상이 진행 기록(바뀐 상황 확인)이면 repair 공개 창구 RepairListService.repairCaseOfP… | [447](../decisions.md?plain=1#L447) |
| 2026-11-30 | (#545) 수리 건 상세 money는 정산 항목(06 4-8 items)과 같은 이름 agreed·waiting·last로 주고 줄은 제안 요청 모양(lines·noCost)이다. 공유를 그만둔… | [498](../decisions.md?plain=1#L498) |
| 2026-11-30 | (2026-11-29 rebase 줄의 "제안·동의는 비용 없음을 확인된 합과 견주지 않는다" 알려진 한계를 없앰) 기준 금액이 있는 수리비 나누기에서 비용 없음 안은 확인된 합(상대 당사자에게 … | [505](../decisions.md?plain=1#L505) |
| 2026-11-30 | (2026-11-29 rebase 줄의 "행동이 없어 공유 중단 뒤 다시 계산에는 보이지 않는다" 알려진 한계 두 개를 없앰) 공유를 그만둔 뒤 수리비 부담 상태를 다시 계산할 때(Proposal… | [506](../decisions.md?plain=1#L506) |
| 2026-11-30 | (#545 후속) 수리 건 상세 money에 pendingTotal(확인 전 지불 합, 상대 당사자 제외)·previousAgreed(금액이 바뀌어 풀린 이전 합의)·dispute(지금 화면에 해… | [507](../decisions.md?plain=1#L507) |
| 2026-11-30 | (2026-11-29 정산 완료 결정의 표시 규칙) 정산 완료로 닫힌 수리비 부담 PENDING(기다리는 안은 비고 상태 칸만 남음)은 목록·상세에서 UNDECIDED로 보이고 상세의 waitin… | [508](../decisions.md?plain=1#L508) |
| 2026-11-30 | (#595) 지불의 ACK·NEED_MORE·DISPUTE가 본 판을 남긴다. 이미 금액 ACK가 있으면 고친 판의 금액을 합계에 반영하고, 없으면 새 판에 별도 금액 ACK를 받는다. 보충과 고… | [526](../decisions.md?plain=1#L526) |
| 2026-12-01 | (#594) 홈의 "수리비 정리가 남은 수리 건"은 돈 상태가 미정·합의 대기·이견이면 지불 기록이 없어도 넣고, 오갈 금액은 합의됨·비용 없음에서 부담과 순 지출이 다를 때(AMOUNT_GAP)… | [531](../decisions.md?plain=1#L531) |
| 2026-12-01 | (#513) 수리 건 후보 넣기는 POST /api/settlements/{id}/items에 repairCaseId를 보내고 금액·방향은 받지 않는다. 서버가 조회 candidates와 같은 계… | [541](../decisions.md?plain=1#L541) |
| 2026-12-01 | (#513, SET-2c) 수리 건 출처 정산 항목은 RepairAgreementChanged(수리비 합의가 새로 정해지거나 풀림, repair가 냄)와 PaymentAmountConfirmed를… | [542](../decisions.md?plain=1#L542) |
| 2026-12-01 | (#471) 상대가 연결하거나 다시 공유할 때 열 돈 확인 요청은 notification 포트 MoneyAwaitingConfirm을 payment·proposal이 각자 구현해 준다(지불: 상대… | [544](../decisions.md?plain=1#L544) |
| 2026-12-01 | (#713 리뷰, SET-2c 보완) 수리 건 출처 항목을 맞추는 전이는 ProposalTransitions에 둔다: fromSource(합의를 풀고 새 안을 기다림으로, 기다리던 안이 같은 측의… | [551](../decisions.md?plain=1#L551) |
| 2026-12-01 | 수리비·직접 입력 정산 항목의 역제안은 기존 제안 경로에서 disputeReason으로 의도를 전달하고, 호실 잠금 뒤 현재 상대 안을 확인해 COUNTER로 남긴다. 정산 항목을 처음 넣을 때는… | [560](../decisions.md?plain=1#L560) |
| 2026-12-01 | (#471, CONS-3m) 다시 공유하면 ConnectionFollowUp.onResharing이 같은 트랜잭션에서 수리 건·고친 내용·점검·지불 금액 확인 포트를 받는 측 둘 다로 읽고 can… | [564](../decisions.md?plain=1#L564) |
| 2026-12-01 | (#730 뒤) 정산 조회의 송금 고친 내용은 공통 CorrectionView 대신 정산 전용 SettlementDetail.TransferCorrection(같은 칸 + availableActi… | [569](../decisions.md?plain=1#L569) |
| 2026-12-01 | (#471, #727 C 리뷰) 연결·다시 공유 때 돈 안건 제안 요청은 공유 중단 시각이 아니라 요청 이력으로 가른다. ProposalAwaitingConfirm은 상대가 낸 기다리는 안 가운데… | [577](../decisions.md?plain=1#L577) |
| 2026-12-01 | (#776 C 6132480824) 탈퇴 부분 삭제는 지불을 공개 시각(first_shown_at)만으로 초안이라 보지 않는다. 연결된 적 있는 호실에서 상대가 지금 공유를 그만둔 채이고 그 뒤에… | [597](../decisions.md?plain=1#L597) |
| 2026-12-02 | (#471, D 7305564066) 연결·다시 공유 때 정산 송금의 수령 확인(RECEIPT_CONFIRM)은 새 포트 없이 settlement가 MoneyAwaitingConfirm을 하나 더… | [605](../decisions.md?plain=1#L605) |
| 2026-12-02 | (#537 C 7317829693 (가)) 정산을 연 적 없는 호실의 자동 마감(KEEP-2a)은 그때 정산 행을 만들어 바로 정산 완료로 둔다. 행동은 서버의 AUTOCLOSE 하나만 남기고 대… | [608](../decisions.md?plain=1#L608) |
| 2026-12-03 | (F-2, 통합 QA) 기록 공유 동의 문구에 지불·수리비 제안·정산 같은 돈 기록과 증빙 사진을 적고 판을 2026-12-03으로 바꾼다(2026-11-27 판 이름 규칙). 옛 판(v1) SH… | [631](../decisions.md?plain=1#L631) |
| 2026-12-03 | (정하지 않음, 기록만) 프로젝트 종료 처리(OPS-4)에 대한 제안을 04 13-5에 적었다: 새 전체 삭제 명령·destroy 자동화·새 IAM 없이, 남는 데이터·자격 증명·보존할 근거를 항… | [640](../decisions.md?plain=1#L640) |
