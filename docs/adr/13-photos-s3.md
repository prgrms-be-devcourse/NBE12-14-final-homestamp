# ADR-13 사진은 S3에, 지울 때는 DB 키로만

- 상태: 채택
- 결정 시기: 2026-11-12 ~ 2026-12-04
- 묶은 결정: `decisions.md` 48줄 (아래 "관련 결정 전체")
- 정리: 2026-12-04, 결정이 난 뒤 `decisions.md`·규칙 문서·측정 기록을 모아 회고로 적음

## 맥락

사진은 가장 강한 증거이자 개인정보다. 외부 CDN·분석 도구를 쓰지 않기로 했고(원칙 7), 뚫린 앱이 사진을 훑어 지우면 안 된다.

## 고려한 선택지

| 선택지 | 판단 |
|---|---|
| 앱 서버를 거쳐 올리고 접두어로 지운다† | 목록 권한이 열리면 뚫린 앱이 정식 사진을 지울 수 있다 |
| 업로드 표로 S3에 바로 올리고, 지울 때는 DB에 있는 키로만 | **채택** |

† 당시 `decisions.md`에 비교 기록이 없어 이번 정리에서 적은 대안이다. 표시가 없는 대안은 결정 줄의 이유 칸에 근거가 있다.

## 결정

앱 역할에 `photos/` 목록 권한을 주지 않는다. 사진 지문(SHA-256)은 그 사진을 붙인 행동 payload에 남긴다. 개인정보가 찍힌 사진은 올린 사람이 파일만 지우고 흔적·지문은 남긴다. S3 검사·복사는 잠금 밖(트랜잭션 전)에서 한다.

## 이유

잠금과 연결을 쥔 채 S3를 부르자 사진 10장 등록 중 같은 호실 요청이 503, 다른 호실 동시 10건이 연결 풀 교착으로 500이 났다. 잠금 밖으로 옮긴 뒤 상대 요청 20ms 안팎, 동시 15건 모두 성공(#275).

## 대가와 한계

업로드 표·고아 파일 확인·S3 삭제 작업자 같은 장치가 따로 필요하다.

## 근거

`04-인프라-아키텍처.md` 5-1, `infra/load/README.md` "사진 5장 하자 등록"·"사진 및 지불 조회 부하"

## 관련 결정 전체

주제로 묶은 것이라 한 줄이 다른 ADR과도 관련될 수 있다. 원문은 줄 번호를 누르면 `decisions.md`에서 볼 수 있다.

| 날짜 | 결정 (앞부분) | 줄 |
|---|---|---|
| 2026-11-12 | 개인정보가 찍힌 사진은 올린 사람이 파일만 지움(흔적·지문은 남음). [지우고 가린 사본 올리기]로 한 번에 바꿈 | [41](../decisions.md?plain=1#L41) |
| 2026-11-15 | 사진 파일은 보관 삭제·탈퇴·사진 지우기 모두 DB에 있는 키로만 지우고 앱 역할에는 photos/ 목록 권한을 주지 않는다(DB에 없는 파일은 고아 파일 확인, 남은 것은 OPS-4가 운영 역할… | [110](../decisions.md?plain=1#L110) |
| 2026-11-16 | 지적된 칼럼 중 confirm_strength·solo·confirmed_content_id·failed_view_count·photo.sort_order는 용도를 명시해 유지한다. settlem… | [121](../decisions.md?plain=1#L121) |
| 2026-11-18 | 응답하기 결과 AnswerResult(targetId, versionNo, state, replayed)와 보충 요청 SupplementRequest(description, uploadTicket… | [133](../decisions.md?plain=1#L133) |
| 2026-11-18 | 화면·오류·알림에 쓰는 계산 값(오래 멈춘 기간, 사진 한도, 건수, 거주 중 무활동 알림 대상)은 보는 사람이 볼 수 있는 행동·사진만으로 계산한다. 사진 한도는 올리는 사람이 볼 수 있는 사진… | [154](../decisions.md?plain=1#L154) |
| 2026-11-17 | Correctable에 attachEvidence(대상 ID, 고친 내용 ID, 업로드 표)를 더해, 다시 보낼 때의 근거 사진은 대상 도메인이 PhotoService.attach로 붙인다 | [170](../decisions.md?plain=1#L170) |
| 2026-11-17 | 정산 완료 뒤와 합류 전 기록에서 되는 사진 행동은 ERASE_PHOTO뿐이다. 숨김·보이기·잘못 올림 표시와 해제는 막는다 | [171](../decisions.md?plain=1#L171) |
| 2026-11-23 | 사진 지문은 판 내용 지문에서 빼고 그 사진을 붙인 행동의 payload photos에 남긴다(SavedState.withPhotos(List<PhotoDigest>), 한 장마다 photoId·… | [212](../decisions.md?plain=1#L212) |
| 2026-11-24 | 지운 사진의 흔적은 "지운 사진 · 측 · 시각"으로 남긴다(측 = 올린 측 = 지운 측). 다른 사람의 요청으로 운영 명령이 지운 사진(THIRD_PARTY)은 올린 측이 지운 것이 아니므로 측… | [215](../decisions.md?plain=1#L215) |
| 2026-11-24 | 사진 오류(UPLOAD_TICKET_INVALID·UPLOAD_TICKET_EXPIRED·PHOTO_CHECK_FAILED)의 "사진 번호"는 오류 응답의 photoIndex 칸으로 주고, 행동 … | [216](../decisions.md?plain=1#L216) |
| 2026-11-24 | 하자 등록과 [보충하고 다시 확인 요청]에 붙이는 사진은 수리 건(repair_case_id)에 붙이고 단계는 둘 다 BEFORE(수리 전)로 둔다. 보충은 사진만으로도 할 수 있다(보충 행의 설… | [219](../decisions.md?plain=1#L219) |
| 2026-11-25 | 진행 상황(progress_note)은 사진만 남기면 text를 빈 글자로 두고, created_at은 그 행동(NOTE_PROGRESS)의 시각과 같게 둔다. 같은 키로 다시 온 요청은 행동의 … | [241](../decisions.md?plain=1#L241) |
| 2026-11-25 | upload-tickets는 거주 종료(ROOM_ENDED)를 보지 않는다. 거주 종료에 따른 제한은 사진을 붙이는 행동이 RoomGate로 본다(06 4-5) | [242](../decisions.md?plain=1#L242) |
| 2026-11-25 | 원인 설명(근거 사진 포함) 남기기·고치기·응답은 거주 종료 뒤에도 정산 완료 전까지 된다. 03 A 거주 종료 칸의 사진 올리기에 원인 설명의 근거 사진을 더한다 | [257](../decisions.md?plain=1#L257) |
| 2026-11-26 | 대상 사진 한도(photo.max.repair·photo.max.inspection·photo.max.settlement-item)를 넘으면 PHOTO_LIMIT(422, photoIndex 없음… | [280](../decisions.md?plain=1#L280) |
| 2026-11-26 | 내려받기(DL-1)는 B의 새 도메인 패키지 download에 두고, 기록.json은 행동 기록만으로 만든다(사진 지문은 행동 payload photos, 지운 사진은 ERASE_PHOTO 행동)… | [303](../decisions.md?plain=1#L303) |
| 2026-11-26 | view-urls는 한 호실의 사진 1~50장(photo.url.batch.max)만 받는다. 볼 수 없는 사진(없는 ID·다른 호실·공유를 그만둔 뒤 상대가 올린 사진)이 한 장이라도 섞이면 전… | [307](../decisions.md?plain=1#L307) |
| 2026-11-26 | view-urls의 보이는 범위는 사진 칸(올린 측·시각·지움)만 본다. 상대의 작성 중 점검 사진은 그 ID를 내주는 쪽(cards·내려받기)이 빼고, 대상 단위 판단은 cards를 만들 때 다… | [308](../decisions.md?plain=1#L308) |
| 2026-11-26 | 사진 주소의 만료는 썸네일·원본 모두 서명한 자격 증명 만료 − 10분을 넘지 않는다(06 0-1 photo.url.short에도 적음). 자격 증명이 10분 안에 끝나면 주소를 만들지 않는다 | [309](../decisions.md?plain=1#L309) |
| 2026-11-26 | 사진 더해서 다시 요청은 같은 칸·같은 값으로 새 고친 내용을 만들고(retry_of_id = 거절된 것, 거절된 것은 REJECTED로 이력에 남음) 새 ID를 돌려준다. 그 칸의 마지막 고친 … | [316](../decisions.md?plain=1#L316) |
| 2026-11-27 | (2026-11-26 view-urls 결정의 "대상 단위 판단은 cards를 만들 때 다시 본다"를 정함) cards도 view-urls와 같은 PhotoSight(올린 측·시각·지움)로만 거르… | [324](../decisions.md?plain=1#L324) |
| 2026-11-27 | (2026-11-26 #292 답글의 "photo 인터페이스를 대상 도메인이 구현" 방식을 바꿈) 상대의 작성 중 점검 사진은 photo_visibility.released_at(상대에게 보이기 … | [381](../decisions.md?plain=1#L381) |
| 2026-11-29 | (03 1-3·08의 "언제든"을 decisions 2026-11-17에 맞춤) #485 사진 링크 숨김·다시 보이기와 잘못 올린 사진 표시·떼기는 사진 상태 변경 함수 하나에서 공통 Action… | [433](../decisions.md?plain=1#L433) |
| 2026-11-30 | (#370 Q8, C 동의 7257288679) 고아 사진 확인 줄은 notification OrphanCheckOutbox가 세 메서드로 내준다: lockDue(now, limit)(확인 시각이… | [451](../decisions.md?plain=1#L451) |
| 2026-11-30 | (2026-11-25 upload-tickets 거주 종료 줄을 넓힘) upload-tickets는 정산 완료(SETTLED)·합류 전 기록(JOINED_RECORD)도 보지 않는다. 탈퇴한 당사… | [454](../decisions.md?plain=1#L454) |
| 2026-11-30 | 개인정보 사진 지우기(PHO-5)는 숨김·표시와 같은 전이 규칙·저장소(PhotoVisibilityTransitions·PhotoVisibilityStateStore)로 한다. 가린 사본은 원본과… | [455](../decisions.md?plain=1#L455) |
| 2026-11-30 | (#338 리뷰 4를 정함, #559 리뷰) 바뀐 약관을 확인하기 전에도 개인정보 사진 지우기는 받지만, 가린 사본을 함께 보내면(redactedUpload) TERMS_UPDATE_REQUIRE… | [456](../decisions.md?plain=1#L456) |
| 2026-11-30 | (#541 리뷰, C 요청) S3 클라이언트에 호출 시간 제한을 둔다: 시도 하나 10초, 다시 시도까지 합친 호출 하나 30초(photo.s3.api-call-*). 호출 하나는 app.outb… | [464](../decisions.md?plain=1#L464) |
| 2026-11-30 | (#559 뒤, #554) 개인정보로 지운 사진의 파일 삭제(S3_DELETE)는 notification 작업자 S3DeleteWorker가 한다. 줄을 SKIP LOCKED로 꺼내 지우는 중을 … | [510](../decisions.md?plain=1#L510) |
| 2026-11-30 | (#618 긴급 중단) 사진 파일 삭제 작업자의 긴급 중단은 끄기가 아니라 멈춤(app.photo-erase.worker.paused=true, enabled=true 그대로)이다. 멈춘 동안 줄… | [512](../decisions.md?plain=1#L512) |
| 2026-11-30 | (#622 감사·스케줄러) 개인정보로 지운 사진의 파일 삭제는 deletion_log·AUDIT_WRITE를 쓰지 않고 ERASE_PHOTO 행동과 S3_DELETE DONE 줄을 감사 근거로 둔… | [513](../decisions.md?plain=1#L513) |
| 2026-11-30 | (#622 뒤 고침) 위 "(#559 뒤, #554) 개인정보로 지운 사진의 파일 삭제" 줄의 "deletion_log·audit/deletions/·AUDIT_WRITE·간격·경보는 #554에서… | [514](../decisions.md?plain=1#L514) |
| 2026-12-01 | (#275) 사진 파일 검사·복사는 pipeline 트랜잭션 전 준비(ActionBatch.beforeTransaction, 09 3-1 순서 0)에서 사진마다 가상 스레드로 한다. 준비는 거절하… | [540](../decisions.md?plain=1#L540) |
| 2026-12-01 | (OPS-2, #554) 고아 사진 확인 작업자는 notification에 두고(OrphanCheckWorker, global/scheduler는 켜는 틀만, ArchitectureTest), p… | [547](../decisions.md?plain=1#L547) |
| 2026-12-01 | (OPS-2 켜기 조건, #699) 고아 사진 확인 작업자는 지우기가 계속 실패해도 줄을 끝내지 않는다(DONE·FAILED로 두거나 포기하지 않음). 상한은 지표 homestamp.photo.o… | [552](../decisions.md?plain=1#L552) |
| 2026-12-01 | (prod 사진 창구) prod는 application.yml prod 구역에 photo.service: jpa를 적고(SSM 아님, 문자 스위치와 같이 이미지로 정함), PhotoServiceG… | [557](../decisions.md?plain=1#L557) |
| 2026-12-01 | (#691 PHO-7) 사진 속 다른 사람의 요청은 운영 명령 둘(--photo-third-party-request·--photo-third-party-erase)로 처리한다. 받은 날은 DB에 … | [566](../decisions.md?plain=1#L566) |
| 2026-12-02 | (#789, KEEP-4b) 탈퇴 때 지불 증빙 사진 파일만 지우면 같은 트랜잭션에서 사진마다 log.deletion_log(target_kind = 'PHOTO_FILE', target_id =… | [583](../decisions.md?plain=1#L583) |
| 2026-12-01 | (#775 Q4, D 7309121806·7311581055) AUDIT_WRITE 작업자(S3 audit/deletions/ 복사, #775 8번)는 실제 삭제를 켜는 조건이 아니고 v0.2 릴… | [588](../decisions.md?plain=1#L588) |
| 2026-12-02 | (#775 4번, B 7330965917·C #314 7313832422, #790) 탈퇴 부분 삭제 ②는 행동 하나 단위로 지운다(state.purge_withdrawal_stopped, Pur… | [599](../decisions.md?plain=1#L599) |
| 2026-12-02 | (#775 4번, B 7330965917) ②로 지운 진행 상황은 삭제 기록 target_kind = 'PROGRESS_NOTE'로 진행 상황 행 하나에 한 줄을 남긴다(지우면 WITHDRAWAL… | [601](../decisions.md?plain=1#L601) |
| 2026-12-02 | (#775 4번, B 7330965917·C #314 7313832422) ②의 남김(KEPT_REFERENCED, KEEP-4j): 붙은 사진 가운데 지운 사진이 있으면 누가 지웠든 남긴다(#3… | [602](../decisions.md?plain=1#L602) |
| 2026-12-02 | (#802, #763 B 리뷰 1번) 내려받기 기록.json의 지운 사진 흔적 erased에 reason을 담는다. 사진 창구를 부르지 않고 ERASE_PHOTO 행동 주체로 정한다: ops:면 … | [607](../decisions.md?plain=1#L607) |
| 2026-12-02 | (#775 5번, 2026-12-02 #802 줄을 이어받음) 탈퇴로 지운 지불 증빙(#789, ERASE_PHOTO 행동 없음)은 내려받기에서도 지운 사진이다. download가 photo의 읽… | [614](../decisions.md?plain=1#L614) |
| 2026-12-02 | (#775 5번, A 7333316735, B 7333470670·C 7333807462·D 7333480565 동의, B #823 승인) 탈퇴 부분 삭제 ①(state.purge_withdraw… | [616](../decisions.md?plain=1#L616) |
| 2026-12-02 | (#853) 수리 건 목록 줄은 대표 사진 ID coverPhotoId 하나만 준다. 상세 photos와 같은 보이는 사진 중 지우지 않은 첫 장(표시 순서)이고 없으면 null이다. 사진 카드 … | [627](../decisions.md?plain=1#L627) |
| 2026-12-02 | (#857) 점검 부위 사진(POST /api/inspections/{id}/part-photos)은 하자가 아니라 확인 요청을 열지 않고 상태·답이 없는 ADD_PART_PHOTO 행동 하나로 … | [628](../decisions.md?plain=1#L628) |
| 2026-12-04 | (#380, PHO-1) 사진을 S3에 올리다 실패해 다시 시도하면 지금처럼 업로드 표를 새로 받고 하루 업로드 한도(upload.daily.member)를 다시 쓴다. 같은 표로 presigne… | [645](../decisions.md?plain=1#L645) |
