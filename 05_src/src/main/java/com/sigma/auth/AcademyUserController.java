package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.AccountWithdrawal;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 강사·직원 > 사용자: 이 학원에 속한 모든 로그인 계정(원장·실장·직원·강사·학부모·학생)을 한 화면에서 관리한다.
 *
 * <ul>
 *   <li>조회는 STAFF_READ. 학부모·학생 계정은 STUDENT_READ도 있을 때만 보인다
 *   <li>직원 계정 변경은 STAFF_WRITE, 학부모·학생 계정 변경은 STUDENT_WRITE
 *   <li>원장 계정과 본인 계정은 여기서 바꿀 수 없다
 *   <li>계정(user_account)은 학원마다 따로가 아니라 하나이다. 다른 학원에도 속하거나 운영자인 계정은 비밀번호를 바꿀 수 없다(본인이 직접 바꾼다). 사용
 *       중지는 이 학원 소속(tenant_member)만 막으므로 다른 학원에는 영향이 없다
 *   <li>비밀번호 초기화는 임시 비밀번호를 한 번만 돌려주고, 잠금을 풀고, 그 계정의 모든 로그인을 끊는다. 모두 감사 로그에 남는다
 * </ul>
 */
@RestController
class AcademyUserController {

  private static final String TEMP_CHARS =
      "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Set<String> PORTAL_ROLES = Set.of("GUARDIAN", "STUDENT");

  record UserRow(
      UUID id,
      String name,
      /** STAFF(원장·실장·직원·강사) · GUARDIAN · STUDENT */
      String kind,
      String roleCode,
      String loginId,
      String email,
      String phone,
      /** 학부모: 자녀 이름, 학생: 학년 */
      String related,
      /** 이 학원 소속 상태: ACTIVE · DISABLED */
      String status,
      /** 계정 상태: ACTIVE · LOCKED · DORMANT · WITHDRAWN */
      String accountStatus,
      boolean locked,
      int failedLoginCount,
      boolean mfaEnabled,
      boolean hasPassword,
      List<String> socialProviders,
      Instant lastLoginAt,
      LocalDate joinedOn,
      /** 다른 학원에도 속하거나 운영자인 계정 (비밀번호를 여기서 바꿀 수 없다) */
      boolean shared,
      boolean self,
      /** 로그인한 사람이 이 계정을 바꿀 수 있는지 */
      boolean editable) {}

  record StatusChange(@NotNull @Pattern(regexp = "ACTIVE|DISABLED") String status) {}

  record ResetResult(String loginId, String temporaryPassword, int revokedSessions) {}

  /** newPassword가 비어 있으면 임시 비밀번호를 만든다 */
  record PasswordRequest(@Size(max = 64) String newPassword) {}

  /** 사용자 정보 수정. phone이 null이면 그대로 두고 빈 문자열이면 지운다. roleCode는 직원만(원장·본인 제외) */
  record UpdateUser(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @NotBlank(message = "로그인 아이디를 입력하세요")
          @Pattern(regexp = "^[a-zA-Z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @Pattern(regexp = "MANAGER|STAFF|TEACHER", message = "역할을 선택하세요") String roleCode) {}

  /** 학부모 계정 추가: 학생에 등록된 보호자에게 로그인 계정을 만든다. password가 비면 임시 비밀번호 */
  record CreateGuardian(
      @NotNull(message = "보호자를 선택하세요") UUID guardianId,
      @NotBlank(message = "로그인 아이디를 입력하세요")
          @Pattern(regexp = "^[a-zA-Z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @Size(max = 64) String password,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email) {}

  record Created(UUID id, String loginId, String temporaryPassword) {}

  /** 아직 계정이 없는 보호자 (학부모 계정 추가 화면의 선택 목록) */
  record GuardianCandidate(UUID id, String name, String phone, String children) {}

  private record Target(UUID memberId, UUID userId, String name, String role, String loginId) {}

  private final JdbcClient jdbc;
  private final PlatformDb platformDb;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final PasswordEncoder passwordEncoder;
  private final RefreshTokens refreshTokens;
  private final AuditLogger audit;
  private final AccountWithdrawal accounts;

  AcademyUserController(
      DataSource dataSource,
      PlatformDb platformDb,
      AccessGuard guard,
      PiiCipher cipher,
      PiiHasher hasher,
      PasswordEncoder passwordEncoder,
      RefreshTokens refreshTokens,
      AuditLogger audit,
      AccountWithdrawal accounts) {
    this.jdbc = JdbcClient.create(dataSource);
    this.platformDb = platformDb;
    this.guard = guard;
    this.cipher = cipher;
    this.hasher = hasher;
    this.passwordEncoder = passwordEncoder;
    this.refreshTokens = refreshTokens;
    this.audit = audit;
    this.accounts = accounts;
  }

  // =====================================================================
  // 목록
  // =====================================================================
  @GetMapping("/api/v1/academy/users")
  @Transactional(readOnly = true)
  List<UserRow> list() {
    CurrentUser user = guard.read(Permission.STAFF_READ);
    boolean portal = has(Permission.STUDENT_READ, false);
    boolean staffWrite = has(Permission.STAFF_WRITE, true);
    boolean studentWrite = has(Permission.STUDENT_WRITE, true);
    record Raw(
        UUID memberId,
        UUID userId,
        String name,
        String role,
        String loginId,
        String email,
        byte[] phone,
        String related,
        String status,
        String accountStatus,
        boolean locked,
        int failed,
        boolean mfa,
        boolean hasPassword,
        Instant lastLoginAt,
        LocalDate joinedOn) {}
    // RLS: 이 학원 소속(tenant_member)과 보호자·학생만 보인다
    List<Raw> raws =
        jdbc.sql(
                """
                select m.id, m.user_id, m.display_name, r.code as role_code, u.login_id, u.email, u.phone_enc,
                       case r.code
                         when 'GUARDIAN' then (select string_agg(distinct s.name, ', ')
                                                 from guardian g join student_guardian sg on sg.guardian_id = g.id
                                                 join student s on s.id = sg.student_id
                                                where g.user_id = m.user_id)
                         when 'STUDENT' then (select string_agg(coalesce(s.grade, ''), ', ') from student s where s.user_id = m.user_id)
                       end as related,
                       m.status, u.status as account_status, coalesce(u.locked_until > now(), false) as locked,
                       u.failed_login_count, u.mfa_enabled, u.password_hash is not null as has_password,
                       u.last_login_at, m.joined_on
                  from tenant_member m
                  join tenant_role r on r.id = m.role_id
                  join user_account u on u.id = m.user_id
                 where r.code <> 'KIOSK' and (? or r.code not in ('GUARDIAN', 'STUDENT'))
                 order by case r.code when 'OWNER' then 0 when 'MANAGER' then 1 when 'STAFF' then 2
                                      when 'TEACHER' then 3 when 'GUARDIAN' then 4 else 5 end, m.display_name
                """)
            .param(portal)
            .query(
                (rs, i) ->
                    new Raw(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("display_name"),
                        rs.getString("role_code"),
                        rs.getString("login_id"),
                        rs.getString("email"),
                        rs.getBytes("phone_enc"),
                        rs.getString("related"),
                        rs.getString("status"),
                        rs.getString("account_status"),
                        rs.getBoolean("locked"),
                        rs.getInt("failed_login_count"),
                        rs.getBoolean("mfa_enabled"),
                        rs.getBoolean("has_password"),
                        instant(rs.getTimestamp("last_login_at")),
                        rs.getObject("joined_on", LocalDate.class)))
            .list();
    if (raws.isEmpty()) {
      return List.of();
    }
    UUID[] userIds = raws.stream().map(Raw::userId).distinct().toArray(UUID[]::new);
    // 다른 학원 소속·운영자 여부와 간편 로그인 연결은 학원 경계를 넘는 정보라 PlatformDb로 이 학원 계정만 조회한다
    Set<UUID> shared =
        new HashSet<>(
            platformDb
                .jdbc()
                .sql(
                    """
                    select user_id from tenant_member where user_id = any(?) and tenant_id <> ?
                    union select user_id from platform_operator where user_id = any(?)
                    """)
                .params(userIds, user.tenantId(), userIds)
                .query(UUID.class)
                .list());
    Map<UUID, List<String>> social = new HashMap<>();
    platformDb
        .jdbc()
        .sql(
            "select user_id, provider from user_social_account where user_id = any(?) order by provider")
        .param(userIds)
        .query(
            (rs, i) ->
                social
                    .computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                    .add(rs.getString(2)))
        .list();
    List<UserRow> rows = new ArrayList<>(raws.size());
    for (Raw r : raws) {
      String kind = PORTAL_ROLES.contains(r.role()) ? r.role() : "STAFF";
      boolean self = r.memberId().equals(user.memberId());
      boolean editable =
          !self && !"OWNER".equals(r.role()) && ("STAFF".equals(kind) ? staffWrite : studentWrite);
      String related = r.related() == null || r.related().isBlank() ? null : r.related();
      rows.add(
          new UserRow(
              r.memberId(),
              r.name(),
              kind,
              r.role(),
              r.loginId(),
              r.email(),
              r.phone() == null ? null : Masking.phone(cipher.decrypt(r.phone())),
              related,
              "ACTIVE".equals(r.status()) ? "ACTIVE" : "DISABLED",
              r.accountStatus(),
              r.locked(),
              r.failed(),
              r.mfa(),
              r.hasPassword(),
              social.getOrDefault(r.userId(), List.of()),
              r.lastLoginAt(),
              r.joinedOn(),
              shared.contains(r.userId()),
              self,
              editable));
    }
    return rows;
  }

  // =====================================================================
  // 비밀번호 초기화 · 잠금 해제 · 사용 중지
  // =====================================================================
  @PostMapping("/api/v1/academy/users/{id}/password")
  @Transactional
  ResetResult resetPassword(
      @PathVariable UUID id, @Valid @RequestBody(required = false) PasswordRequest r) {
    Target t = target(id);
    CurrentUser user = checkWrite(t);
    if (isShared(t.userId(), user.tenantId())) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          "다른 학원이나 운영자로도 쓰는 계정이라 여기서 비밀번호를 바꿀 수 없습니다. 본인이 로그인 후 직접 바꾸도록 안내하세요.");
    }
    boolean hasPassword =
        platformDb
            .jdbc()
            .sql("select password_hash is not null from user_account where id = ?")
            .param(t.userId())
            .query(Boolean.class)
            .single();
    if (!hasPassword) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "간편 로그인(소셜) 전용 계정이라 비밀번호가 없습니다.");
    }
    String typed = r == null || r.newPassword() == null ? "" : r.newPassword();
    boolean generated = typed.isBlank();
    String password = generated ? temporaryPassword() : typed;
    if (!generated) {
      validatePassword(password);
    }
    platformDb
        .jdbc()
        .sql(
            "update user_account set password_hash = ?, failed_login_count = 0, locked_until = null, updated_at = now() where id = ?")
        .params(passwordEncoder.encode(password), t.userId())
        .update();
    int revoked = refreshTokens.revokeOthers(t.userId(), null);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_PASSWORD_RESET",
        "TENANT_MEMBER",
        t.memberId(),
        Map.of("role", t.role(), "generated", generated, "revokedSessions", revoked));
    return new ResetResult(t.loginId(), generated ? password : null, revoked);
  }

  /** 로그인 실패로 잠긴 계정을 푼다 (비밀번호는 그대로) */
  @PostMapping("/api/v1/academy/users/{id}/unlock")
  @Transactional
  void unlock(@PathVariable UUID id) {
    Target t = target(id);
    CurrentUser user = checkWrite(t);
    boolean operator =
        platformDb
            .jdbc()
            .sql("select exists (select 1 from platform_operator where user_id = ?)")
            .param(t.userId())
            .query(Boolean.class)
            .single();
    if (operator) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "운영자 계정은 학원에서 잠금을 풀 수 없습니다.");
    }
    platformDb
        .jdbc()
        .sql(
            "update user_account set failed_login_count = 0, locked_until = null, updated_at = now() where id = ?")
        .param(t.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_UNLOCK",
        "TENANT_MEMBER",
        t.memberId(),
        Map.of("role", t.role()));
  }

  /**
   * 간편 로그인(카카오·네이버·구글) 연결을 끊는다. 본인 것은 언제나(원장 포함), 다른 사람 것은 쓰기 권한으로 끊는다. 비밀번호도 다른 간편 로그인도 없어 로그인할
   * 방법이 사라지는 경우와, 다른 학원·운영자로도 쓰는 계정은 막는다.
   */
  @DeleteMapping("/api/v1/academy/users/{id}/social/{provider}")
  @Transactional
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void unlinkSocial(@PathVariable UUID id, @PathVariable String provider) {
    String p = provider.toUpperCase(Locale.ROOT);
    if (!Set.of("KAKAO", "NAVER", "GOOGLE").contains(p)) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "지원하지 않는 간편 로그인입니다.");
    }
    Target t = target(id);
    CurrentUser me = CurrentUser.require();
    boolean self = t.memberId().equals(me.memberId());
    CurrentUser user = self ? me : checkWrite(t);
    if (!self && isShared(t.userId(), user.tenantId())) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          "다른 학원이나 운영자로도 쓰는 계정이라 여기서 간편 로그인 연결을 끊을 수 없습니다. 본인이 내 정보에서 해제하도록 안내하세요.");
    }
    boolean hasPassword =
        platformDb
            .jdbc()
            .sql("select password_hash is not null from user_account where id = ?")
            .param(t.userId())
            .query(Boolean.class)
            .single();
    int others =
        platformDb
            .jdbc()
            .sql("select count(*) from user_social_account where user_id = ? and provider <> ?")
            .params(t.userId(), p)
            .query(Integer.class)
            .single();
    if (!hasPassword && others == 0) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, "비밀번호도 다른 간편 로그인도 없어, 연결을 끊으면 로그인할 수 없습니다. 먼저 비밀번호를 정하세요.");
    }
    int removed =
        platformDb
            .jdbc()
            .sql("delete from user_social_account where user_id = ? and provider = ?")
            .params(t.userId(), p)
            .update();
    if (removed == 0) {
      throw new BusinessException(
          ErrorCode.NOT_FOUND, "연결된 " + AuthService.label(p) + " 계정이 없습니다.");
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_SOCIAL_UNLINK",
        "TENANT_MEMBER",
        t.memberId(),
        Map.of("role", t.role(), "provider", p));
  }

  /** 이 학원 소속만 사용 중지·재개한다. 사용 중지하면 이 학원으로는 로그인·포털 접속을 할 수 없다 */
  @PutMapping("/api/v1/academy/users/{id}/status")
  @Transactional
  void changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
    Target t = target(id);
    CurrentUser user = checkWrite(t);
    jdbc.sql(
            "update tenant_member set status = ?, left_on = case when ? = 'ACTIVE' then null else current_date end, updated_at = now() where id = ?")
        .params(r.status(), r.status(), id)
        .update();
    guard.evict(id);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_STATUS_CHANGE",
        "TENANT_MEMBER",
        id,
        Map.of("role", t.role(), "status", r.status()));
  }

  // =====================================================================
  // 추가 · 수정 · 삭제
  // =====================================================================

  /** 계정이 없는 보호자 목록 (학생에 등록된 보호자) */
  @GetMapping("/api/v1/academy/users/guardian-candidates")
  @Transactional(readOnly = true)
  List<GuardianCandidate> guardianCandidates() {
    guard.read(Permission.STUDENT_READ);
    return jdbc.sql(
            """
            select g.id, g.name, g.phone_enc,
                   (select string_agg(s.name, ', ' order by s.name) from student_guardian sg join student s on s.id = sg.student_id
                     where sg.guardian_id = g.id and s.status <> 'WITHDRAWN') as children
              from guardian g
             where g.user_id is null
               and exists (select 1 from student_guardian sg join student s on s.id = sg.student_id
                            where sg.guardian_id = g.id and s.status <> 'WITHDRAWN')
             order by g.name
            """)
        .query(
            (rs, i) ->
                new GuardianCandidate(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    Masking.phone(cipher.decrypt(rs.getBytes(3))),
                    rs.getString(4)))
        .list();
  }

  /** 학부모 계정 추가 (포털 초대 수락과 같은 결과: 계정 + 이 학원 학부모 소속 + 보호자 연결) */
  @PostMapping("/api/v1/academy/users/guardians")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Created createGuardian(@Valid @RequestBody CreateGuardian r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    record Guardian(String name, byte[] phoneEnc, String phoneHash, UUID userId) {}
    Guardian g =
        jdbc.sql("select name, phone_enc, phone_hash, user_id from guardian where id = ?")
            .param(r.guardianId())
            .query(
                (rs, i) ->
                    new Guardian(
                        rs.getString(1),
                        rs.getBytes(2),
                        rs.getString(3),
                        rs.getObject(4, UUID.class)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "보호자를 찾을 수 없습니다."));
    if (g.userId() != null) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 계정이 있는 보호자입니다.");
    }
    String loginId = r.loginId().strip();
    requireFreeLoginId(loginId, null);
    String email = blank(r.email()) ? null : r.email().strip().toLowerCase();
    requireFreeEmail(email, null);
    boolean generated = blank(r.password());
    String password = generated ? temporaryPassword() : r.password();
    if (!generated) {
      validatePassword(password);
    }
    UUID roleId =
        jdbc.sql("select id from tenant_role where code = 'GUARDIAN'")
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학부모 역할을 찾을 수 없습니다."));
    UUID userId =
        jdbc.sql(
                """
                insert into user_account (login_id, email, password_hash, name, phone_enc, phone_hash)
                values (?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                loginId,
                email,
                passwordEncoder.encode(password),
                g.name(),
                g.phoneEnc(),
                g.phoneHash())
            .query(UUID.class)
            .single();
    UUID memberId =
        jdbc.sql(
                "insert into tenant_member (tenant_id, user_id, role_id, display_name) values (?, ?, ?, ?) returning id")
            .params(user.tenantId(), userId, roleId, g.name())
            .query(UUID.class)
            .single();
    jdbc.sql("update guardian set user_id = ?, updated_at = now() where id = ?")
        .params(userId, r.guardianId())
        .update();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_CREATE",
        "TENANT_MEMBER",
        memberId,
        Map.of("role", "GUARDIAN", "loginId", loginId, "generated", generated));
    return new Created(memberId, loginId, generated ? password : null);
  }

  /** 사용자 정보 수정. 이름은 이 학원에서 보이는 이름(소속)과 계정 이름을 함께 바꾼다. 다른 학원에도 속한 계정은 아이디·이메일·연락처를 바꿀 수 없다(이름만) */
  @PutMapping("/api/v1/academy/users/{id}")
  @Transactional
  void update(@PathVariable UUID id, @Valid @RequestBody UpdateUser r) {
    Target t = target(id);
    CurrentUser user = checkWrite(t);
    boolean shared = isShared(t.userId(), user.tenantId());
    String loginId = r.loginId().strip();
    String email = blank(r.email()) ? null : r.email().strip().toLowerCase();
    record Account(String loginId, String email) {}
    Account current =
        platformDb
            .jdbc()
            .sql("select login_id, email from user_account where id = ?")
            .param(t.userId())
            .query((rs, i) -> new Account(rs.getString(1), rs.getString(2)))
            .single();
    boolean accountChange =
        !loginId.equalsIgnoreCase(Optional.ofNullable(current.loginId()).orElse(""))
            || !Optional.ofNullable(email)
                .orElse("")
                .equals(Optional.ofNullable(current.email()).orElse(""))
            || r.phone() != null;
    if (shared && accountChange) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE,
          "다른 학원이나 운영자로도 쓰는 계정이라 이름만 바꿀 수 있습니다. 아이디·이메일·연락처는 본인이 직접 바꾸도록 안내하세요.");
    }
    String role = t.role();
    if (r.roleCode() != null && !PORTAL_ROLES.contains(t.role())) {
      role = r.roleCode();
    }
    if (!shared) {
      requireFreeLoginId(loginId, t.userId());
      requireFreeEmail(email, t.userId());
      jdbc.sql(
              "update user_account set login_id = ?, email = ?, name = ?, updated_at = now() where id = ?")
          .params(loginId, email, r.name().strip(), t.userId())
          .update();
      if (r.phone() != null) {
        String phone = blank(r.phone()) ? null : r.phone();
        jdbc.sql(
                "update user_account set phone_enc = ?, phone_hash = ?, updated_at = now() where id = ?")
            .params(cipher.encrypt(phone), hasher.hashPhone(phone), t.userId())
            .update();
      }
    }
    jdbc.sql(
            """
            update tenant_member set display_name = ?, updated_at = now(),
                   role_id = (select id from tenant_role where code = ?)
             where id = ?
            """)
        .params(r.name().strip(), role, id)
        .update();
    if (!role.equals(t.role())) {
      guard.evict(id);
    }
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_UPDATE",
        "TENANT_MEMBER",
        id,
        Map.of(
            "role",
            role,
            "loginIdChanged",
            !loginId.equals(t.loginId()),
            "phoneChanged",
            r.phone() != null));
  }

  /**
   * 사용자 삭제: 이 학원 소속을 지운다. 학부모·학생은 보호자·학생 연결도 끊는다(보호자·학생 정보는 남는다). 다른 곳에 쓰이지 않는 계정은 탈퇴 처리해 아이디를 다시 쓸
   * 수 있다. 업무 기록이 있는 직원은 지울 수 없고 사용 중지해야 한다
   */
  @DeleteMapping("/api/v1/academy/users/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    Target t = target(id);
    CurrentUser user = checkWrite(t);
    if ("GUARDIAN".equals(t.role())) {
      jdbc.sql("update guardian set user_id = null, updated_at = now() where user_id = ?")
          .param(t.userId())
          .update();
    } else if ("STUDENT".equals(t.role())) {
      jdbc.sql("update student set user_id = null, updated_at = now() where user_id = ?")
          .param(t.userId())
          .update();
    }
    try {
      jdbc.sql("delete from tenant_member where id = ?").param(id).update();
    } catch (DataIntegrityViolationException e) {
      throw new BusinessException(ErrorCode.CONFLICT, "수업·출결·상담 등 업무 기록이 있어 삭제할 수 없습니다. 사용 중지하세요.");
    }
    accounts.withdrawIfUnusedAfterCommit(t.userId());
    guard.evict(id);
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "USER_DELETE",
        "TENANT_MEMBER",
        id,
        Map.of("role", t.role(), "name", t.name()));
  }

  // =====================================================================
  private void requireFreeLoginId(String loginId, UUID self) {
    boolean taken =
        platformDb
            .jdbc()
            .sql(
                "select exists (select 1 from user_account where lower(login_id) = lower(?) and id is distinct from ?)")
            .params(loginId, self)
            .query(Boolean.class)
            .single();
    if (taken) {
      throw new BusinessException(
          ErrorCode.CONFLICT,
          "이미 사용 중인 아이디입니다: "
              + loginId
              + " (아이디는 Sigma의 모든 학원에서 하나만 쓸 수 있어, 다른 학원에서 쓰는 아이디일 수 있습니다. 다른 아이디를 입력하세요)");
    }
  }

  private void requireFreeEmail(String email, UUID self) {
    if (email == null) {
      return;
    }
    boolean taken =
        platformDb
            .jdbc()
            .sql(
                "select exists (select 1 from user_account where lower(email) = ? and id is distinct from ?)")
            .params(email, self)
            .query(Boolean.class)
            .single();
    if (taken) {
      throw new BusinessException(ErrorCode.CONFLICT, "이미 가입된 이메일입니다: " + email);
    }
  }

  private static void validatePassword(String password) {
    if (password.length() < 8
        || !password.matches(".*[A-Za-z].*")
        || !password.matches(".*\\d.*")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "비밀번호는 8~64자, 영문과 숫자를 모두 포함해야 합니다.");
    }
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  private Target target(UUID id) {
    return jdbc.sql(
            """
            select m.id, m.user_id, m.display_name, r.code, u.login_id
              from tenant_member m join tenant_role r on r.id = m.role_id join user_account u on u.id = m.user_id
             where m.id = ? and r.code <> 'KIOSK'
            """)
        .param(id)
        .query(
            (rs, i) ->
                new Target(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "사용자를 찾을 수 없습니다."));
  }

  /** 대상에 맞는 쓰기 권한 확인 + 원장·본인 계정 보호 */
  private CurrentUser checkWrite(Target t) {
    CurrentUser user =
        guard.write(
            PORTAL_ROLES.contains(t.role()) ? Permission.STUDENT_WRITE : Permission.STAFF_WRITE);
    if ("OWNER".equals(t.role())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "원장 계정은 여기서 바꿀 수 없습니다.");
    }
    if (t.memberId().equals(user.memberId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "본인 계정은 여기서 바꿀 수 없습니다. 내 정보에서 바꾸세요.");
    }
    return user;
  }

  private boolean isShared(UUID userId, UUID tenantId) {
    return platformDb
        .jdbc()
        .sql(
            """
            select exists (select 1 from tenant_member where user_id = ? and tenant_id <> ?)
                or exists (select 1 from platform_operator where user_id = ?)
            """)
        .params(userId, tenantId, userId)
        .query(Boolean.class)
        .single();
  }

  /** 권한이 있는지 (없으면 예외 대신 false) */
  private boolean has(Permission permission, boolean write) {
    try {
      if (write) {
        guard.write(permission);
      } else {
        guard.read(permission);
      }
      return true;
    } catch (BusinessException e) {
      return false;
    }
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
