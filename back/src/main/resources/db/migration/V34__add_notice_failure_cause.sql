-- #588 운영 원인 실패(A·D 합의 7273068350·7276769316·7277913180): 전달 결과 조회가 받은 실패 코드가 받는 사람 탓이 아니라
-- 우리 쪽(발신번호·계정·잔액·업체 서버) 원인이면 그 사실을 통지에 남긴다. 최종 실패(FAILED)한 통지에만 있다.
--   OPERATIONAL           : 안 갔다는 공식 묶음 문장 + 우리 탓인 코드(3012·3013·3024·3059·3112·2024·2025·2062·2230).
--                           문자가 가지 않음(03 1-1 ⑤)의 근거가 아니고, 다시 보내기를 묶음 전체에서 한 번 더 열 수 있다
--   OPERATIONAL_SUSPECTED : 우리 탓으로 읽히지만 확인되지 않은 코드(2064·2254·2065). ⑤의 근거만 아니다(다시 보내기 횟수는 그대로)
-- 칸이 없는 이전 앱은 이 칸을 읽거나 쓰지 않는다(빈 칸 = 지금까지와 같은 실패). 다시 보내기 두 번은 V25의 통지마다 한 번 유니크가
-- 처음 → 다시 보내기 1 → 다시 보내기 2 사슬로 지킨다(새 인덱스 없음).
ALTER TABLE state.notice ADD COLUMN failure_cause varchar(30);

ALTER TABLE state.notice
    ADD CONSTRAINT ck_notice_failure_cause CHECK (
        failure_cause IS NULL
        OR (failure_cause IN ('OPERATIONAL', 'OPERATIONAL_SUSPECTED') AND status = 'FAILED'));
