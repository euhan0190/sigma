-- =====================================================================
-- V9: 상단 알림(종 아이콘) 읽음 상태
--  - 알림은 저장하지 않고 조회 시점의 실제 데이터(수강료 미등록, 발송 실패, 포인트 부족, 미납 등)로 만든다
--  - 직원마다 어떤 알림을 확인했는지만 남긴다. 알림 키에 상황(건수·날짜 등)이 들어가므로
--    상황이 바뀌면 새 알림으로 다시 보인다
-- =====================================================================

CREATE TABLE member_notification_read (
    tenant_id           uuid NOT NULL REFERENCES tenant(id),
    member_id           uuid NOT NULL,
    notification_key    text NOT NULL CHECK (char_length(notification_key) BETWEEN 1 AND 200),
    read_at             timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (member_id, notification_key),
    FOREIGN KEY (tenant_id, member_id) REFERENCES tenant_member(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX ix_member_notification_read_at ON member_notification_read (tenant_id, read_at);
COMMENT ON TABLE member_notification_read IS '상단 알림 읽음 표시 (직원별)';

ALTER TABLE member_notification_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE member_notification_read FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON member_notification_read
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
