-- 미확인 알림 주제(K-11, #370 A-9): 내가 보낸 확인 요청에 상대가 답하지 않아 미확인이 됐다(03 1-1 "미확인"). 요청한 측 회원에게 가는 호실 알림이고
-- 대상은 그 요청의 대상이다. V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 다섯 값은 그대로 둔다(V24 `COUNTERPART_OPTED_OUT` 포함. V20 `PHOTO_MARKED_WRONG`, V21 `REPAIR_TOTAL_CHANGED` 포함).
-- 이전 버전 앱은 이 주제를 쓰지 않으므로 블루/그린 전환 중에도 맞는다(04 8장).
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED'));
