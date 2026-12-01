-- 탈퇴 삭제 대상 목록(#775 Q1·1번, 05 2-10 "목록은 탈퇴 트랜잭션에서 확정"). C 상태 행.
-- 앱이 탈퇴 트랜잭션 안에서 INSERT하고, 삭제 작업(--purge-withdrawals, Purge 역할)이 읽어 V37 함수를 부른 뒤 상태 칸만 바꾼다.
-- outbox·deletion_log처럼 호실·회원 FK를 두지 않는다: 호실을 통째 지운 뒤에도 "언제 무엇을 지웠는지" 줄이 남아야 한다.
--
-- target_kind: ROOM_RECORD(혼자 쓴 호실·양쪽 다 탈퇴, target_id = 호실), REPAIR_CASE·PAYMENT·INSPECTION(상대에게 보인 적 없는 초안 머리).
-- 유일 키에 target_id를 넣는다. (회원, 호실, 종류)만으로 두면 한 호실에 같은 종류 초안이 여럿일 때 둘째부터 빠진다.
-- 탈퇴 다시 시도·같은 목록을 다시 넣는 경우는 ON CONFLICT DO NOTHING으로 한 줄만 남는다.
--
-- status: PENDING(아직) → DONE(함수가 결과를 돌려줌). 함수가 거절(예외)하면 PENDING 그대로 다음 실행이 다시 한다.
-- outcome: 함수가 돌려준 값(DELETED·NOT_FOUND·KEPT_*). 기한은 withdrawn_at의 Asia/Seoul 날짜 + 5일 그날 끝까지(decisions 2026-11-15).
CREATE TABLE state.withdrawal_purge_target (
    id             uuid         PRIMARY KEY,
    member_id      uuid         NOT NULL,
    room_record_id uuid         NOT NULL,
    target_kind    varchar(20)  NOT NULL
        CHECK (target_kind IN ('ROOM_RECORD', 'REPAIR_CASE', 'PAYMENT', 'INSPECTION')),
    target_id      uuid         NOT NULL,
    withdrawn_at   timestamptz  NOT NULL,
    status         varchar(10)  NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'DONE')),
    outcome        varchar(30),
    done_at        timestamptz,
    created_at     timestamptz  NOT NULL,
    CONSTRAINT uq_withdrawal_purge_target UNIQUE (member_id, room_record_id, target_kind, target_id),
    CONSTRAINT ck_withdrawal_purge_target_room CHECK (target_kind <> 'ROOM_RECORD' OR target_id = room_record_id),
    CONSTRAINT ck_withdrawal_purge_target_done
        CHECK ((status = 'DONE') = (outcome IS NOT NULL AND done_at IS NOT NULL))
);

-- 삭제 작업이 아직 남은 줄을 ID 순으로 쪽 단위로 읽는다.
CREATE INDEX ix_withdrawal_purge_target_pending ON state.withdrawal_purge_target (id) WHERE status = 'PENDING';

-- backfill:begin
-- V38 전에 탈퇴한 자리도 목록에 넣는다(#775 D 7311073035: party WITHDRAWN 기준, 기한은 등록 시각이 아니라 회원의 실제 탈퇴 시각부터).
-- 탈퇴 저장(RoomWithdrawalService.leave, WithdrawalFate)과 같은 기준: 합류 전 기록·상대가 연결된 적 없음·상대도 탈퇴면 호실 한 줄,
-- 그 밖(공동 기록)은 탈퇴한 측이 만든 first_shown_at IS NULL 머리마다 한 줄. 지울지는 삭제 작업이 V37 함수로 다시 확인한다.
WITH gone AS (
    SELECT p.member_id, p.room_record_id, p.side, m.withdrawn_at,
           (r.joined_into_id IS NOT NULL
            OR r.counterpart_first_connected_at IS NULL
            OR EXISTS (SELECT 1 FROM state.party o
                       WHERE o.room_record_id = p.room_record_id AND o.side <> p.side
                         AND o.status = 'WITHDRAWN')) AS whole
    FROM state.party p
    JOIN state.member m ON m.id = p.member_id
    JOIN state.room_record r ON r.id = p.room_record_id
    WHERE p.status = 'WITHDRAWN' AND m.withdrawn_at IS NOT NULL
)
INSERT INTO state.withdrawal_purge_target
    (id, member_id, room_record_id, target_kind, target_id, withdrawn_at, created_at)
SELECT pg_catalog.uuidv7(), g.member_id, g.room_record_id, t.kind, t.id, g.withdrawn_at, now()
FROM gone g
CROSS JOIN LATERAL (
    SELECT 'ROOM_RECORD', g.room_record_id WHERE g.whole
    UNION ALL
    SELECT 'REPAIR_CASE', c.id FROM state.repair_case c
    WHERE NOT g.whole AND c.room_record_id = g.room_record_id AND c.created_by_side = g.side
      AND c.first_shown_at IS NULL
    UNION ALL
    SELECT 'PAYMENT', pay.id FROM state.payment pay
    JOIN record.payment_version v ON v.payment_id = pay.id AND v.room_record_id = pay.room_record_id AND v.no = 1
    WHERE NOT g.whole AND pay.room_record_id = g.room_record_id AND v.recorded_by_side = g.side
      AND pay.first_shown_at IS NULL
    UNION ALL
    SELECT 'INSPECTION', i.id FROM state.inspection i
    WHERE NOT g.whole AND i.room_record_id = g.room_record_id AND i.author_side = g.side
      AND i.first_shown_at IS NULL
) AS t(kind, id)
ON CONFLICT DO NOTHING;
-- backfill:end
