-- 응답 필요 알림이 증거가 되는 통지 한 줄(NOTI-1, #492). 알림함(in_app_notification)은 30일 뒤·탈퇴하면 지워지고, 통지(notice, IN_APP)는
-- 받는 자리별 통지 증거로 남는다. 같은 응답 요청에 첫 통지와 재통지가 함께 있을 수 있어 response_request_id만으로는 읽음이 어느 통지의
-- 증거인지 정할 수 없으므로, 알림이 자기 통지를 직접 가리킨다.
--
-- 응답 필요(RESPONSE)면 반드시 있고 그 밖의 종류(INFO·SERVICE)면 없다. 같은 호실의 통지만 가리킨다(05 0장 복합 FK, uq_notice_id_room).
-- 이 FK는 ON DELETE 절이 없다(NO ACTION). 통지와 알림은 호실을 지울 때 각자 호실 FK의 CASCADE로 같은 문장에서 지워지고, 알림만 지우는
-- 정리·탈퇴는 통지를 그대로 둔다(통지를 따로 지우는 경로는 없음).
--
-- 기존 행은 없다: 이 버전 전까지 앱은 RESPONSE 알림을 만들지 않았다(#473은 INFO만). 이전 버전 앱은 RESPONSE를 쓰지 않으므로 블루/그린
-- 전환 중에도 새 CHECK에 걸리지 않는다(04 8장 "스키마 변경: 이전 버전 앱과도 맞게").
ALTER TABLE state.in_app_notification
    ADD COLUMN notice_id uuid,
    ADD CONSTRAINT fk_in_app_notification_notice_id_room
        FOREIGN KEY (notice_id, room_record_id) REFERENCES state.notice (id, room_record_id),
    ADD CONSTRAINT ck_in_app_notice_kind CHECK ((kind = 'RESPONSE') = (notice_id IS NOT NULL));
