-- =====================================================================
-- V34: 메시지 건당 차감 포인트 (운영 콘솔 > 메시지 포인트)
--  - message_point_price: 플랫폼 기본 단가 (알림톡·SMS·LMS 1건당 포인트). 비밀 값이 아니므로 학원 롤도 읽는다
--  - tenant_messaging_channel.point_cost_*: 학원별 단가 (NULL = 기본 단가)
--  - message_send.point_unit: 발송 당시 1건 단가. 실패 환원·사용 포인트 계산에 쓴다 (기존 행은 1)
-- =====================================================================

CREATE TABLE message_point_price (
    id              smallint PRIMARY KEY CHECK (id = 1),
    alimtalk        int NOT NULL DEFAULT 1 CHECK (alimtalk BETWEEN 0 AND 1000),
    sms             int NOT NULL DEFAULT 1 CHECK (sms BETWEEN 0 AND 1000),
    lms             int NOT NULL DEFAULT 1 CHECK (lms BETWEEN 0 AND 1000),
    updated_by      uuid REFERENCES user_account(id),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
INSERT INTO message_point_price (id) VALUES (1);
COMMENT ON TABLE message_point_price IS '메시지 1건당 차감 포인트 기본값 (학원별 값이 없을 때)';

ALTER TABLE tenant_messaging_channel
    ADD COLUMN point_cost_alimtalk int CHECK (point_cost_alimtalk BETWEEN 0 AND 1000),
    ADD COLUMN point_cost_sms      int CHECK (point_cost_sms BETWEEN 0 AND 1000),
    ADD COLUMN point_cost_lms      int CHECK (point_cost_lms BETWEEN 0 AND 1000);
COMMENT ON COLUMN tenant_messaging_channel.point_cost_alimtalk IS '학원별 알림톡 1건 포인트 (NULL = 기본값)';
COMMENT ON COLUMN tenant_messaging_channel.use_shared_channel IS '학원 채널이 없을 때 운영사 공용 알림톡 채널 사용 허용 (운영 콘솔에서 설정)';

ALTER TABLE message_send ADD COLUMN point_unit int NOT NULL DEFAULT 1;
COMMENT ON COLUMN message_send.point_unit IS '발송 당시 1건당 차감 포인트. points_reserved = 0(학원 휴대폰 문자)이면 환원하지 않는다';
