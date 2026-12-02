-- #775 8번: 삭제 기록을 운영 버킷 audit/deletions/에 옮겨 쓰는 작업자(AUDIT_WRITE)가 그 기록 한 줄을 읽는 함수.
-- 앱 역할은 log.deletion_log에 INSERT만 있고(05 0장, grants.sql) 이 함수의 EXECUTE만 더 받는다. 표 직접 SELECT는 주지 않는다.
--
-- 돌려주는 조건: 그 아웃박스 줄이 AUDIT_WRITE이고 작업자가 가져간 중(SENDING)이며, 중복 방지 키가 'audit:<기록 ID>'이고
-- payload의 deletionLogId가 같은 기록일 때만 한 줄. 아니면 빈 결과. 목록·검색·동적 SQL은 두지 않는다.
-- 한계: 앱 역할은 state.outbox를 읽고 고칠 수 있어서, 침해된 앱은 줄 상태를 SENDING으로 되돌려 지난 기록도 읽을 수 있다.
-- 이 조건은 정상 코드의 잘못된 조회를 막는 것이고 침해된 앱을 막는 경계가 아니다(decisions 2026-12-01 #775 8번).
--
-- 돌려주는 칸은 고정이다. phone_hmac은 수신 거부 해제(SMS_OPT_OUT)일 때만 준다(04 8장 복구 ③ 수신 거부 재적용). 그 밖에는 NULL.
CREATE FUNCTION log.deletion_audit_entry(p_outbox_id uuid)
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
       AND o.status = 'SENDING'
       AND o.dedupe_key = 'audit:' || (o.payload ->> 'deletionLogId');
    -- 소문자 UUID 모양일 때만 바꾼다(잘못된 payload로 형 변환 오류를 내지 않고 빈 결과)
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
REVOKE ALL ON FUNCTION log.deletion_audit_entry(uuid) FROM PUBLIC;
