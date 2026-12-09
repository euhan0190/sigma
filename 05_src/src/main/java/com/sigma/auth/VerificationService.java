package com.sigma.auth;

import com.sigma.mail.MailSettings;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

/**
 * 가입 인증번호 (FR-CM-001). 6자리, 5분 유효, 5회 틀리면 폐기, 같은 대상에 시간당 5회까지 발송.
 *
 * <p>코드와 대상(이메일)은 해시만 저장한다. 이메일은 SMTP(spring.mail.*)로 보낸다. 문자(SMS) 인증은 대행사 문자 상품 연동 후 지원한다.
 */
@Service
class VerificationService {

  private static final Logger log = LoggerFactory.getLogger(VerificationService.class);
  private static final Duration TTL = Duration.ofMinutes(5);
  private static final int MAX_ATTEMPTS = 5;
  private static final int MAX_PER_HOUR = 5;

  private final PlatformDb db;
  private final PiiHasher hasher;
  private final ObjectProvider<JavaMailSender> mailSender;
  private final MailSettings mailSettings;
  private final SecureRandom random = new SecureRandom();
  private final String mailFrom;
  private final boolean logCodes;
  private final String testCode;

  VerificationService(
      PlatformDb db,
      PiiHasher hasher,
      ObjectProvider<JavaMailSender> mailSender,
      MailSettings mailSettings,
      @Value("${sigma.auth.mail-from:no-reply@sigma.example}") String mailFrom,
      @Value("${sigma.auth.log-verification-codes:false}") boolean logCodes,
      @Value("${sigma.auth.test-verification-code:}") String testCode) {
    this.db = db;
    this.hasher = hasher;
    this.mailSender = mailSender;
    this.mailSettings = mailSettings;
    this.mailFrom = mailFrom;
    this.logCodes = logCodes;
    this.testCode = testCode.strip();
    if (!this.testCode.isEmpty()) {
      log.warn("[테스트용] 통과 인증번호가 켜져 있습니다. 운영에서는 sigma.auth.test-verification-code를 비워 두세요.");
    }
  }

  AuthDtos.VerificationResponse send(AuthDtos.VerificationRequest request) {
    if (request.channel() == AuthDtos.Channel.SMS) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "휴대폰 인증은 문자 발송 연동 후 지원합니다. 이메일 인증을 이용하세요.");
    }
    String email = request.target().strip().toLowerCase();
    if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "이메일 형식이 아닙니다.");
    }
    String targetHash = hasher.hash("EMAIL:" + email);
    long recent =
        db.jdbc()
            .sql(
                "select count(*) from verification_code where target_hash = ? and created_at > now() - interval '1 hour'")
            .param(targetHash)
            .query(Long.class)
            .single();
    if (recent >= MAX_PER_HOUR) {
      throw new BusinessException(ErrorCode.RATE_LIMITED, "인증번호 요청이 너무 많습니다. 1시간 후 다시 시도하세요.");
    }
    String code = String.format("%06d", random.nextInt(1_000_000));
    Instant expiresAt = Instant.now().plus(TTL);
    UUID id =
        db.jdbc()
            .sql(
                """
                insert into verification_code (purpose, channel, target_hash, code_hash, expires_at)
                values ('SIGNUP', 'EMAIL', ?, ?, ?) returning id
                """)
            .params(
                targetHash,
                "pending",
                OffsetDateTime.ofInstant(expiresAt, java.time.ZoneOffset.UTC))
            .query(UUID.class)
            .single();
    // 코드 해시에 레코드 ID를 섞어 같은 코드라도 레코드마다 다른 해시가 된다
    db.jdbc()
        .sql("update verification_code set code_hash = ? where id = ?")
        .params(hasher.hash(id + ":" + code), id)
        .update();
    deliver(email, code);
    return new AuthDtos.VerificationResponse(id, expiresAt);
  }

  /** 인증번호를 확인하고 소모한다. 가입 트랜잭션 안에서 호출한다. */
  void consume(UUID verificationId, String code) {
    Map<String, Object> row =
        db
            .jdbc()
            .sql(
                "select code_hash, attempts, expires_at < now() as expired, consumed_at is not null as consumed from verification_code where id = ? for update")
            .param(verificationId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(
                () ->
                    new BusinessException(
                        ErrorCode.VALIDATION_FAILED, "인증 요청을 찾을 수 없습니다. 인증번호를 다시 받으세요."));
    if ((Boolean) row.get("consumed")
        || ((Number) row.get("attempts")).intValue() >= MAX_ATTEMPTS) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사용할 수 없는 인증번호입니다. 인증번호를 다시 받으세요.");
    }
    // 테스트용 통과 인증번호: 메일을 받지 않아도 만료·코드 확인 없이 통과 (로컬 설정에서만 켠다)
    boolean bypass = !testCode.isEmpty() && testCode.equals(code);
    if (!bypass && (Boolean) row.get("expired")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "인증번호가 만료되었습니다. 다시 받으세요.");
    }
    if (!bypass && !hasher.hash(verificationId + ":" + code).equals(row.get("code_hash"))) {
      db.jdbc()
          .sql("update verification_code set attempts = attempts + 1 where id = ?")
          .param(verificationId)
          .update();
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "인증번호가 일치하지 않습니다.");
    }
    db.jdbc()
        .sql("update verification_code set consumed_at = now() where id = ?")
        .param(verificationId)
        .update();
  }

  private void deliver(String email, String code) {
    // 1순위: 운영 콘솔 > 연동 설정 > 메일 발송에 저장한 공용 계정
    if (mailSettings.sendFromPlatform(email, SUBJECT, body(code))) {
      if (logCodes) {
        log.info("[개발용] 인증번호 {} → {}", mask(email), code);
      }
      return;
    }
    // 2순위: 환경변수(SPRING_MAIL_*)로 설정한 메일 서버
    JavaMailSender sender = mailSender.getIfAvailable();
    if (sender == null) {
      if (logCodes) {
        log.warn("[개발용] 메일 서버가 설정되지 않아 인증번호를 로그로 출력합니다: {} → {}", mask(email), code);
        return;
      }
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "메일 발송이 설정되지 않았습니다. 관리자에게 문의하세요.");
    }
    SimpleMailMessage message = new SimpleMailMessage();
    message.setFrom(mailFrom);
    message.setTo(email);
    message.setSubject("[Sigma 학원관리] 가입 인증번호");
    message.setText("인증번호는 " + code + " 입니다.\n5분 안에 입력해 주세요.\n\n본인이 요청하지 않았다면 이 메일을 무시하세요.");
    try {
      sender.send(message);
    } catch (RuntimeException ex) {
      log.error("인증 메일 발송 실패: {}", mask(email), ex);
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "인증 메일을 보내지 못했습니다. 잠시 후 다시 시도하세요.");
    }
    if (logCodes) {
      log.info("[개발용] 인증번호 {} → {}", mask(email), code);
    }
  }

  private static final String SUBJECT = "[Sigma 학원관리] 가입 인증번호";

  private static String body(String code) {
    return """
        인증번호는 %s 입니다.
        5분 안에 입력해 주세요.

        본인이 요청하지 않았다면 이 메일을 무시하세요.
        """
        .formatted(code);
  }

  private static String mask(String email) {
    int at = email.indexOf('@');
    return at <= 1
        ? "***" + email.substring(Math.max(0, at))
        : email.charAt(0) + "***" + email.substring(at);
  }
}
