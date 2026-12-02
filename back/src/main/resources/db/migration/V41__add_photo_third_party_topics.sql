-- 사진 속 다른 사람의 요청 알림 주제(06 PHO-7·7a, 03 6-1 "다른 사람의 정보", #691). 둘 다 올린 측에게만 가는 호실 알림이고 대상은 그 사진이다.
-- PHOTO_ERASE_REQUESTED: 요청을 받아 올린 측에 알림(운영 명령). PHOTO_ERASED_ON_REQUEST: 기한 뒤 운영 명령으로 파일을 지운 뒤 알림.
-- V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 열두 값은 그대로 둔다(V32까지. 주제를 더하는 다른 V 파일이 먼저 들어가면
-- 그 값까지 담아 번호를 다시 정한다, 05 in_app_notification).
--
-- 이전 앱과의 호환: 쓰기는 맞다(이전 앱은 기존 주제만 쓴다). 읽기는 #610(모르는 주제도 목록을 깨지 않게 읽기) 이후 판이면 된다. 두 주제는 운영 명령을 돌릴
-- 때만 생긴다(04 8장 "저장하는 enum 값 추가").
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED', 'PHOTO_ERASE_REQUESTED', 'PHOTO_ERASED_ON_REQUEST'));
