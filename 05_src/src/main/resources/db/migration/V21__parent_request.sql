-- =====================================================================
-- V21: 학부모 요청사항(상담 요청·문의 등)과 학부모 포털 알림 읽음
--  - consultation_request(V1, 포털 상담 신청)를 '요청사항'으로 넓힌다: 유형·제목·작성자·답변/완료 시각·마지막 활동 시각
--    상태: REQUESTED(답변 대기) → ANSWERED(답변함) → DONE(완료), CANCELED(학부모 취소). SCHEDULED는 기존 값 호환용
--  - consultation_request_reply : 요청에 달리는 글(직원 답변, 학부모 추가 글) 스레드
--  - portal_notification_read   : 학부모 포털 상단 알림 읽음 표시. 직원용 member_notification_read(V9)와 같은 방식으로
--    알림은 저장하지 않고 조회 시점 데이터로 만들고, 사용자가 확인한 알림 키만 남긴다
-- =====================================================================

ALTER TABLE consultation_request
    ADD COLUMN category          text NOT NULL DEFAULT 'CONSULT'
        CHECK (category IN ('CONSULT','QUESTION','ABSENCE','ETC')),
    ADD COLUMN title             text CHECK (title IS NULL OR char_length(title) <= 100),
    ADD COLUMN requested_by_user uuid REFERENCES user_account(id),
    ADD COLUMN answered_at       timestamptz,
    ADD COLUMN closed_at         timestamptz,
    ADD COLUMN last_activity_at  timestamptz NOT NULL DEFAULT now();

UPDATE consultation_request SET last_activity_at = greatest(created_at, updated_at);

ALTER TABLE consultation_request DROP CONSTRAINT consultation_request_status_check;
ALTER TABLE consultation_request ADD CONSTRAINT consultation_request_status_check
    CHECK (status IN ('REQUESTED','ANSWERED','DONE','CANCELED','SCHEDULED'));
ALTER TABLE consultation_request ADD CONSTRAINT consultation_request_tenant_id_uq UNIQUE (tenant_id, id);

CREATE INDEX ix_consultation_request_status ON consultation_request (tenant_id, status, last_activity_at DESC);
CREATE INDEX ix_consultation_request_student ON consultation_request (tenant_id, student_id, created_at DESC);
COMMENT ON TABLE consultation_request IS '학부모 요청사항 — 상담 요청·문의·결석 알림 등 (FR-PT-006)';

CREATE TABLE consultation_request_reply (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    request_id          uuid NOT NULL,
    author_type         text NOT NULL CHECK (author_type IN ('STAFF','GUARDIAN')),
    author_member_id    uuid,
    author_user_id      uuid REFERENCES user_account(id),
    content             text NOT NULL CHECK (char_length(content) BETWEEN 1 AND 2000),
    created_at          timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, request_id) REFERENCES consultation_request(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_consultation_request_reply ON consultation_request_reply (request_id, created_at);
COMMENT ON TABLE consultation_request_reply IS '요청사항 답변·추가 글 (직원 STAFF / 보호자 GUARDIAN)';

ALTER TABLE consultation_request_reply ENABLE ROW LEVEL SECURITY;
ALTER TABLE consultation_request_reply FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON consultation_request_reply
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

CREATE TABLE portal_notification_read (
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    user_id             uuid NOT NULL REFERENCES user_account(id),
    notification_key    text NOT NULL CHECK (char_length(notification_key) BETWEEN 1 AND 200),
    read_at             timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, notification_key)
);
CREATE INDEX ix_portal_notification_read_at ON portal_notification_read (tenant_id, read_at);
COMMENT ON TABLE portal_notification_read IS '학부모 포털 상단 알림 읽음 표시 (사용자별)';

ALTER TABLE portal_notification_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE portal_notification_read FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON portal_notification_read
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
