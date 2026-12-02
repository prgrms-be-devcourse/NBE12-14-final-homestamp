-- 정산 자동 마감 예고 알림 주제(06 KEEP-2b, 03 A "(자동) 정산 자동 마감", #537): 자동 마감 기한 30일·7일 전에 양쪽 당사자에게 가는 서비스 안내.
-- 같은 호실·같은 차례는 group_key(`AUTOCLOSE_SOON:<호실>:<30|7>`)로 한 줄만 둔다(ux_in_app_group, V1. 개수는 1에서 늘지 않는다).
--
-- V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 열네 값은 그대로 둔다(V41까지. 주제를 더하는 다른 V 파일이 먼저 들어가면
-- 그 값까지 담아 번호를 다시 정한다, 05 in_app_notification).
--
-- 이전 앱과의 호환: 쓰기는 맞다(이전 앱은 기존 주제만 쓴다). 읽기는 #610(모르는 주제도 목록을 깨지 않게 읽기) 이후 판이면 된다. 이 주제는 자동 마감
-- 작업자(app.settlement.autoclose-worker.enabled)를 켠 판만 만든다(04 8장 "저장하는 enum 값 추가").
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED', 'PHOTO_ERASE_REQUESTED', 'PHOTO_ERASED_ON_REQUEST', 'AUTOCLOSE_SOON'));
