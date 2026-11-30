-- Q9·#370 T-5(A·B·C 동의): 보내기 전 취소한 시각. 취소가 실제로 일어난 트랜잭션에서 한 번만 적는다(번호 고치기 SmsCancellationService,
-- 작업자의 무효 초대 발견 OutboxWorker). 공유 중단 시각 뒤의 취소를 가리려고 둔다(B-4).
-- 이 칸 전에 취소된 행은 시각을 알 수 없어 NULL로 둔다(근거 없는 시각을 만들지 않음). 취소가 아닌 통지에는 시각이 없다.
ALTER TABLE state.notice ADD COLUMN cancelled_at timestamptz;

ALTER TABLE state.notice
    ADD CONSTRAINT ck_notice_cancelled_at CHECK (cancelled_at IS NULL OR status = 'CANCELLED');
