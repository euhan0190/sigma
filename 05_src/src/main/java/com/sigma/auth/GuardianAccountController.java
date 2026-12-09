package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학생 상세 > 보호자의 학부모 포털 계정: 아이디 확인, 비밀번호 변경(분실 대응).
 *
 * <ul>
 *   <li>계정(user_account)은 학원마다 따로가 아니라 하나이므로, 다른 학원의 직원이거나 운영자인 계정은 이 학원에서 바꿀 수 없다(409). 학부모·학생
 *       역할로만 쓰이는 계정만 바꾼다
 *   <li>새 비밀번호를 주지 않으면 임시 비밀번호를 만들어 한 번만 돌려준다. 바꾸면 잠금이 풀리고 그 계정의 모든 로그인이 끊긴다
 *   <li>조회는 STUDENT_READ, 변경은 STUDENT_WRITE. 변경은 감사 로그에 남는다
 * </ul>
 */
@RestController
class GuardianAccountController {

  private static final String TEMP_CHARS =
      "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final List<String> PORTAL_ROLES = List.of("GUARDIAN", "STUDENT");

  record AccountView(
      boolean linked,
      String loginId,
      String email,
      String name,
      Instant joinedAt,
      Instant lastLoginAt,
      boolean locked,
      boolean resettable,
      String reason) {}

  /** newPassword가 비어 있으면 임시 비밀번호를 만든다 */
  record ResetRequest(@Size(max = 64) String newPassword) {}

  record ResetResult(String loginId, String temporaryPassword) {}

  private record Account(
      UUID id,
      String loginId,
      String email,
      String name,
      Instant createdAt,
      Instant lastLoginAt,
      boolean locked,
      boolean hasPassword) {}

  private final JdbcClient appJdbc;
  private final PlatformDb platformDb;
  private final AccessGuard guard;
  private final PasswordEncoder passwordEncoder;
  private final RefreshTokens refreshTokens;
  private final AuditLogger audit;

  GuardianAccountController(
      DataSource dataSource,
      PlatformDb platformDb,
      AccessGuard guard,
      PasswordEncoder passwordEncoder,
      RefreshTokens refreshTokens,
      AuditLogger audit) {
    this.appJdbc = JdbcClient.create(dataSource);
    this.platformDb = platformDb;
    this.guard = guard;
    this.passwordEncoder = passwordEncoder;
    this.refreshTokens = refreshTokens;
    this.audit = audit;
  }

  @GetMapping("/api/v1/academy/students/{studentId}/guardians/{guardianId}/portal-account")
  @Transactional(readOnly = true)
  AccountView get(@PathVariable UUID studentId, @PathVariable UUID guardianId) {
    guard.read(Permission.STUDENT_READ);
    UUID userId = linkedUser(studentId, guardianId);
    if (userId == null) {
      return new AccountView(
          false, null, null, null, null, null, false, false, "아직 포털에 가입하지 않았습니다.");
    }
    Account a = account(userId);
    String reason = blockReason(userId, a);
    return new AccountView(
        true,
        a.loginId(),
        a.email(),
        a.name(),
        a.createdAt(),
        a.lastLoginAt(),
        a.locked(),
        reason == null,
        reason);
  }

  @PostMapping(
      "/api/v1/academy/students/{studentId}/guardians/{guardianId}/portal-account/password")
  @Transactional
  ResetResult reset(
      @PathVariable UUID studentId,
      @PathVariable UUID guardianId,
      @Valid @RequestBody(required = false) ResetRequest r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    UUID userId = linkedUser(studentId, guardianId);
    if (userId == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "아직 포털에 가입하지 않은 보호자입니다.");
    }
    Account a = account(userId);
    String reason = blockReason(userId, a);
    if (reason != null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, reason);
    }
    String typed = r == null || r.newPassword() == null ? "" : r.newPassword();
    boolean generated = typed.isBlank();
    String password = generated ? temporaryPassword() : typed;
    if (!generated
        && (password.length() < 8
            || !password.matches(".*[A-Za-z].*")
            || !password.matches(".*\\d.*"))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "비밀번호는 8~64자, 영문과 숫자를 모두 포함해야 합니다.");
    }
    platformDb
        .jdbc()
        .sql(
            "update user_account set password_hash = ?, failed_login_count = 0, locked_until = null, updated_at = now() where id = ?")
        .params(passwordEncoder.encode(password), userId)
        .update();
    int revoked = refreshTokens.revokeOthers(userId, null);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "GUARDIAN_PASSWORD_RESET",
        "GUARDIAN",
        guardianId,
        Map.of("generated", generated, "revokedSessions", revoked));
    return new ResetResult(
        a.loginId() != null ? a.loginId() : a.email(), generated ? password : null);
  }

  /** 이 학원 학생의 보호자인지(RLS)와 연결된 계정. 없으면 404, 미가입이면 null */
  private UUID linkedUser(UUID studentId, UUID guardianId) {
    return appJdbc
        .sql(
            """
            select g.user_id from student_guardian sg join guardian g on g.id = sg.guardian_id
             where sg.student_id = ? and sg.guardian_id = ?
            """)
        .params(studentId, guardianId)
        .query((rs, i) -> java.util.Optional.ofNullable(rs.getObject(1, UUID.class)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "보호자를 찾을 수 없습니다."))
        .orElse(null);
  }

  private Account account(UUID userId) {
    return platformDb
        .jdbc()
        .sql(
            """
            select id, login_id, email, name, created_at, last_login_at,
                   coalesce(locked_until > now(), false), password_hash is not null
              from user_account where id = ?
            """)
        .param(userId)
        .query(
            (rs, i) ->
                new Account(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    instant(rs.getTimestamp(5)),
                    instant(rs.getTimestamp(6)),
                    rs.getBoolean(7),
                    rs.getBoolean(8)))
        .single();
  }

  /** 바꿀 수 없는 계정이면 사유, 아니면 null */
  private String blockReason(UUID userId, Account a) {
    if (!a.hasPassword()) {
      return "간편 로그인(소셜) 전용 계정이라 비밀번호가 없습니다.";
    }
    boolean operator =
        platformDb
            .jdbc()
            .sql("select exists (select 1 from platform_operator where user_id = ?)")
            .param(userId)
            .query(Boolean.class)
            .single();
    boolean staffAnywhere =
        platformDb
            .jdbc()
            .sql(
                """
                select exists (select 1 from tenant_member m join tenant_role r on r.id = m.role_id
                                where m.user_id = ? and r.code <> all(?))
                """)
            .params(userId, PORTAL_ROLES.toArray(String[]::new))
            .query(Boolean.class)
            .single();
    if (operator || staffAnywhere) {
      return "학원 직원이나 운영자로도 쓰는 계정이라 여기서 비밀번호를 바꿀 수 없습니다. 본인이 로그인 후 직접 바꾸도록 안내하세요.";
    }
    return null;
  }

  private static String temporaryPassword() {
    StringBuilder sb = new StringBuilder(10);
    for (int i = 0; i < 8; i++) {
      sb.append(TEMP_CHARS.charAt(RANDOM.nextInt(TEMP_CHARS.length())));
    }
    // 영문·숫자 규칙을 항상 지키도록 숫자 두 자리를 붙인다
    sb.append(RANDOM.nextInt(10)).append(RANDOM.nextInt(10));
    return sb.toString();
  }

  private static Instant instant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}
