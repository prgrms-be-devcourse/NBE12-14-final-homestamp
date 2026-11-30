-- 개인정보 사진 지우기 알림 주제(03 6-1 PHO-5, 06 NOTI-7b, #485): 상대가 자기가 올린 사진을 지웠다. 같은 날 같은 호실은 group_key 한 줄에
-- group_count만 더한다(V1 ux_in_app_group). V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 일곱 값(V27까지)은 그대로 둔다.
-- 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED'));
