package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.TokenIssuer;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 2단계 인증(OTP) 등록·확인·해제 (FR-CM-004).
 *
 * <ul>
 *   <li>누구나(원장 등) 선택해서 켤 수 있다. 운영자는 필수: 등록 전에는 운영 콘솔 세션을 만들 수 없다
 *   <li>OTP를 켠 사용자의 로그인 토큰은 {@code mfa=pending}이고, 코드를 확인해야 학원·콘솔을 고를 수 있다
 *   <li>같은 코드(같은 30초 구간)는 한 번만 쓸 수 있고, 5회 연속 틀리면 계정을 15분 잠근다
 * </ul>
 */
@Service
class MfaService {

  static final String ISSUER = "Sigma";
  private static final int MAX_FAILURES = 5;
  private static final int LOCK_MINUTES = 15;

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final TokenIssuer tokens;
  private final AuditLogger audit;
  private Clock clock;
  private boolean operatorRequired;

  /** 테스트에서 30초 구간을 넘기기 위해 바꾼다 */
  void setClock(Clock clock) {
    this.clock = clock;
  }

  MfaService(
      PlatformDb db,
      PiiCipher cipher,
      TokenIssuer tokens,
      AuditLogger audit,
      @Value("${sigma.auth.operator-mfa-required:true}") boolean operatorRequired) {
    this.db = db;
    this.cipher = cipher;
    this.tokens = tokens;
    this.audit = audit;
    this.clock = Clock.systemUTC();
    this.operatorRequired = operatorRequired;
  }

  /** 운영자 OTP 필수 여부 (테스트에서 바꾼다) */
  boolean operatorRequired() {
    return operatorRequired;
  }

  void setOperatorRequired(boolean required) {
    this.operatorRequired = required;
  }

  boolean isEnabled(UUID userId) {
    return db.jdbc()
        .sql("select mfa_enabled from user_account where id = ?")
        .param(userId)
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  boolean isOperator(UUID userId) {
    return db.jdbc()
        .sql(
            "select exists (select 1 from platform_operator where user_id = ? and status = 'ACTIVE')")
        .param(userId)
        .query(Boolean.class)
        .single();
  }

  /** 운영자인데 필수 OTP를 아직 설정하지 않았는지 */
  boolean operatorSetupMissing(UUID userId) {
    return operatorRequired && isOperator(userId) && !isEnabled(userId);
  }

  AuthDtos.MfaStatus status(UUID userId) {
    Map<String, Object> row =
        db.jdbc()
            .sql("select mfa_enabled, mfa_enabled_at from user_account where id = ?")
            .param(userId)
            .query()
            .singleRow();
    Timestamp at = (Timestamp) row.get("mfa_enabled_at");
    return new AuthDtos.MfaStatus(
        Boolean.TRUE.equals(row.get("mfa_enabled")),
        at == null ? null : at.toInstant(),
        operatorRequired && isOperator(userId));
  }

  /** 새 비밀 키를 만들어 저장한다(아직 꺼진 상태). 인증 앱에 등록한 뒤 {@link #enable}로 켠다. */
  AuthDtos.MfaSetup setup(UUID userId) {
    Map<String, Object> row =
        db.jdbc()
            .sql("select login_id, mfa_enabled from user_account where id = ?")
            .param(userId)
            .query()
            .singleRow();
    if (Boolean.TRUE.equals(row.get("mfa_enabled"))) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 2단계 인증을 사용 중입니다. 해제한 뒤 다시 등록하세요.");
    }
    String secret = Totp.newSecret();
    db.jdbc()
        .sql(
            "update user_account set mfa_secret_enc = ?, mfa_last_step = null, mfa_failed_count = 0, updated_at = now() where id = ?")
        .params(cipher.encrypt(secret), userId)
        .update();
    String account = (String) row.get("login_id");
    return new AuthDtos.MfaSetup(
        secret, Totp.otpauthUri(ISSUER, account == null ? userId.toString() : account, secret));
  }

  /** 인증 앱에 나온 코드로 확인하고 켠다 */
  void enable(UUID userId, String code) {
    if (isEnabled(userId)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 2단계 인증을 사용 중입니다.");
    }
    if (secretOf(userId) == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "먼저 인증 앱 등록을 시작하세요.");
    }
    checkCode(userId, code);
    db.jdbc()
        .sql(
            "update user_account set mfa_enabled = true, mfa_enabled_at = now(), updated_at = now() where id = ?")
        .param(userId)
        .update();
    audit.record(actor(userId), userId, null, "MFA_ENABLED", "USER", userId, null);
  }

  /** 현재 코드로 확인하고 끈다. 운영자는 필수라 끌 수 없다. */
  void disable(UUID userId, String code) {
    if (!isEnabled(userId)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "2단계 인증을 사용하고 있지 않습니다.");
    }
    if (operatorRequired && isOperator(userId)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "운영자 계정은 2단계 인증을 끌 수 없습니다.");
    }
    checkCode(userId, code);
    db.jdbc()
        .sql(
            "update user_account set mfa_enabled = false, mfa_secret_enc = null, mfa_enabled_at = null, mfa_last_step = null, updated_at = now() where id = ?")
        .param(userId)
        .update();
    audit.record(actor(userId), userId, null, "MFA_DISABLED", "USER", userId, null);
  }

  /** 로그인 2단계: OTP 확인 후 학원을 고를 수 있는 로그인 토큰을 새로 준다 */
  String verifyLogin(UUID userId, String code) {
    if (!isEnabled(userId)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "2단계 인증을 사용하지 않는 계정입니다.");
    }
    Boolean locked =
        db.jdbc()
            .sql("select coalesce(locked_until > now(), false) from user_account where id = ?")
            .param(userId)
            .query(Boolean.class)
            .single();
    if (Boolean.TRUE.equals(locked)) {
      throw new BusinessException(ErrorCode.ACCOUNT_LOCKED, "인증 실패가 많아 계정이 잠겼습니다. 잠시 후 다시 로그인하세요.");
    }
    checkCode(userId, code);
    db.jdbc()
        .sql("update user_account set last_login_at = now() where id = ?")
        .param(userId)
        .update();
    audit.record(actor(userId), userId, null, "MFA_SUCCESS", "USER", userId, null);
    return tokens.loginToken(userId, false).value();
  }

  /** 코드를 확인한다. 틀리면 실패 횟수를 올리고, 맞으면 쓴 구간을 기록해 재사용을 막는다. */
  private void checkCode(UUID userId, String code) {
    Map<String, Object> row =
        db.jdbc()
            .sql("select mfa_secret_enc, mfa_last_step from user_account where id = ?")
            .param(userId)
            .query()
            .singleRow();
    byte[] enc = (byte[]) row.get("mfa_secret_enc");
    Long lastStep =
        row.get("mfa_last_step") == null ? null : ((Number) row.get("mfa_last_step")).longValue();
    OptionalLong step =
        enc == null
            ? OptionalLong.empty()
            : Totp.verify(
                cipher.decrypt(enc),
                code == null ? null : code.strip(),
                Instant.now(clock).getEpochSecond(),
                lastStep);
    // 같은 구간을 동시에 두 번 쓰는 경우도 한 번만 통과시킨다
    boolean accepted =
        step.isPresent()
            && db.jdbc()
                    .sql(
                        "update user_account set mfa_last_step = ?, mfa_failed_count = 0 where id = ? and (mfa_last_step is null or mfa_last_step < ?)")
                    .params(step.getAsLong(), userId, step.getAsLong())
                    .update()
                == 1;
    if (accepted) {
      return;
    }
    int failures =
        db.jdbc()
            .sql(
                "update user_account set mfa_failed_count = mfa_failed_count + 1 where id = ? returning mfa_failed_count")
            .param(userId)
            .query(Integer.class)
            .single();
    if (failures >= MAX_FAILURES) {
      db.jdbc()
          .sql(
              "update user_account set mfa_failed_count = 0, locked_until = now() + make_interval(mins => ?) where id = ?")
          .params(LOCK_MINUTES, userId)
          .update();
      audit.record(
          actor(userId), userId, null, "ACCOUNT_LOCKED", "USER", userId, Map.of("reason", "MFA"));
      throw new BusinessException(
          ErrorCode.ACCOUNT_LOCKED,
          "인증 코드를 " + MAX_FAILURES + "회 틀려 계정이 " + LOCK_MINUTES + "분 동안 잠겼습니다.");
    }
    audit.record(
        actor(userId), userId, null, "MFA_FAILURE", "USER", userId, Map.of("failures", failures));
    throw new BusinessException(ErrorCode.VALIDATION_FAILED, "인증 코드가 올바르지 않습니다.");
  }

  private byte[] secretOf(UUID userId) {
    return (byte[])
        db.jdbc()
            .sql("select mfa_secret_enc from user_account where id = ?")
            .param(userId)
            .query()
            .singleRow()
            .get("mfa_secret_enc");
  }

  private ActorType actor(UUID userId) {
    return isOperator(userId) ? ActorType.OPERATOR : ActorType.USER;
  }
}
