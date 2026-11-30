-- 비밀번호 변경·재설정 알림 주제(06 ACC-4a·5b, 03 L, #606). 계정 주인에게 "비밀번호가 바뀌었어요"를 알리는 서비스 안내·계정 알림이고 호실·대상은 없다.
-- 문자(계정 보안 문자)는 D 발송기 몫이라 여기서 다루지 않는다(#261). V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 다시 만든다. 기존 열한 값은 그대로 둔다
-- (V28 `PHOTO_ERASED`, V29 `PRIVACY_POLICY_CHANGED`, V30 `COUNTERPART_WITHDRAWN`, V31 `COUNTERPART_CONNECTED` 포함. 주제를 더하는 다른 V 파일이 먼저 들어가면
-- 그 값까지 담아 번호를 다시 정한다, 05 in_app_notification).
--
-- 이전 앱과의 호환: 쓰기는 맞다(이전 앱은 기존 주제만 쓰므로 블루/그린 전환 중에도 새 CHECK에 걸리지 않는다, 04 8장 "스키마 변경: 이전 버전 앱과도 맞게").
-- 읽기는 #610(모르는 주제도 목록을 깨지 않게 읽기) 이후 판이 필요하다. 비밀번호 변경은 자주 일어나 배포 직후부터 이 주제가 저장되므로, #610 이전 판으로 되돌리면
-- 그 회원의 알림 목록이 깨진다. 되돌릴 판은 DB의 값을 모두 읽는 판만이다(#626, 04 8장 "저장하는 enum 값 추가").
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED'));
