-- 탈퇴 부분 삭제 ①(V37 state.purge_withdrawal_draft)의 "지운 사진이면 남김" 조건에서 탈퇴로 지운 사진만 뺀다(#775 5번, A 7333316735,
-- B 7333470670·C 7333807462·D 7333480565 동의). 함수 본문은 V37과 같고 아래 한 줄만 다르다.
--   V37: photo_visibility.erased_at IS NOT NULL                                → KEPT_REFERENCED
--   V44: photo_visibility.erased_at IS NOT NULL AND erase_reason <> 'WITHDRAWAL' → KEPT_REFERENCED
-- 이유: 탈퇴 트랜잭션(RoomWithdrawalService.leave)이 공동 기록에서 탈퇴자의 지불 증빙 파일을 먼저 지우면(#789, erase_reason WITHDRAWAL)
-- 같은 탈퇴가 목록에 넣은 보인 적 없는 초안이 이 조건에 걸려 지워지지 않았다(03 6-4). 남기는 이유는 ERASE_PHOTO 행동이 그 사진을 가리키기
-- 때문인데, 탈퇴로 지운 사진은 가리키는 행동이 없다. PRIVACY·THIRD_PARTY는 행동이 가리키므로 그대로 남긴다(ERASE_PHOTO 행동 조건도 그대로).
-- V1 CHECK ((erased_at IS NULL) = (erase_reason IS NULL))로 지운 사진은 늘 사유가 있어 NULL 비교로 새지 않는다.
-- 초안이 지워지면 사진 행도 지워지고 PHOTO 삭제 기록이 남는다. 파일 삭제(S3_DELETE)는 탈퇴 때 이미 넣은 줄과 같은 키라 한 줄만 남는다.
-- CREATE OR REPLACE는 소유자·SECURITY DEFINER·EXECUTE 권한(삭제 작업 역할만, grants.sql)을 그대로 둔다. PUBLIC 회수는 V37과 같게 다시 한다.
-- V43 purge_withdrawal_stopped의 같은 조건은 진행 상황·사진 추가 사진만 다뤄 지불 증빙과 겹치지 않아 고치지 않는다.
CREATE OR REPLACE FUNCTION state.purge_withdrawal_draft(
    p_room_id uuid, p_target_kind text, p_target_id uuid, p_created_at timestamptz)
    RETURNS text LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    previous_purge text := current_setting('app.purge', true);
    connected_at timestamptz;
    author text;
    shown_at timestamptz;
    cases uuid[] := '{}';
    payments uuid[] := '{}';
    inspections uuid[] := '{}';
    items uuid[] := '{}';
    causes uuid[];
    notes uuid[];
    proposals uuid[];
    photos uuid[];
    subtree uuid[];
BEGIN
    IF p_created_at IS NULL THEN
        RAISE EXCEPTION 'audit timestamp is required';
    END IF;
    IF p_target_kind IS NULL OR p_target_kind NOT IN ('REPAIR_CASE', 'PAYMENT', 'INSPECTION') THEN
        RAISE EXCEPTION 'unknown withdrawal draft kind %', p_target_kind;
    END IF;

    -- 행동을 쓰는 앱과 같은 순서로 호실부터 잠근다.
    SELECT counterpart_first_connected_at INTO connected_at
    FROM state.room_record WHERE id = p_room_id FOR UPDATE;
    IF NOT FOUND THEN
        RETURN 'NOT_FOUND';
    END IF;
    IF connected_at IS NULL THEN
        RAISE EXCEPTION 'room % was never connected; it is purged as a whole', p_room_id;
    END IF;

    IF p_target_kind = 'REPAIR_CASE' THEN
        SELECT created_by_side, first_shown_at INTO author, shown_at
        FROM state.repair_case WHERE id = p_target_id AND room_record_id = p_room_id FOR UPDATE;
        IF NOT FOUND THEN
            RETURN 'NOT_FOUND';
        END IF;
        cases := ARRAY[p_target_id];
        SELECT coalesce(array_agg(id), '{}') INTO payments
        FROM state.payment WHERE repair_case_id = p_target_id AND room_record_id = p_room_id;
    ELSIF p_target_kind = 'PAYMENT' THEN
        SELECT v.recorded_by_side, p.first_shown_at INTO author, shown_at
        FROM state.payment p
        JOIN record.payment_version v ON v.payment_id = p.id AND v.room_record_id = p.room_record_id AND v.no = 1
        WHERE p.id = p_target_id AND p.room_record_id = p_room_id
        FOR UPDATE OF p;
        IF NOT FOUND THEN
            RETURN 'NOT_FOUND';
        END IF;
        payments := ARRAY[p_target_id];
    ELSE
        SELECT author_side, first_shown_at INTO author, shown_at
        FROM state.inspection WHERE id = p_target_id AND room_record_id = p_room_id FOR UPDATE;
        IF NOT FOUND THEN
            RETURN 'NOT_FOUND';
        END IF;
        inspections := ARRAY[p_target_id];
        SELECT coalesce(array_agg(id), '{}') INTO items
        FROM state.inspection_item WHERE inspection_id = p_target_id AND room_record_id = p_room_id;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM state.party
        WHERE room_record_id = p_room_id AND side = author AND status = 'WITHDRAWN'
    ) THEN
        RAISE EXCEPTION 'draft author % has not withdrawn from room %', author, p_room_id;
    END IF;
    IF shown_at IS NOT NULL THEN
        RETURN 'KEPT_SHOWN';
    END IF;

    SELECT coalesce(array_agg(id), '{}') INTO causes FROM record.cause_note WHERE repair_case_id = ANY (cases);
    SELECT coalesce(array_agg(id), '{}') INTO notes FROM record.progress_note WHERE repair_case_id = ANY (cases);
    SELECT coalesce(array_agg(id), '{}') INTO proposals FROM record.proposal WHERE repair_case_id = ANY (cases);
    SELECT coalesce(array_agg(id), '{}') INTO photos
    FROM record.photo
    WHERE repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR cause_note_id = ANY (causes)
       OR progress_note_id = ANY (notes) OR inspection_id = ANY (inspections) OR inspection_item_id = ANY (items);
    subtree := cases || payments || inspections || items || causes || notes || proposals || photos;

    -- 애매하면 남긴다(06 KEEP-4j, 05 2-10 "다른 기록이 가리키면 보인 것으로 본다").
    -- 지불은 공개 시각만으로 초안이라고 보지 않는다(C 6132480824): #692(만들 때)·#716(연결 때) 전에는 상대가 볼 수 있었어도
    -- first_shown_at을 채우지 않았다. 연결된 적 있는 호실에서 지불이 상대에게 한 번도 보이지 않는 경우는 상대가 지금 공유를 그만둔 채이고
    -- 그 뒤에 기록한 것뿐이라(05 2-10, 03 3-1), 그 밖의 지불(과 그 증빙 사진)은 보였을 수 있는 것으로 보고 남긴다.
    IF EXISTS (
           SELECT 1 FROM state.payment p
           WHERE p.id = ANY (payments)
             AND NOT EXISTS (
                 SELECT 1 FROM state.party o
                 WHERE o.room_record_id = p_room_id AND o.side <> author
                   AND o.sharing_stopped_at IS NOT NULL AND o.sharing_stopped_at < p.created_at))
       OR EXISTS (SELECT 1 FROM state.payment WHERE id = ANY (payments) AND first_shown_at IS NOT NULL)
       OR EXISTS (SELECT 1 FROM record.payment_version WHERE payment_id = ANY (payments) AND recorded_by_side <> author)
       OR EXISTS (SELECT 1 FROM state.inspection_item WHERE id = ANY (items) AND added_by_side <> author)
       OR EXISTS (SELECT 1 FROM record.cause_note WHERE id = ANY (causes) AND side <> author)
       OR EXISTS (SELECT 1 FROM record.progress_note WHERE id = ANY (notes) AND side <> author)
       OR EXISTS (SELECT 1 FROM state.progress_note_response WHERE progress_note_id = ANY (notes))
       OR EXISTS (SELECT 1 FROM record.proposal WHERE id = ANY (proposals) AND proposed_by_side <> author)
       OR EXISTS (SELECT 1 FROM record.photo WHERE id = ANY (photos) AND uploaded_by_side <> author)
       OR EXISTS (SELECT 1 FROM record.photo WHERE redacted_from_photo_id = ANY (photos) AND NOT (id = ANY (photos)))
       OR EXISTS (SELECT 1 FROM state.photo_visibility WHERE photo_id = ANY (photos) AND erased_at IS NOT NULL
                                                     AND erase_reason <> 'WITHDRAWAL')
       -- 보충은 상대가 보류·이견을 단 뒤에만 생겨 초안에는 없다. 붙어 있으면 FK로 지울 수도 없어 남긴다(#775 B)
       OR EXISTS (
           SELECT 1 FROM record.supplement
           WHERE repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR inspection_item_id = ANY (items))
       OR EXISTS (SELECT 1 FROM state.repair_case WHERE previous_case_id = ANY (cases) AND NOT (id = ANY (cases)))
       OR EXISTS (SELECT 1 FROM state.settlement_item WHERE repair_case_id = ANY (cases))
       OR EXISTS (SELECT 1 FROM state.link WHERE repair_case_id = ANY (cases) OR inspection_id = ANY (inspections))
       OR EXISTS (
           SELECT 1 FROM state.response_request
           WHERE repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR inspection_id = ANY (inspections)
              OR inspection_item_id = ANY (items) OR progress_note_id = ANY (notes))
       OR EXISTS (
           SELECT 1 FROM state.correction_request
           WHERE repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR inspection_item_id = ANY (items))
       OR EXISTS (SELECT 1 FROM state.in_app_notification WHERE target_id = ANY (subtree))
       OR EXISTS (
           SELECT 1 FROM record.action
           WHERE room_record_id = p_room_id
             AND (repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR inspection_id = ANY (inspections)
                  OR inspection_item_id = ANY (items) OR cause_note_id = ANY (causes)
                  OR progress_note_id = ANY (notes) OR proposal_id = ANY (proposals) OR photo_id = ANY (photos))
             AND (actor_side IS DISTINCT FROM author OR type = 'ERASE_PHOTO'))
    THEN
        -- 판별 실패는 머리 종류와 WITHDRAWAL_KEPT로 한 번만 남긴다(#775 Q3 B 제안). ACTION으로 남기면 #760 체인 검증에서
        -- 남은 행동과 같은 번호가 두 곳에 있게 된다. 운영 점검이 reason으로 따로 센다.
        IF NOT EXISTS (SELECT 1 FROM log.deletion_log
                       WHERE target_kind = p_target_kind AND target_id = p_target_id AND reason = 'WITHDRAWAL_KEPT') THEN
            WITH kept AS (
                INSERT INTO log.deletion_log (id, target_kind, target_id, reason, created_at)
                VALUES (pg_catalog.uuidv7(), p_target_kind, p_target_id, 'WITHDRAWAL_KEPT', p_created_at)
                RETURNING id
            )
            INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at,
                                      version)
            SELECT pg_catalog.uuidv7(), 'AUDIT_WRITE', 'audit:' || id, jsonb_build_object('deletionLogId', id),
                   'PENDING', 0, p_created_at, p_created_at, 0
            FROM kept;
        END IF;
        RETURN 'KEPT_REFERENCED';
    END IF;

    -- 삭제 감사를 먼저 남긴다: 행동(체인 칸 네 개), 사진, 머리. 감사마다 AUDIT_WRITE 하나.
    WITH audited AS (
        INSERT INTO log.deletion_log (id, target_kind, target_id, reason, chain_room_id, room_seq, prev_hash,
                                      action_hash, created_at)
        SELECT pg_catalog.uuidv7(), 'ACTION', a.id, 'WITHDRAWAL', a.room_record_id, a.room_seq, a.prev_hash, a.hash,
               p_created_at
        FROM record.action a
        WHERE a.room_record_id = p_room_id
          AND (a.repair_case_id = ANY (cases) OR a.payment_id = ANY (payments) OR a.inspection_id = ANY (inspections)
               OR a.inspection_item_id = ANY (items) OR a.cause_note_id = ANY (causes)
               OR a.progress_note_id = ANY (notes) OR a.proposal_id = ANY (proposals) OR a.photo_id = ANY (photos))
        UNION ALL
        SELECT pg_catalog.uuidv7(), 'PHOTO', p.id, 'WITHDRAWAL', NULL, NULL, NULL, NULL, p_created_at
        FROM record.photo p WHERE p.id = ANY (photos)
        UNION ALL
        SELECT pg_catalog.uuidv7(), p_target_kind, p_target_id, 'WITHDRAWAL', NULL, NULL, NULL, NULL, p_created_at
        RETURNING id
    )
    INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
    SELECT pg_catalog.uuidv7(), 'AUDIT_WRITE', 'audit:' || id, jsonb_build_object('deletionLogId', id), 'PENDING', 0,
           p_created_at, p_created_at, 0
    FROM audited;

    -- 파일은 DB 삭제와 같은 트랜잭션의 아웃박스로 지운다(런북 3단계). 이미 지우기 줄이 있으면 그대로 둔다.
    INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
    SELECT pg_catalog.uuidv7(), 'S3_DELETE', 's3-delete:' || original_key,
           jsonb_build_object('originalKey', original_key, 'thumbKey', thumb_key), 'PENDING', 0, p_created_at,
           p_created_at, 0
    FROM record.photo WHERE id = ANY (photos)
    ON CONFLICT (dedupe_key) DO NOTHING;

    -- 외래 키 때문에 행동 → 딸린 행 → 머리 순서로 지운다. 머리 → 지금 판 FK는 지연 검사라 판을 먼저 지워도 된다.
    PERFORM set_config('app.purge', 'on', true);
    DELETE FROM record.action
    WHERE room_record_id = p_room_id
      AND (repair_case_id = ANY (cases) OR payment_id = ANY (payments) OR inspection_id = ANY (inspections)
           OR inspection_item_id = ANY (items) OR cause_note_id = ANY (causes)
           OR progress_note_id = ANY (notes) OR proposal_id = ANY (proposals) OR photo_id = ANY (photos));
    UPDATE state.repair_case SET current_proposal_id = NULL, agreed_proposal_id = NULL WHERE id = ANY (cases);
    DELETE FROM state.photo_visibility WHERE photo_id = ANY (photos);
    DELETE FROM record.photo WHERE id = ANY (photos);
    DELETE FROM record.proposal_line WHERE proposal_id = ANY (proposals);
    DELETE FROM record.proposal WHERE id = ANY (proposals);
    DELETE FROM record.progress_note WHERE id = ANY (notes);
    DELETE FROM record.cause_note WHERE id = ANY (causes);
    DELETE FROM record.payment_version WHERE payment_id = ANY (payments);
    DELETE FROM state.payment WHERE id = ANY (payments);
    DELETE FROM record.inspection_item_version WHERE inspection_item_id = ANY (items);
    DELETE FROM state.inspection_item WHERE id = ANY (items);
    DELETE FROM state.inspection WHERE id = ANY (inspections);
    DELETE FROM record.repair_content WHERE repair_case_id = ANY (cases);
    DELETE FROM state.repair_case WHERE id = ANY (cases);
    PERFORM set_config('app.purge', COALESCE(previous_purge, 'off'), true);
    RETURN 'DELETED';
END;
$$;
REVOKE ALL ON FUNCTION state.purge_withdrawal_draft(uuid, text, uuid, timestamptz) FROM PUBLIC;
