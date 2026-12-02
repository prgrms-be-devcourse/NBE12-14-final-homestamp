-- 거주 종료 안내 알림 주제(03 A 204 "(자동) 거주 종료 안내", 08 부록 "거주 종료 안내", #821).
--   RESIDENCE_ENDED: 거주 종료가 되는 트랜잭션에서 연결된 양쪽 회원에게 한 번 남기는 호실 알림. 대상 기록은 없고 문자는 없다.
--   닫힌 확인 요청 수와 자동 마감 예정일은 저장하지 않고 알림 목록을 읽을 때 채운다(response_request·room_record, #821 A 7334773263).
-- V16 머리말대로 주제를 더할 때마다 ck_in_app_topic을 그때까지의 주제 전체로 다시 만든다. 기존 열아홉 값은 그대로 둔다(V46 공유 주제 네 개까지).
-- 번호는 병합 순서대로 정한다: V46(#822) 뒤라 V47이다. 주제를 더하는 다른 V 파일이 먼저 들어가면 그 값까지 담고 번호를 다시 정한다(05 in_app_notification).
--
-- 이전 앱과의 호환(04 8장 "저장하는 enum 값 추가", #609): 쓰기는 맞다(이전 앱은 기존 주제만 쓴다). 읽기는 #610 이후 판이 필요하다.
-- 이 주제를 쓰는 판부터는 이 값을 읽지 못하는 이전 판으로 되돌리지 않는다.
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PHOTO_MARKED_WRONG', 'REPAIR_TOTAL_CHANGED', 'COUNTERPART_OPTED_OUT',
        'REQUEST_UNCONFIRMED', 'SMS_DAILY_LIMIT_REACHED', 'PHOTO_ERASED', 'PRIVACY_POLICY_CHANGED', 'COUNTERPART_WITHDRAWN',
        'COUNTERPART_CONNECTED', 'PASSWORD_CHANGED', 'PHOTO_ERASE_REQUESTED', 'PHOTO_ERASED_ON_REQUEST', 'AUTOCLOSE_SOON', 'SHARING_STOPPED',
        'COUNTERPART_SHARING_STOPPED', 'COUNTERPART_SHARING_RESUMED', 'COUNTERPART_WITHDRAWN_REVEALED', 'RESIDENCE_ENDED'));
