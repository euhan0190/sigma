-- 멱등성 (API 규약 4.5, T-010): 같은 Idempotency-Key로 다시 요청하면 처음 결과를 돌려준다(24시간 보관).
-- 원래 설계는 Redis였으나, 운영 서버에 Redis가 없어 DB에 둔다. 플랫폼 계정(sigma_platform)만 읽고 쓴다.
CREATE TABLE idempotency_key (
    scope         text        NOT NULL,              -- 요청한 사용자(+학원). 'u:<userId>' 또는 'u:<userId>/t:<tenantId>'
    key           text        NOT NULL,
    request_hash  text        NOT NULL,              -- SHA-256(method, path, body)
    state         text        NOT NULL CHECK (state IN ('IN_PROGRESS','DONE')),
    status        integer,
    content_type  text,
    body          bytea,
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (scope, key)
);
CREATE INDEX ix_idempotency_key_created ON idempotency_key (created_at);
COMMENT ON TABLE idempotency_key IS '멱등 키와 첫 응답 (24시간 후 배치로 삭제)';
REVOKE ALL ON idempotency_key FROM sigma_app;
