-- #754: 수신 거부(links/stop)한 번호로 초대된 다른 호실 자리를 호실마다 따로 비우는 아웃박스 종류 OPT_OUT_SEAT.
-- 값만 더한다. 이전 판 앱의 아웃박스 쿼리는 모두 종류로 거르거나 ID로만 읽어 이 줄을 꺼내지 않는다(04 8장 "저장하는 enum 값 추가").
-- payload는 {"linkId","roomRecordId","partyId"}만. 번호·번호 HMAC은 넣지 않는다(작업자가 링크의 phone_hmac을 다시 읽음).
ALTER TABLE state.outbox DROP CONSTRAINT outbox_kind_check;
ALTER TABLE state.outbox
    ADD CONSTRAINT outbox_kind_check
        CHECK (kind IN ('SMS', 'S3_DELETE', 'AUDIT_WRITE', 'ORPHAN_CHECK', 'OPT_OUT_SEAT'));
