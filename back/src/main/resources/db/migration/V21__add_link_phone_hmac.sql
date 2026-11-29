-- 링크를 발급할 때 받은 번호의 HMAC(#83, NOTI-8a 문자 그만 받기의 근거). PhoneHmacs 값(소문자 hex 64자)만 두고 원문은 두지 않는다.
-- 번호를 고친 뒤에도 옛 링크는 처음 받은 번호를 가리켜, 그만 받기가 지금 번호가 아니라 그 링크를 받은 번호를 목록에 넣는다.
-- 비어 있을 수 있다: 이 파일 전에 발급한 링크와, 발급 때 초대 번호가 없던 자리(수신 거부로 번호를 지운 INVITED 자리 등).
-- 비어 있으면 그만 받기는 번호를 알 수 없는 링크로 다룬다(짐작해 지금 번호로 채우지 않는다). 칸은 발급 때 한 번만 쓴다.
ALTER TABLE state.link ADD COLUMN phone_hmac varchar(64);

ALTER TABLE state.link
    ADD CONSTRAINT ck_link_phone_hmac_format CHECK (phone_hmac IS NULL OR phone_hmac ~ '^[0-9a-f]{64}$');
