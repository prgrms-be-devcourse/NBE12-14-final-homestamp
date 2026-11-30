-- 수리비 전체 금액 변경 알림 주제(03 E "(자동) 지불 합계 변경", 06 MONEY-3b·3e, #224): 같이 확인된 지불의 합이 바뀌어 수리비 합의가 풀렸거나
-- 기다리던 안이 금액이 바뀌어 닫혔다. 두 당사자 회원에게 가는 호실 알림이고 대상은 그 수리 건이다. V20 머리말대로 주제를 더할 때마다 ck_in_app_topic을
-- 다시 만든다. 기존 세 값은 그대로 둔다(주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담아 번호를 다시 정한다).
-- 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED'));
