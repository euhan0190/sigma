package com.sigma.messaging.platform;

import com.sigma.messaging.vendor.Alimtalk;
import com.sigma.messaging.vendor.Sms;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** 발송에 쓸 대행사 접속 정보를 만든다. 학원 채널이 연결돼 있으면 학원 채널로, 아니면(허용 시) 공용 채널로 보낸다. */
@Component
public class MessagingSettings {

  public record Resolved(Alimtalk.Credentials credentials, String channelLabel) {}

  private final PlatformDb db;
  private final PiiCipher cipher;

  MessagingSettings(PlatformDb db, PiiCipher cipher) {
    this.db = db;
    this.cipher = cipher;
  }

  /**
   * 문자 발송 접속 정보. NHN Cloud는 SMS 상품의 앱키·시크릿을, 솔라피는 알림톡과 같은 API Key를 쓴다.
   *
   * @return 발송할 수 없으면 비어 있고 사유를 reason에 담는다
   */
  public Optional<Sms.Credentials> resolveSms(StringBuilder reason) {
    Map<String, Object> s =
        db.jdbc().sql("select * from messaging_setting where id = 1").query().singleRow();
    Alimtalk.Vendor vendor = Alimtalk.Vendor.valueOf((String) s.get("vendor"));
    String sender = ((String) s.get("sms_sender_number")).replaceAll("\\D", "");
    if (sender.isEmpty()) {
      reason.append("문자 발신번호가 설정되지 않았습니다 (운영 콘솔 > 연동 설정)");
      return Optional.empty();
    }
    String key;
    byte[] secret;
    if (vendor == Alimtalk.Vendor.NHN_CLOUD) {
      key = ((String) s.get("sms_app_key")).strip();
      secret = (byte[]) s.get("sms_secret_enc");
    } else {
      key = ((String) s.get("api_key")).strip();
      secret = (byte[]) s.get("api_secret_enc");
    }
    if (key.isEmpty() || secret == null) {
      reason.append(
          vendor == Alimtalk.Vendor.NHN_CLOUD
              ? "NHN Cloud 문자(SMS) 앱키·Secret Key가 설정되지 않았습니다 (운영 콘솔 > 연동 설정)"
              : "메시지 발송 대행사가 설정되지 않았습니다 (운영 콘솔 > 연동 설정)");
      return Optional.empty();
    }
    return Optional.of(new Sms.Credentials(vendor, key, cipher.decrypt(secret), sender));
  }

  /**
   * @return 발송할 수 없으면 비어 있고 사유를 reason에 담는다
   */
  public Optional<Resolved> resolve(UUID tenantId, StringBuilder reason) {
    Map<String, Object> s =
        db.jdbc().sql("select * from messaging_setting where id = 1").query().singleRow();
    if (((String) s.get("api_key")).isBlank() || s.get("api_secret_enc") == null) {
      reason.append("메시지 발송 대행사가 설정되지 않았습니다 (운영 콘솔 > 연동 설정)");
      return Optional.empty();
    }
    String senderKey = null;
    String label = null;
    if (tenantId != null) {
      Map<String, Object> ch =
          db
              .jdbc()
              .sql(
                  "select channel_id, sender_key_enc, status, use_shared_channel from tenant_messaging_channel where tenant_id = ?")
              .param(tenantId)
              .query()
              .listOfRows()
              .stream()
              .findFirst()
              .orElse(null);
      if (ch != null && "CONNECTED".equals(ch.get("status")) && ch.get("sender_key_enc") != null) {
        senderKey = cipher.decrypt((byte[]) ch.get("sender_key_enc"));
        label = (String) ch.get("channel_id");
      } else if (ch != null && !(Boolean) ch.get("use_shared_channel")) {
        reason.append("학원 카카오톡 채널이 연결되지 않았고 공용 채널 사용도 꺼져 있습니다");
        return Optional.empty();
      }
    }
    if (senderKey == null) {
      if (s.get("shared_sender_key_enc") == null) {
        reason.append("공용 카카오톡 채널의 발신 프로필 키가 없습니다 (운영 콘솔 > 연동 설정)");
        return Optional.empty();
      }
      senderKey = cipher.decrypt((byte[]) s.get("shared_sender_key_enc"));
      label = (String) s.get("shared_channel_id");
    }
    return Optional.of(
        new Resolved(
            new Alimtalk.Credentials(
                Alimtalk.Vendor.valueOf((String) s.get("vendor")),
                ((String) s.get("api_key")).strip(),
                cipher.decrypt((byte[]) s.get("api_secret_enc")),
                senderKey,
                (String) s.get("sms_sender_number"),
                (Boolean) s.get("sms_fallback")),
            label));
  }
}
