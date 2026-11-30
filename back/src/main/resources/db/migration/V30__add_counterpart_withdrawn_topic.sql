-- 상대 탈퇴 알림 주제(03 6-4, 06 KEEP-4b, #314 선행 계약 4): 함께 쓰던 상대가 탈퇴했다. 그 호실에 연결된 남은 회원에게 가는 호실 알림이고 대상은 없다.
-- 건수·이름은 담지 않는다(#370 Q11, #601 A 답). V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 아홉 값은 그대로 둔다(V27 `SMS_DAILY_LIMIT_REACHED`, V28 `PHOTO_ERASED`, V29 `PRIVACY_POLICY_CHANGED`
-- 포함. 주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담아 번호를 다시 정한다, 05 in_app_notification). 이전 버전 앱은 이 주제를 쓰지 않는다.
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN'));
