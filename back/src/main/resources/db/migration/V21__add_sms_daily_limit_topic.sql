-- 계정 하루 문자 한도 알림 주제(06 NOTI-9b, 03 K "한도"): 보낸 사람 계정의 하루 문자 한도에 닿아 문자를 내일 아침으로 미뤘다. 그 회원에게 가는 계정 알림이고
-- 호실·대상은 없다. V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 세 값은 그대로 둔다(주제를 더하는 다른 V 파일이 먼저 들어가면 그
-- 값까지 담아 번호를 다시 정한다, 05 in_app_notification). 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'SMS_DAILY_LIMIT_REACHED'));
