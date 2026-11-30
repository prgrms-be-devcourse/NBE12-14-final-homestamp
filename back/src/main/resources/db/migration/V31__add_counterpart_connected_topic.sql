-- 상대 연결 알림 주제(03 1-4 "연결하는 순간", 06 LINK-1g, #532): 초대받은 사람이 연결했다. 초대한 쪽에 가는 호실 알림이고 대상은 없다. 이름은
-- 담지 않는다(#116). V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 열 값은 그대로 둔다(V27 `SMS_DAILY_LIMIT_REACHED`,
-- V28 `PHOTO_ERASED`, V29 `PRIVACY_POLICY_CHANGED`, V30 `COUNTERPART_WITHDRAWN` 포함. 주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담아 번호를 다시 정한다, 05
-- in_app_notification). 이전 버전 앱은 이 주제를 쓰지 않는다.
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED'));
