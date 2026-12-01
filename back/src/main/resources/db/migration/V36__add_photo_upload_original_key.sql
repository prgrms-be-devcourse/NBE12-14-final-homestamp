-- 업로드 표 하나는 한 번만 확정한다. 잠금 밖의 복사는 서로 다른 attempt 디렉터리를 쓴다.
-- 기존 키에는 attempt 디렉터리가 없으므로 pending 접두어만 복원한다.
ALTER TABLE record.photo
    ADD COLUMN upload_original_key text GENERATED ALWAYS AS (
        'pending/' || substr(regexp_replace(original_key,
            '/attempt-[0-9a-f-]{36}/original[.]jpg$', '/original.jpg'), 8)
    ) STORED,
    ADD CONSTRAINT uq_photo_upload_original_key UNIQUE (upload_original_key);
