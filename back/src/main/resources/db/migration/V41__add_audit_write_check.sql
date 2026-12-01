-- #775 8번 후속: 같은 키의 파일이 이미 있어(412) 운영 확인을 기다리는 AUDIT_WRITE 줄을 운영자가 확인하는 일회성 명령
-- (--audit-write-confirm)이 쓰는 함수와 확인 기록 표. 앱 역할에는 log.deletion_log SELECT를 여전히 주지 않는다.

-- FAILED(운영 확인 대기)인 AUDIT_WRITE 줄의 삭제 기록 한 줄. log.deletion_audit_entry(V39)와 같은 고정 칸·조건이고 상태만 FAILED다.
-- phone_hmac은 SMS_OPT_OUT일 때만 준다. 침해된 앱은 줄 상태를 FAILED로 바꿔 읽을 수 있어 V39와 같은 한계다(decisions 2026-12-01 #775 8번).
CREATE FUNCTION log.deletion_audit_failed_entry(p_outbox_id uuid)
    RETURNS TABLE (
        id            uuid,
        target_kind   varchar,
        target_id     uuid,
        reason        varchar,
        phone_hmac    varchar,
        chain_room_id uuid,
        room_seq      bigint,
        prev_hash     bytea,
        action_hash   bytea,
        created_at    timestamptz
    )
    LANGUAGE plpgsql STABLE SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp AS $$
#variable_conflict use_column
DECLARE
    log_key text;
BEGIN
    SELECT o.payload ->> 'deletionLogId' INTO log_key
      FROM state.outbox o
     WHERE o.id = p_outbox_id
       AND o.kind = 'AUDIT_WRITE'
       AND o.status = 'FAILED'
       AND o.dedupe_key = 'audit:' || (o.payload ->> 'deletionLogId');
    IF log_key IS NULL
        OR log_key !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
        RETURN;
    END IF;
    RETURN QUERY
        SELECT d.id, d.target_kind::varchar, d.target_id, d.reason::varchar,
               CASE WHEN d.target_kind = 'SMS_OPT_OUT' THEN d.phone_hmac::varchar END,
               d.chain_room_id, d.room_seq, d.prev_hash, d.action_hash, d.created_at
          FROM log.deletion_log d
         WHERE d.id = log_key::uuid;
END;
$$;
REVOKE ALL ON FUNCTION log.deletion_audit_failed_entry(uuid) FROM PUBLIC;

-- 운영 확인 한 번의 근거(B, 고치거나 지우지 않음). 결과와 관계없이 확인할 때마다 한 줄. 본문·번호 HMAC은 담지 않는다.
-- result: MATCH(기대 해시와 같아 줄을 DONE으로 바꿈), MISMATCH(다른 내용, 사고), NOT_FOUND(객체 없음),
-- UNVERIFIABLE(권한 없음·체크섬 없음·전체 객체 체크섬 아님 등 확인하지 못함)
CREATE TABLE log.audit_write_check (
    id               uuid PRIMARY KEY,
    outbox_id        uuid         NOT NULL,                 -- FK 없음(아웃박스 정리 뒤에도 보존)
    deletion_log_id  uuid         NOT NULL,                 -- FK 없음
    object_key       varchar(200) NOT NULL,
    result           varchar(20)  NOT NULL CHECK (result IN ('MATCH', 'MISMATCH', 'NOT_FOUND', 'UNVERIFIABLE')),
    format           int          CHECK (format >= 1),      -- 맞은 내용 모양 번호(MATCH일 때만)
    expected_sha256  varchar(64)  NOT NULL,                 -- 지금 모양 번호로 만든 내용의 SHA-256(base64)
    observed_sha256  varchar(64),                           -- 객체의 ChecksumSHA256(없으면 NULL)
    version_id       varchar(1024),                         -- 객체 버전(운영 버킷은 버전 관리)
    checked_at       timestamptz  NOT NULL,
    CHECK ((result = 'MATCH') = (format IS NOT NULL)),
    CHECK (result <> 'MATCH' OR observed_sha256 IS NOT NULL)
);

CREATE TRIGGER trg_audit_write_check_append_only BEFORE UPDATE OR DELETE ON log.audit_write_check
    FOR EACH ROW EXECUTE FUNCTION record.forbid_change();
CREATE TRIGGER trg_audit_write_check_no_truncate BEFORE TRUNCATE ON log.audit_write_check
    FOR EACH STATEMENT EXECUTE FUNCTION record.forbid_change();
