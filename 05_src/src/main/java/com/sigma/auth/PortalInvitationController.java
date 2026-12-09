package com.sigma.auth;

import com.sigma.mail.MailSettings;
import com.sigma.messaging.AutoMessages;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학부모 포털 초대·가입 (FR-CM-006, FR-PT-001).
 *
 * <ol>
 *   <li>직원: 학생 상세의 보호자에서 '포털 초대' → 72시간 유효한 링크·코드를 만든다(발송 전). 팝업에서 보호자 휴대폰 문자(1P) 또는 메일로 보낸다(여러 번
 *       가능). 링크를 복사해 직접 전달해도 된다
 *   <li>보호자: 링크를 열거나, 로그인 화면의 '학부모 가입'에서 초대 코드(8자)를 입력한 뒤 휴대폰 뒤 4자리를 확인하고 새 아이디를 만들거나 기존 계정으로 로그인해
 *       연결
 *   <li>연결되면 학원의 보호자(GUARDIAN) 역할 회원이 되고, 이후 일반 로그인으로 포털을 쓴다
 * </ol>
 *
 * <p>가입 단계는 로그인 전이라 테넌트 컨텍스트가 없으므로 플랫폼 롤(PlatformDb)로 처리한다. 초대 토큰은 해시만 저장한다.
 */
@RestController
class PortalInvitationController {

  private static final Duration VALID_FOR = Duration.ofHours(72);
  private static final SecureRandom RANDOM = new SecureRandom();
  static final String INVITE_CONTENT =
      "[#{학원명}] #{보호자명}님, #{학생명} 학생의 학부모 포털 초대입니다. 72시간 안에 가입해 주세요. #{링크} (초대 코드 #{코드})";

  /** 초대 코드 글자: 헷갈리는 0·O·1·I·L은 뺀다 (31자 × 8자리 ≈ 40비트, 72시간·1회용·휴대폰 확인·요청 제한과 함께 쓴다) */
  private static final String CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

  record InviteResult(
      String link, String token, String code, Instant expiresAt, String phoneMasked) {}

  /**
   * 만든 초대를 보낸다. 서버는 토큰·코드의 해시만 가지므로 둘을 함께 받아 최신 초대인지 확인한다.
   *
   * @param email 메일로 보낼 때 받는 주소
   */
  record SendInvite(
      @NotNull @Pattern(regexp = "SMS|EMAIL", message = "발송 방법을 선택하세요") String channel,
      @NotBlank @Size(max = 100) String token,
      @NotBlank @Size(max = 20) String code,
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 254) String email) {}

  record SendResult(boolean sent, String skipReason) {}

  record InvitationView(
      String academyName,
      String guardianName,
      String phoneMasked,
      List<String> children,
      Instant expiresAt) {}

  record Accept(
      @NotBlank(message = "휴대폰 뒤 4자리를 입력하세요")
          @Pattern(regexp = "^\\d{4}$", message = "휴대폰 뒤 4자리 숫자를 입력하세요")
          String phoneLast4,
      @NotBlank(message = "아이디를 입력하세요")
          @Pattern(regexp = "^[A-Za-z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @NotBlank @Size(min = 8, max = 64, message = "비밀번호는 8~64자입니다") String password) {}

  record Accepted(String loginId, boolean existingAccount) {}

  private record Invitation(
      UUID id,
      UUID tenantId,
      UUID roleId,
      UUID guardianId,
      String guardianName,
      String phoneLast4,
      Instant expiresAt,
      Instant acceptedAt) {}

  private final JdbcClient appJdbc;
  private final PlatformDb platformDb;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final AutoMessages autoMessages;
  private final MailSettings mailSettings;
  private final PasswordEncoder passwordEncoder;
  private final LoginRateLimiter rateLimiter;
  private final AuditLogger audit;
  private final String publicBaseUrl;

  PortalInvitationController(
      DataSource dataSource,
      PlatformDb platformDb,
      AccessGuard guard,
      PiiCipher cipher,
      AutoMessages autoMessages,
      MailSettings mailSettings,
      PasswordEncoder passwordEncoder,
      LoginRateLimiter rateLimiter,
      AuditLogger audit,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.appJdbc = JdbcClient.create(dataSource);
    this.platformDb = platformDb;
    this.guard = guard;
    this.cipher = cipher;
    this.autoMessages = autoMessages;
    this.mailSettings = mailSettings;
    this.passwordEncoder = passwordEncoder;
    this.rateLimiter = rateLimiter;
    this.audit = audit;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  // ---------------------------------------------------------------------
  // 직원: 초대 만들기 → 발송
  // ---------------------------------------------------------------------

  @PostMapping("/api/v1/academy/students/{studentId}/guardians/{guardianId}/portal-invite")
  @Transactional
  InviteResult invite(@PathVariable UUID studentId, @PathVariable UUID guardianId) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    record Target(
        String guardianName,
        byte[] phoneEnc,
        String phoneHash,
        boolean linked,
        String studentName,
        String academy) {}
    Target t =
        appJdbc
            .sql(
                """
                select g.name, g.phone_enc, g.phone_hash, g.user_id is not null, s.name, tn.name
                  from student_guardian sg
                  join guardian g on g.id = sg.guardian_id
                  join student s on s.id = sg.student_id
                  join tenant tn on tn.id = s.tenant_id
                 where sg.student_id = ? and sg.guardian_id = ?
                """)
            .params(studentId, guardianId)
            .query(
                (rs, i) ->
                    new Target(
                        rs.getString(1),
                        rs.getBytes(2),
                        rs.getString(3),
                        rs.getBoolean(4),
                        rs.getString(5),
                        rs.getString(6)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "보호자를 찾을 수 없습니다."));
    if (t.linked()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 학부모 포털에 가입한 보호자입니다.");
    }
    UUID roleId =
        appJdbc
            .sql("select id from tenant_role where code = 'GUARDIAN'")
            .query(UUID.class)
            .optional()
            .orElseThrow(
                () ->
                    new BusinessException(
                        ErrorCode.INVALID_STATE, "학원에 보호자 역할이 없습니다. 운영사에 문의하세요."));
    // 아직 수락하지 않은 이전 초대는 무효로 한다 (최신 링크 하나만 유효)
    appJdbc
        .sql(
            "update invitation set expires_at = now() where link_ref_type = 'GUARDIAN' and link_ref_id = ? and accepted_at is null and expires_at > now()")
        .param(guardianId)
        .update();
    String token = newToken();
    String code = newCode();
    Instant expiresAt = Instant.now().plus(VALID_FOR);
    appJdbc
        .sql(
            """
            insert into invitation (tenant_id, role_id, target_name, target_phone_enc, link_ref_type, link_ref_id,
                                    token_hash, code_hash, expires_at, invited_by)
            values (?, ?, ?, ?, 'GUARDIAN', ?, ?, ?, ?, ?)
            """)
        .params(
            user.tenantId(),
            roleId,
            t.guardianName(),
            t.phoneEnc(),
            guardianId,
            RefreshTokens.sha256(token),
            RefreshTokens.sha256(normalizeCode(code)),
            Timestamp.from(expiresAt),
            user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "PORTAL_INVITE",
        "GUARDIAN",
        guardianId,
        Map.of());
    return new InviteResult(
        link(token), token, code, expiresAt, Masking.phone(cipher.decrypt(t.phoneEnc())));
  }

  /** 만든 초대를 보호자 휴대폰 문자(1P) 또는 메일로 보낸다. 같은 초대를 여러 번 보낼 수 있다. */
  @PostMapping("/api/v1/academy/students/{studentId}/guardians/{guardianId}/portal-invite/send")
  @Transactional
  SendResult send(
      @PathVariable UUID studentId,
      @PathVariable UUID guardianId,
      @Valid @RequestBody SendInvite r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    boolean email = "EMAIL".equals(r.channel());
    if (email && (r.email() == null || r.email().isBlank())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "받을 메일 주소를 입력하세요.");
    }
    record Target(
        String guardianName,
        byte[] phoneEnc,
        String phoneHash,
        String studentName,
        String academy) {}
    Target t =
        appJdbc
            .sql(
                """
                select g.name, g.phone_enc, g.phone_hash, s.name, tn.name
                  from student_guardian sg
                  join guardian g on g.id = sg.guardian_id
                  join student s on s.id = sg.student_id
                  join tenant tn on tn.id = s.tenant_id
                 where sg.student_id = ? and sg.guardian_id = ?
                """)
            .params(studentId, guardianId)
            .query(
                (rs, i) ->
                    new Target(
                        rs.getString(1),
                        rs.getBytes(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "보호자를 찾을 수 없습니다."));
    boolean valid =
        appJdbc
            .sql(
                """
                select exists (select 1 from invitation
                                where link_ref_type = 'GUARDIAN' and link_ref_id = ? and token_hash = ? and code_hash = ?
                                  and accepted_at is null and expires_at > now())
                """)
            .params(
                guardianId,
                RefreshTokens.sha256(r.token()),
                RefreshTokens.sha256(normalizeCode(r.code())))
            .query(Boolean.class)
            .single();
    if (!valid) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "초대가 만료되었거나 새 초대로 바뀌었습니다. 포털 초대를 다시 눌러 주세요.");
    }
    Map<String, String> vars =
        Map.of(
            "학원명",
            t.academy(),
            "보호자명",
            t.guardianName(),
            "학생명",
            t.studentName(),
            "링크",
            link(r.token()),
            "코드",
            r.code());
    SendResult result;
    if (email) {
      StringBuilder reason = new StringBuilder();
      boolean sent =
          mailSettings.sendFromTenant(
              user.tenantId(),
              r.email().strip(),
              "[" + t.academy() + "] " + t.studentName() + " 학생 학부모 포털 초대",
              mailBody(vars),
              reason);
      result = new SendResult(sent, sent ? null : reason.toString());
    } else {
      String phone = cipher.decrypt(t.phoneEnc()).replaceAll("\\D", "");
      AutoMessages.Result sent =
          autoMessages.enqueue(
              user.tenantId(),
              user.memberId(),
              new AutoMessages.Request(
                  "PORTAL_INVITE",
                  AutoMessages.Channel.SMS,
                  null,
                  "학부모 포털 초대 · " + t.studentName(),
                  t.studentName() + " 보호자",
                  INVITE_CONTENT,
                  vars,
                  new AutoMessages.Recipient(studentId, guardianId, phone, t.phoneHash())));
      result = new SendResult(sent.queued(), sent.skipReason());
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "PORTAL_INVITE_SEND",
        "GUARDIAN",
        guardianId,
        Map.of("channel", r.channel(), "sent", result.sent()));
    return result;
  }

  private String link(String token) {
    return publicBaseUrl + "/app/#/portal/join?token=" + token;
  }

  private static String mailBody(Map<String, String> v) {
    return """
        %s님, 안녕하세요.
        %s에서 %s 학생의 학부모 포털에 초대합니다.

        아래 링크를 열어 휴대폰 뒤 4자리를 확인하고 아이디를 만들면 출결·수납·공지 등을 확인할 수 있습니다.
        %s

        링크가 열리지 않으면 로그인 화면의 '학부모 가입'에서 초대 코드를 입력하세요.
        초대 코드: %s

        이 초대는 72시간 동안 유효하며, 다시 초대하면 이전 링크는 쓸 수 없습니다.
        """
        .formatted(v.get("보호자명"), v.get("학원명"), v.get("학생명"), v.get("링크"), v.get("코드"));
  }

  // ---------------------------------------------------------------------
  // 보호자: 초대 확인·수락 (로그인 전)
  // ---------------------------------------------------------------------

  @GetMapping("/api/v1/public/portal-invitations/{token}")
  InvitationView view(@PathVariable String token, HttpServletRequest http) {
    rateLimiter.check("portal-invite:" + AuditLogger.clientIp(http));
    Invitation inv = find(token);
    List<String> children =
        platformDb
            .jdbc()
            .sql(
                """
                select s.name from student_guardian sg join student s on s.id = sg.student_id
                 where sg.guardian_id = ? and s.status <> 'WITHDRAWN' order by s.name
                """)
            .param(inv.guardianId())
            .query(String.class)
            .list();
    String academy =
        platformDb
            .jdbc()
            .sql("select name from tenant where id = ?")
            .param(inv.tenantId())
            .query(String.class)
            .single();
    return new InvitationView(
        academy,
        inv.guardianName(),
        inv.phoneLast4() == null ? null : "010-****-" + inv.phoneLast4(),
        children,
        inv.expiresAt());
  }

  /** 새 아이디로 가입하거나, 이미 있는 아이디면 비밀번호를 확인한 뒤 그 계정에 연결한다. */
  @PostMapping("/api/v1/public/portal-invitations/{token}/accept")
  Accepted accept(
      @PathVariable String token, @Valid @RequestBody Accept r, HttpServletRequest http) {
    rateLimiter.check("portal-invite:" + AuditLogger.clientIp(http));
    return platformDb
        .transaction()
        .execute(
            status -> {
              Invitation inv = find(token);
              if (!r.phoneLast4().equals(inv.phoneLast4())) {
                throw new BusinessException(
                    ErrorCode.VALIDATION_FAILED, "휴대폰 뒤 4자리가 초대받은 번호와 다릅니다.");
              }
              JdbcClient db = platformDb.jdbc();
              record Account(UUID id, String passwordHash) {}
              Account existing =
                  db.sql(
                          "select id, password_hash from user_account where lower(login_id) = lower(?)")
                      .param(r.loginId().strip())
                      .query((rs, i) -> new Account(rs.getObject(1, UUID.class), rs.getString(2)))
                      .optional()
                      .orElse(null);
              UUID userId;
              if (existing != null) {
                if (existing.passwordHash() == null
                    || !passwordEncoder.matches(r.password(), existing.passwordHash())) {
                  throw new BusinessException(
                      ErrorCode.CONFLICT, "이미 사용 중인 아이디입니다. 내 계정이면 비밀번호를 정확히 입력하세요.");
                }
                userId = existing.id();
              } else {
                byte[] phoneEnc =
                    db.sql("select phone_enc from guardian where id = ?")
                        .param(inv.guardianId())
                        .query((rs, i) -> rs.getBytes(1))
                        .single();
                String phoneHash =
                    db.sql("select phone_hash from guardian where id = ?")
                        .param(inv.guardianId())
                        .query(String.class)
                        .single();
                userId =
                    db.sql(
                            """
                            insert into user_account (login_id, password_hash, name, phone_enc, phone_hash)
                            values (?, ?, ?, ?, ?) returning id
                            """)
                        .params(
                            r.loginId().strip(),
                            passwordEncoder.encode(r.password()),
                            inv.guardianName(),
                            phoneEnc,
                            phoneHash)
                        .query(UUID.class)
                        .single();
              }
              db.sql(
                      """
                      insert into tenant_member (tenant_id, user_id, role_id, display_name) values (?, ?, ?, ?)
                      on conflict (tenant_id, user_id) do nothing
                      """)
                  .params(inv.tenantId(), userId, inv.roleId(), inv.guardianName())
                  .update();
              db.sql("update guardian set user_id = ? where id = ?")
                  .params(userId, inv.guardianId())
                  .update();
              db.sql("update invitation set accepted_at = now(), accepted_user_id = ? where id = ?")
                  .params(userId, inv.id())
                  .update();
              audit.record(
                  AuditLogger.ActorType.USER,
                  userId,
                  inv.tenantId(),
                  "PORTAL_JOIN",
                  "GUARDIAN",
                  inv.guardianId(),
                  Map.of("existingAccount", existing != null));
              return new Accepted(r.loginId().strip(), existing != null);
            });
  }

  /** 링크의 긴 토큰 또는 보호자가 입력한 8자 초대 코드로 초대를 찾는다 */
  private Invitation find(String token) {
    if (token == null || token.length() > 100) {
      throw invalid();
    }
    String code = normalizeCode(token);
    boolean byCode = code.length() == 8;
    if (!byCode && token.length() < 20) {
      throw invalid();
    }
    Invitation inv =
        platformDb
            .jdbc()
            .sql(
                """
                select i.id, i.tenant_id, i.role_id, i.link_ref_id, i.target_name, g.phone_last4, i.expires_at, i.accepted_at
                  from invitation i join guardian g on g.id = i.link_ref_id
                 where (case when ? then i.code_hash else i.token_hash end) = ? and i.link_ref_type = 'GUARDIAN'
                """)
            .params(byCode, RefreshTokens.sha256(byCode ? code : token))
            .query(
                (rs, i) ->
                    new Invitation(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getTimestamp(7).toInstant(),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()))
            .optional()
            .orElseThrow(PortalInvitationController::invalid);
    if (inv.acceptedAt() != null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 사용한 초대 링크입니다. 아이디로 로그인하세요.");
    }
    if (inv.expiresAt().isBefore(Instant.now())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "초대 링크가 만료되었습니다. 학원에 다시 요청하세요.");
    }
    return inv;
  }

  private static BusinessException invalid() {
    return new BusinessException(ErrorCode.NOT_FOUND, "초대 링크를 찾을 수 없습니다. 링크를 다시 확인하세요.");
  }

  /** 8자 초대 코드. 보기 좋게 4자씩 끊어 보여 준다 (예: K7QM-3XPA) */
  private static String newCode() {
    StringBuilder sb = new StringBuilder(9);
    for (int i = 0; i < 8; i++) {
      if (i == 4) {
        sb.append('-');
      }
      sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
    }
    return sb.toString();
  }

  /** 입력한 코드의 대소문자·하이픈·공백 차이를 없앤다 */
  static String normalizeCode(String code) {
    return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
  }

  private static String newToken() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
