-- =====================================================================
-- V33: 메시지 발송 대행사에 알리고(ALIGO) 추가 (운영 콘솔 > 연동 설정)
--  - 알리고 접속 정보: api_key = 알리고 아이디(userid), api_secret_enc = 발급 API Key(암호화)
--  - 알림톡(kakaoapi.aligo.in)·문자(apis.aligo.in) 모두 같은 아이디·키를 쓴다
-- =====================================================================

ALTER TABLE messaging_setting DROP CONSTRAINT IF EXISTS messaging_setting_vendor_check;
ALTER TABLE messaging_setting ADD CONSTRAINT messaging_setting_vendor_check
    CHECK (vendor IN ('NHN_CLOUD', 'SOLAPI', 'ALIGO'));
