-- 상대 수신 거부 알림 주제(06 NOTI-8a, 03 K "수신 중단", #83): 초대받은 사람이 링크에서 문자 그만 받기를 눌러 초대 번호가 비었다(CLEARED).
-- 그 링크를 발급한 회원에게 가는 호실 알림이고 대상 기록은 없다. 거절된 자리·초대한 측 탈퇴(CLEARED_QUIET)와 번호를 비우지 않은 경우에는 만들지 않는다.
-- V20 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 값은 그대로 둔다(병합 순서에 따라 다른 V 파일이 더한 주제도 함께 넣는다).
-- 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED',
        'COUNTERPART_OPTED_OUT'));
