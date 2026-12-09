package com.sigma.mail;

import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * 운영 콘솔에 저장된 계정으로 메일을 보낸다.
 *
 * <p>학원 메일은 학원 계정 → (허용 시) 공용 계정 순으로 고른다. 알림톡의 '학원 채널 → 공용 채널'과 같은 방식이다.
 */
@Component
public class MailSettings {

  private static final Logger log = LoggerFactory.getLogger(MailSettings.class);

  /** 발송에 쓸 계정 하나. {@code sender} 는 이 모듈 안에서만 쓴다. */
  record Outbox(JavaMailSender sender, String from, String fromName, String label) {}

  private final PlatformDb db;
  private final PiiCipher cipher;

  MailSettings(PlatformDb db, PiiCipher cipher) {
    this.db = db;
    this.cipher = cipher;
  }

  // ---------------------------------------------------------------------
  // 다른 모듈에서 쓰는 API
  // ---------------------------------------------------------------------

  /**
   * 플랫폼 공용 계정으로 메일 1건을 보낸다.
   *
   * @return 공용 계정이 설정되지 않아 보내지 않았으면 {@code false} (호출 쪽에서 대체 수단을 쓸 수 있다)
   * @throws BusinessException 설정은 돼 있는데 발송에 실패한 경우
   */
  public boolean sendFromPlatform(String to, String subject, String text) {
    Optional<Outbox> outbox = resolvePlatform(new StringBuilder());
    if (outbox.isEmpty()) {
      return false;
    }
    send(outbox.get(), to, subject, text);
    return true;
  }

  /**
   * 학원 계정(없으면 허용된 경우 공용 계정)으로 메일 1건을 보낸다.
   *
   * @return 쓸 수 있는 계정이 없어 보내지 않았으면 {@code false}이고 사유를 reason에 담는다
   * @throws BusinessException 계정은 있는데 발송에 실패한 경우
   */
  public boolean sendFromTenant(
      UUID tenantId, String to, String subject, String text, StringBuilder reason) {
    Optional<Outbox> outbox = resolveTenant(tenantId, reason);
    if (outbox.isEmpty()) {
      return false;
    }
    send(outbox.get(), to, subject, text);
    return true;
  }

  /** 공용 계정이 쓸 수 있는 상태인지. */
  public boolean platformConfigured() {
    return resolvePlatform(new StringBuilder()).isPresent();
  }

  // ---------------------------------------------------------------------
  // 계정 선택
  // ---------------------------------------------------------------------

  /**
   * @return 보낼 수 없으면 비어 있고 사유를 reason에 담는다
   */
  Optional<Outbox> resolvePlatform(StringBuilder reason) {
    Map<String, Object> s =
        db.jdbc().sql("select * from mail_setting where id = 1").query().singleRow();
    if (!(Boolean) s.get("enabled")) {
      reason.append("메일 발송이 꺼져 있습니다 (운영 콘솔 > 연동 설정 > 메일 발송)");
      return Optional.empty();
    }
    return build(s, "공용 계정", reason);
  }

  /**
   * 학원 메일에 쓸 계정. 학원 계정이 없거나 꺼져 있으면 공용 계정으로 폴백한다.
   *
   * @return 보낼 수 없으면 비어 있고 사유를 reason에 담는다
   */
  Optional<Outbox> resolveTenant(UUID tenantId, StringBuilder reason) {
    Map<String, Object> t =
        db
            .jdbc()
            .sql("select * from tenant_mail_setting where tenant_id = ?")
            .param(tenantId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElse(null);
    if (t != null && (Boolean) t.get("enabled") && t.get("password_enc") != null) {
      return build(t, "학원 계정", reason);
    }
    if (t != null && !(Boolean) t.get("use_shared")) {
      reason.append("학원 메일 계정이 설정되지 않았고 공용 계정 사용도 꺼져 있습니다");
      return Optional.empty();
    }
    return resolvePlatform(reason);
  }

  /** 설정 한 줄(공용·학원 공통 컬럼)로 발신 계정을 만든다. */
  private Optional<Outbox> build(Map<String, Object> s, String label, StringBuilder reason) {
    String username = ((String) s.get("username")).strip();
    byte[] password = (byte[]) s.get("password_enc");
    if (username.isEmpty() || password == null) {
      reason.append(label + "의 메일 주소·앱 비밀번호가 설정되지 않았습니다");
      return Optional.empty();
    }
    int port = ((Number) s.get("port")).intValue();
    JavaMailSenderImpl sender = new JavaMailSenderImpl();
    sender.setHost(((String) s.get("host")).strip());
    sender.setPort(port);
    sender.setUsername(username);
    sender.setPassword(cipher.decrypt(password));
    sender.setDefaultEncoding("UTF-8");

    Properties props = sender.getJavaMailProperties();
    props.put("mail.transport.protocol", "smtp");
    props.put("mail.smtp.auth", "true");
    // 465는 접속부터 SSL, 그 외(587 등)는 STARTTLS로 올린다
    if (port == 465) {
      props.put("mail.smtp.ssl.enable", "true");
    } else {
      props.put("mail.smtp.starttls.enable", "true");
      props.put("mail.smtp.starttls.required", "true");
    }
    // 메일 서버가 응답하지 않을 때 요청 스레드가 묶이지 않도록 제한한다
    props.put("mail.smtp.connectiontimeout", "10000");
    props.put("mail.smtp.timeout", "10000");
    props.put("mail.smtp.writetimeout", "10000");

    String fromName = ((String) s.get("from_name")).strip();
    return Optional.of(new Outbox(sender, username, fromName, label));
  }

  // ---------------------------------------------------------------------
  // 발송
  // ---------------------------------------------------------------------

  /** 메일 1건 발송. 제목·본문은 UTF-8로 보낸다. */
  void send(Outbox outbox, String to, String subject, String text) {
    try {
      MimeMessage message = outbox.sender().createMimeMessage();
      MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
      // Gmail은 인증 계정(또는 그 별칭)이 아닌 주소로 보내면 발신 주소를 바꿔 버린다
      helper.setFrom(
          outbox.fromName().isEmpty()
              ? new InternetAddress(outbox.from())
              : new InternetAddress(outbox.from(), outbox.fromName(), "UTF-8"));
      helper.setTo(to);
      helper.setSubject(subject);
      helper.setText(text, false);
      outbox.sender().send(message);
    } catch (jakarta.mail.MessagingException | UnsupportedEncodingException | RuntimeException ex) {
      log.error("메일 발송 실패: {} ({})", mask(to), outbox.label(), ex);
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "메일을 보내지 못했습니다: " + rootMessage(ex));
    }
  }

  /** 사용자에게 보여 줄 실패 사유. 스택 맨 아래 메시지가 보통 가장 구체적이다. */
  static String rootMessage(Throwable ex) {
    Throwable root = ex;
    while (root.getCause() != null && root.getCause() != root) {
      root = root.getCause();
    }
    String message = root.getMessage();
    return message == null || message.isBlank() ? root.getClass().getSimpleName() : message.strip();
  }

  static String mask(String email) {
    int at = email.indexOf('@');
    return at <= 1
        ? "***" + email.substring(Math.max(0, at))
        : email.charAt(0) + "***" + email.substring(at);
  }
}
