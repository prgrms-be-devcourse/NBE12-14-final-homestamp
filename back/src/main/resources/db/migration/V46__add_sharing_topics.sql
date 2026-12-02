-- 공유 그만두기·다시 공유·상대 탈퇴 "이제 보여요" 알림 주제(03 B "공유 그만두기"·"다시 공유하기", 6-2, 6-4, 06 CONS-3, #314 7307399318·7308035785).
-- 모두 호실 알림이고 대상 기록·이름·건수는 없다(#116, #370 Q11).
--   SHARING_STOPPED: 그만둔 사람에게 결과 알림. 기간은 알림 시각(= 그만둔 시각)으로 보여 준다
--   COUNTERPART_SHARING_STOPPED: 연결된 상대에게 "상대가 공유를 그만뒀어요"
--   COUNTERPART_SHARING_RESUMED: 연결된 상대에게 "상대가 다시 공유했어요"(하루 묶음, PHOTO_ERASED와 같은 방식)
--   COUNTERPART_WITHDRAWN_REVEALED: 상대 탈퇴 알림 가운데, 내가 공유를 그만둔 동안 상대가 남긴 기록이 이제 보이는 경우(COUNTERPART_WITHDRAWN 대신)
-- V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 그때까지의 주제 전체로 다시 만든다. 기존 열다섯 값은 그대로 둔다(V41 사진 주제 두 개, V44 `AUTOCLOSE_SOON`까지).
-- 번호는 병합 순서대로 정한다: V44(#811)·V45(#823, 주제 없음) 뒤라 V46이다. 주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담고 번호를 다시 정한다(05 in_app_notification).
--
-- 이전 앱과의 호환(04 8장 "저장하는 enum 값 추가", #609): 쓰기는 맞다(이전 앱은 기존 주제만 쓴다). 읽기는 #610 이후 판이 필요하다.
-- 네 주제는 공유 그만두기·다시 공유 입구 스위치(app.sharing.entry.enabled, CONS-3, #314)를 켠 판에서만 새로 생긴다(이미 그만둔 자리의 다시 공유·탈퇴는 꺼져 있어도 만들 수 있으나 prod에는 그런 자리가 없다). 입구가 없으면 공유 중단 자리가 생기지 않아 탈퇴의 REVEALED도 생기지 않는다.
-- 이 주제를 쓰는 판부터는 이 값을 읽지 못하는 이전 판으로 되돌리지 않는다.
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED', 'PHOTO_ERASE_REQUESTED', 'PHOTO_ERASED_ON_REQUEST', 'AUTOCLOSE_SOON', 'SHARING_STOPPED',
        'COUNTERPART_SHARING_STOPPED', 'COUNTERPART_SHARING_RESUMED', 'COUNTERPART_WITHDRAWN_REVEALED'));
