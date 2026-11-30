-- NOTI-6 다시 보내기(06 4-9 POST /api/notices/{id}/resend, 03 K): 최종 실패한 문자 통지를 보낸 측이 한 번 다시 보내면
-- 같은 응답 요청의 새 통지를 만든다(통지 상태는 앞으로만). 새 통지가 어느 통지를 다시 보낸 것인지 남긴다.
-- 통지마다 한 번은 유니크 인덱스가 지킨다(동시에 눌러도 둘이 생기지 않음). 다시 보낸 통지는 같은 호실의 문자 통지다.
ALTER TABLE state.notice ADD COLUMN resend_of_notice_id uuid;

ALTER TABLE state.notice
    ADD CONSTRAINT fk_notice_resend_of_room FOREIGN KEY (resend_of_notice_id, room_record_id)
        REFERENCES state.notice (id, room_record_id);

ALTER TABLE state.notice
    ADD CONSTRAINT ck_notice_resend_of CHECK (
        resend_of_notice_id IS NULL
        OR (channel = 'SMS' AND response_request_id IS NOT NULL AND resend_of_notice_id <> id));

CREATE UNIQUE INDEX ux_notice_resend_of ON state.notice (resend_of_notice_id)
    WHERE resend_of_notice_id IS NOT NULL;
