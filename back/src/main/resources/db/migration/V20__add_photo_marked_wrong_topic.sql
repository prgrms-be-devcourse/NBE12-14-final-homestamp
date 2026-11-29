-- 잘못 올린 사진 표시 알림 주제(03 1-3 PHO-9, #485): 상대가 자기가 올린 사진에 "잘못 올린 사진" 표시를 붙였다. 사진을 볼 수 있는 연결된 상대 회원에게
-- 가는 호실 알림이고 대상은 그 사진이다. V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 두 값은 그대로 둔다.
-- 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG'));
