-- 상대의 답·상태 변경 알려 줌 주제(03 K "알려 줌: 열람·확인·이견, 상태 변경", 03 D 334·335·366·371·372·375·376·388, E 433, #G1).
--   DEFECT_CONFIRMED·DEFECT_MORE_REQUESTED·DEFECT_DISPUTED: 상대가 하자에 맞아요·더 필요해요·사실과 달라요로 답함
--   REPAIR_STARTED: 상대가 수리를 시작함, REPAIR_NOT_DONE: 상대가 아직 안 됐어요를 남김(종료 확인 대기·혼자 종료 뒤 이견)
--   REPAIR_CLOSE_CONFIRMED: 상대가 종료를 확인함(늦게 종료 확인 포함, 사용자 결정 2026-12-03)
--   CAUSE_NOTE_ANSWERED: 상대가 내 원인 설명에 답함, REPAIR_COST_DISPUTED: 상대가 내 수리비 나누기 안에 이견을 남김
--   모두 행동한 측의 상대 한 사람에게 가는 호실 알림이고 대상은 수리 건이다. 문자는 없고 사유 글은 저장하지 않는다.
-- V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 그때까지의 주제 전체로 다시 만든다. 기존 스무 값은 그대로 둔다(V47 RESIDENCE_ENDED까지).
-- 번호는 병합 순서대로 정한다: V47(#821) 뒤라 V48이다. 주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담고 번호를 다시 정한다(05 in_app_notification).
--
-- 이전 앱과의 호환(04 8장 "저장하는 enum 값 추가", #609·decisions 2026-11-30): 쓰기는 맞다(이전 앱은 기존 주제만 쓴다). 읽기는 #610 이후 판이
-- 모르는 주제를 목록에서 깨지 않고 읽는다. 이 주제를 쓰는 판부터는 이 값을 읽지 못하는 이전 판으로 되돌리지 않는다.
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED', 'PHOTO_ERASE_REQUESTED', 'PHOTO_ERASED_ON_REQUEST', 'AUTOCLOSE_SOON', 'SHARING_STOPPED',
        'COUNTERPART_SHARING_STOPPED', 'COUNTERPART_SHARING_RESUMED', 'COUNTERPART_WITHDRAWN_REVEALED', 'RESIDENCE_ENDED',
        'DEFECT_CONFIRMED', 'DEFECT_MORE_REQUESTED', 'DEFECT_DISPUTED', 'REPAIR_STARTED', 'REPAIR_NOT_DONE', 'REPAIR_CLOSE_CONFIRMED', 'CAUSE_NOTE_ANSWERED',
        'REPAIR_COST_DISPUTED'));
