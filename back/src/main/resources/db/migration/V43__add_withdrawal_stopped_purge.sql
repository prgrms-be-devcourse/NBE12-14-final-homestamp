-- 탈퇴 부분 삭제 ②(#775 4번, 05 2-10 ②, 03 6-4, 06 KEEP-4g·4i·4j). (#790, dev V42 다음 번호)
-- 탈퇴자 측이 자기의 지금 공유 중단(sharing_stopped_at) 뒤에 남긴, 상대가 본 적 없는 행동 하나와 그 행동이 만든 행을 지운다.
-- 대상은 행동 하나다: 탈퇴 저장(RoomWithdrawalService.addPurgeTargets)이 #314 판단 규칙 WithdrawalUnseen.partialItems()·livingConfirmations()로 고른 단위와 같다(전에 보인 수리 건에 남긴 진행 상황·사진 추가).
--   NOTE_PROGRESS  그 진행 상황 행(같은 수리 건·시각·측, ProgressNoteRepository.findIdByAction)과 payload photos의 사진
--   ADD_PHOTO      payload photos의 사진
--   CONFIRM_LIVING 행동만(대상 없음, 03 6-4 "나만 보는 기록 전부"). B 7330965917 동의, 상태 행에 남는 값이 없음. 탈퇴 저장이 WithdrawalUnseen.livingConfirmations()로 목록에 넣는다
-- ① 대상 목록(withdrawal_purge_target의 REPAIR_CASE)에 든 수리 건은 ①(purge_withdrawal_draft)이 건째로 맡는다. 그 건에 남긴 행동이 오면
-- 지우지 않고 KEPT_REFERENCED로 돌려준다(삭제 기록은 ①이 남김). 공개 시각이 비었다는 것만으로는 맡기지 않는다(C 6143801504).
--
-- 부르는 쪽: 삭제 작업 역할만(앱에는 EXECUTE 없음, db/grants/grants.sql). 목록(state.withdrawal_purge_target)의 ACTION 줄을 삭제 작업이 넘긴다.
--
-- 돌려주는 값(①과 같은 이름, 결과 줄을 바꾸지 않음)
--   DELETED          지웠다
--   NOT_FOUND        그 호실에 그 행동이 없다(이미 지움). 다시 불러도 같은 결과
--   KEPT_SHOWN       탈퇴자가 지금 공유를 그만둔 채가 아니거나, 그만두기 전(같은 시각 포함)에 남긴 행동이다(상대에게 보였음)
--   KEPT_REFERENCED  애매하면 남긴다(KEEP-4j). #314 규칙과 같은 조건: 붙은 사진 가운데 지운 사진(누가 지웠든, photo_visibility 또는
--                    ERASE_PHOTO)이 있음. 그 밖의 아래 조건은 그만둔 동안 남긴 행에는 생기지 않아야 하는데(상대가 볼 수 없고 그만둔 사람은
--                    요청·고치기를 못 함, #314 7313832422) 생겼으면 버그라 지우지 않고 남겨 운영 점검에서 센다: 가린 사본, 다른 행동이 그
--                    진행 상황·사진을 가리킴, 진행 상황 답, 응답 요청, 서비스 안 알림.
--                    삭제 기록에 진행 상황은 PROGRESS_NOTE, 사진은 PHOTO로 reason WITHDRAWAL_KEPT 한 줄(+ AUDIT_WRITE)을 처음 한 번만 남긴다.
-- 거절(예외): 시각이 없음, 모르는 행동 종류, 행동을 남긴 측 자리가 탈퇴함이 아님, NOTE_PROGRESS의 진행 상황 행이 없거나 여러 줄.
--
-- 지울 때 남기는 것(같은 트랜잭션, ①과 같음): 행동은 deletion_log ACTION(원본 번호·이전 해시·해시), 진행 상황은 PROGRESS_NOTE,
-- 사진마다 PHOTO, 감사마다 AUDIT_WRITE, 사진마다 S3_DELETE(s3-delete:<원본 키>, 이미 있으면 그대로). 체인 머리는 고치지 않는다(V9).
CREATE FUNCTION state.purge_withdrawal_stopped(p_room_id uuid, p_action_id uuid, p_created_at timestamptz)
    RETURNS text LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp AS $$
DECLARE
    previous_purge text := current_setting('app.purge', true);
    act record;
    stopped_at timestamptz;
    seat_status text;
    note uuid;
    photos uuid[] := '{}';
    kept_targets record;
BEGIN
    IF p_created_at IS NULL THEN
        RAISE EXCEPTION 'audit timestamp is required';
    END IF;

    -- 행동을 쓰는 앱과 같은 순서로 호실부터 잠근다.
    PERFORM 1 FROM state.room_record WHERE id = p_room_id FOR UPDATE;
    IF NOT FOUND THEN
        RETURN 'NOT_FOUND';
    END IF;
    SELECT id, type, actor_side, created_at, repair_case_id, payload INTO act
    FROM record.action WHERE id = p_action_id AND room_record_id = p_room_id;
    IF NOT FOUND THEN
        RETURN 'NOT_FOUND';
    END IF;
    IF act.type NOT IN ('NOTE_PROGRESS', 'ADD_PHOTO', 'CONFIRM_LIVING') THEN
        RAISE EXCEPTION 'unknown withdrawal stopped action type %', act.type;
    END IF;

    SELECT status, sharing_stopped_at INTO seat_status, stopped_at
    FROM state.party WHERE room_record_id = p_room_id AND side = act.actor_side;
    IF seat_status IS DISTINCT FROM 'WITHDRAWN' THEN
        RAISE EXCEPTION 'action author % has not withdrawn from room %', act.actor_side, p_room_id;
    END IF;
    -- 지금 중단 뒤에 남긴 것만(KEEP-4i: 다시 공유했다 또 그만뒀으면 지금 중단 뒤만). 같은 시각은 보였던 것으로 본다(#314 규칙 isAfter와 같음).
    IF stopped_at IS NULL OR act.created_at <= stopped_at THEN
        RETURN 'KEPT_SHOWN';
    END IF;

    -- 그 수리 건이 실제로 ① 대상 목록(REPAIR_CASE)에 들어 있을 때만 ①에 맡긴다(C 6143801504). ①이 건째로 지우면 이 행동도 함께 지워지고,
    -- 남기면 이 행동도 남는다. 감사는 ①이 건 단위로 남긴다. 공개 시각(first_shown_at)이 비었다는 것만으로는 맡기지 않는다: 연결 전에 상대가
    -- 만든 건은 연결 뒤 보여도 비어 있을 수 있고(#716 전), 그 건은 ① 대상이 아니라 ②가 지우지 않으면 아무도 지우지 않는다.
    IF act.repair_case_id IS NOT NULL AND EXISTS (
        SELECT 1 FROM state.withdrawal_purge_target
        WHERE room_record_id = p_room_id AND target_kind = 'REPAIR_CASE' AND target_id = act.repair_case_id
    ) THEN
        RETURN 'KEPT_REFERENCED';
    END IF;

    -- 진행 상황 행은 정확히 한 줄이어야 한다(B 4762900740). 0줄이면 행동만 지우고 진행 상황·그 사진이 남고, 여러 줄이면 하나를 조용히 고르게
    -- 되므로 둘 다 거절해 아무것도 지우지 않는다(늘 지키는 원칙 8, 막히는 쪽). 정상 데이터는 같은 저장의 한 줄이다(findIdByAction).
    IF act.type = 'NOTE_PROGRESS' THEN
        BEGIN
            SELECT n.id INTO STRICT note FROM record.progress_note n
            WHERE n.room_record_id = p_room_id AND n.repair_case_id = act.repair_case_id
              AND n.created_at = act.created_at AND n.side = act.actor_side;
        EXCEPTION
            WHEN NO_DATA_FOUND THEN
                RAISE EXCEPTION 'progress note of action % not found', p_action_id;
            WHEN TOO_MANY_ROWS THEN
                RAISE EXCEPTION 'progress note of action % is not unique', p_action_id;
        END;
    END IF;
    SELECT coalesce(array_agg(p.id), '{}') INTO photos
    FROM record.photo p
    WHERE p.room_record_id = p_room_id
      AND (p.id IN (SELECT (e ->> 'photoId')::uuid
                    FROM jsonb_array_elements(coalesce(act.payload -> 'photos', '[]'::jsonb)) e)
           OR (note IS NOT NULL AND p.progress_note_id = note));

    -- 애매하면 남긴다(06 KEEP-4j). 첫 조건이 #314 WithdrawalUnseen과 같은 판단이고, 나머지는 생기지 않아야 하는 안전 조건이다.
    IF EXISTS (SELECT 1 FROM state.photo_visibility WHERE photo_id = ANY (photos) AND erased_at IS NOT NULL)
       OR EXISTS (SELECT 1 FROM record.action
                  WHERE room_record_id = p_room_id AND type = 'ERASE_PHOTO' AND photo_id = ANY (photos))
       OR EXISTS (SELECT 1 FROM record.photo WHERE redacted_from_photo_id = ANY (photos))
       OR EXISTS (SELECT 1 FROM record.action
                  WHERE room_record_id = p_room_id AND id <> p_action_id
                    AND (photo_id = ANY (photos) OR (note IS NOT NULL AND progress_note_id = note)))
       OR (note IS NOT NULL AND EXISTS (SELECT 1 FROM state.progress_note_response WHERE progress_note_id = note))
       OR (note IS NOT NULL AND EXISTS (SELECT 1 FROM state.response_request WHERE progress_note_id = note))
       OR EXISTS (SELECT 1 FROM state.in_app_notification
                  WHERE target_id = ANY (photos) OR (note IS NOT NULL AND target_id = note))
    THEN
        -- 판별 실패는 지운 것과 같은 단위(진행 상황·사진)로 한 번만 남긴다(#775 Q3). ACTION으로는 남기지 않는다(#760 체인 검증).
        FOR kept_targets IN
            SELECT 'PROGRESS_NOTE' AS kind, note AS id WHERE note IS NOT NULL
            UNION ALL
            SELECT 'PHOTO', unnest(photos)
        LOOP
            IF NOT EXISTS (SELECT 1 FROM log.deletion_log
                           WHERE target_kind = kept_targets.kind AND target_id = kept_targets.id
                             AND reason = 'WITHDRAWAL_KEPT') THEN
                WITH kept AS (
                    INSERT INTO log.deletion_log (id, target_kind, target_id, reason, created_at)
                    VALUES (pg_catalog.uuidv7(), kept_targets.kind, kept_targets.id, 'WITHDRAWAL_KEPT', p_created_at)
                    RETURNING id
                )
                INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at,
                                          version)
                SELECT pg_catalog.uuidv7(), 'AUDIT_WRITE', 'audit:' || id, jsonb_build_object('deletionLogId', id),
                       'PENDING', 0, p_created_at, p_created_at, 0
                FROM kept;
            END IF;
        END LOOP;
        RETURN 'KEPT_REFERENCED';
    END IF;

    -- 삭제 감사를 먼저 남긴다: 행동(체인 칸 네 개), 진행 상황, 사진. 감사마다 AUDIT_WRITE 하나.
    WITH audited AS (
        INSERT INTO log.deletion_log (id, target_kind, target_id, reason, chain_room_id, room_seq, prev_hash,
                                      action_hash, created_at)
        SELECT pg_catalog.uuidv7(), 'ACTION', a.id, 'WITHDRAWAL', a.room_record_id, a.room_seq, a.prev_hash, a.hash,
               p_created_at
        FROM record.action a WHERE a.id = p_action_id
        UNION ALL
        SELECT pg_catalog.uuidv7(), 'PROGRESS_NOTE', note, 'WITHDRAWAL', NULL, NULL, NULL, NULL, p_created_at
        WHERE note IS NOT NULL
        UNION ALL
        SELECT pg_catalog.uuidv7(), 'PHOTO', p.id, 'WITHDRAWAL', NULL, NULL, NULL, NULL, p_created_at
        FROM record.photo p WHERE p.id = ANY (photos)
        RETURNING id
    )
    INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
    SELECT pg_catalog.uuidv7(), 'AUDIT_WRITE', 'audit:' || id, jsonb_build_object('deletionLogId', id), 'PENDING', 0,
           p_created_at, p_created_at, 0
    FROM audited;

    -- 파일은 DB 삭제와 같은 트랜잭션의 아웃박스로 지운다(런북 3단계, C 7313832422). 이미 지우기 줄이 있으면 그대로 둔다.
    INSERT INTO state.outbox (id, kind, dedupe_key, payload, status, attempts, next_attempt_at, created_at, version)
    SELECT pg_catalog.uuidv7(), 'S3_DELETE', 's3-delete:' || original_key,
           jsonb_build_object('originalKey', original_key, 'thumbKey', thumb_key), 'PENDING', 0, p_created_at,
           p_created_at, 0
    FROM record.photo WHERE id = ANY (photos)
    ON CONFLICT (dedupe_key) DO NOTHING;

    -- 외래 키 때문에 행동 → 사진 → 진행 상황 순서로 지운다.
    PERFORM set_config('app.purge', 'on', true);
    DELETE FROM record.action WHERE id = p_action_id;
    DELETE FROM state.photo_visibility WHERE photo_id = ANY (photos);
    DELETE FROM record.photo WHERE id = ANY (photos);
    IF note IS NOT NULL THEN
        DELETE FROM record.progress_note WHERE id = note;
    END IF;
    PERFORM set_config('app.purge', COALESCE(previous_purge, 'off'), true);
    RETURN 'DELETED';
END;
$$;
REVOKE ALL ON FUNCTION state.purge_withdrawal_stopped(uuid, uuid, timestamptz) FROM PUBLIC;

-- 목록에 ② 단위(행동 하나)를 더한다. target_id는 행동 ID다(#314 WithdrawalUnseen.partialItems()와 같은 단위).
ALTER TABLE state.withdrawal_purge_target
    DROP CONSTRAINT withdrawal_purge_target_target_kind_check,
    ADD CONSTRAINT ck_withdrawal_purge_target_kind
        CHECK (target_kind IN ('ROOM_RECORD', 'REPAIR_CASE', 'PAYMENT', 'INSPECTION', 'ACTION'));
