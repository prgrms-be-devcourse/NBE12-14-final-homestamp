-- 보류·이견도 상대가 그 판을 본 응답이다(03 G). 합계 조건(response = 'ACK')은 같다.
WITH last_amount_response AS (
    SELECT DISTINCT ON (payment_id) room_record_id, payment_id, seen_version_no
    FROM record.action
    WHERE type = 'RESPOND_AMOUNT' AND payment_id IS NOT NULL
    ORDER BY payment_id, room_seq DESC
)
UPDATE state.payment AS payment
SET confirmed_version_id = payment_version.id
FROM last_amount_response AS response
JOIN record.payment_version AS payment_version
    ON payment_version.payment_id = response.payment_id
    AND payment_version.room_record_id = response.room_record_id
    AND payment_version.no = response.seen_version_no
WHERE payment.id = response.payment_id
    AND payment.room_record_id = response.room_record_id
    AND payment.response IN ('NEED_MORE', 'DISPUTE')
    AND payment.confirmed_version_id IS NULL;
