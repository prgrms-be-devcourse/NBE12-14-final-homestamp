-- [임시 번호] V 번호는 확정하지 않았다. #499(ck_in_app_topic에 REQUEST_UNCONFIRMED)가 머지된 뒤 그때 dev의 다음 번호로 바꾸고,
-- 아래 CHECK도 그때 있는 주제 전체로 다시 쓴다(#332 D 답 7254005083: 나중에 들어가는 쪽이 그때까지의 주제를 모두 담는다).
--
-- 처리방침 변경 알림(06 CONS-4c, #332). 처리방침은 확인 대상이 아니라(CONS-1a) member_acknowledgement에 두지 않고, 회원에게 알린 처리방침 판을
-- member 칸에 둔다. 알림 행(in_app_notification)은 판을 담지 않고 30일 뒤 지워져 "이 판을 알렸는가"의 기록으로 쓸 수 없다.
--
-- 기본값 'v1': 이 칸이 생기기 전 회원과, 블루/그린 전환 중 이전 앱이 만든 회원(이 칸을 모름)은 첫 판 v1을 본 것으로 둔다. 그래야 배포 직후 모두에게
-- 알림이 가지 않는다. 새 앱은 가입할 때 지금 판(terms.version.privacy-policy)을 직접 적으므로 기본값을 쓰지 않는다.
ALTER TABLE state.member
    ADD COLUMN privacy_policy_notified_version varchar(20) NOT NULL DEFAULT 'v1';

-- 서비스 안 알림 주제에 처리방침 변경(PRIVACY_POLICY_CHANGED, 서비스 안내·계정 알림)을 더한다. 주제를 더할 때마다 CHECK를 다시 만든다(V16).
-- 이전 앱은 기존 주제만 쓰므로 블루/그린 전환 중에도 새 CHECK에 걸리지 않는다(04 8장 "스키마 변경: 이전 버전 앱과도 맞게").
ALTER TABLE state.in_app_notification
    DROP CONSTRAINT ck_in_app_topic,
    ADD CONSTRAINT ck_in_app_topic CHECK (topic IS NULL OR topic IN (
        'PHONE_VERIFICATION_RELEASED', 'REPAIR_PHOTO_ADDED', 'PRIVACY_POLICY_CHANGED'));
