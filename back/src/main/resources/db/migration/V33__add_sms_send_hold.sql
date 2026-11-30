-- 전체 신규 문자 보류(#623 전체 보류 계약, 04 문자 발송): 문자 업체가 운영 설정 오류(키·서명·허용 IP)로 거절하면 받는 사람과 상관없이 모든 신규 문자가
-- 같은 이유로 실패한다. 그동안 아웃박스 문자는 꺼내지 않고(대기 그대로), 인증 문자는 인증번호를 만들기 전에 거절한다. 블루/그린 두 앱이 같은 값을 보도록 DB에
-- 둔다. 번호별 밤 보류·하루 한도(#500)와는 다른 것이다.
-- C 상태 행(05 0장): 보류 한 번에 한 줄. 풀면 released_at만 채우고 줄은 지우지 않는다(언제 멈췄는지 남김). 풀리지 않은 줄은 한 줄까지다.
-- 번호·업체 응답 원문·키는 담지 않는다. 번호 V31·V32는 #631·#614가 쓰므로 실제 병합 순서대로 다시 정한다(앞 번호가 뒤에 들어가면 Flyway가 거절).
CREATE TABLE state.sms_send_hold (
    id          uuid        PRIMARY KEY,
    reason      text        NOT NULL CONSTRAINT ck_sms_send_hold_reason CHECK (reason IN ('PROVIDER_CONFIG')),
    started_at  timestamptz NOT NULL,
    released_at timestamptz,
    CONSTRAINT ck_sms_send_hold_released CHECK (released_at IS NULL OR released_at >= started_at)
);

CREATE UNIQUE INDEX uq_sms_send_hold_active ON state.sms_send_hold ((released_at IS NULL)) WHERE released_at IS NULL;
