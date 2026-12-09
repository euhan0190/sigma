-- 휴대폰 문자 일시 오류 자동 재시도 횟수, 실패 수신자 재발송 연결
ALTER TABLE message_recipient ADD COLUMN device_retries integer NOT NULL DEFAULT 0;
COMMENT ON COLUMN message_recipient.device_retries IS '휴대폰 일시 오류(모뎀·통신망)로 서버가 다시 나눠 준 횟수 (최대 2)';

ALTER TABLE message_send ADD COLUMN resend_of uuid;
COMMENT ON COLUMN message_send.resend_of IS '실패한 수신자만 다시 보낸 경우 원래 발송 ID (한 발송은 한 번만 재발송)';
CREATE UNIQUE INDEX ux_message_send_resend_of ON message_send (resend_of) WHERE resend_of IS NOT NULL;
