package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.TokenIssuer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 가입·로그인·학원 선택·내 정보 (FR-CM-001, 002, 007). */
@Service
class AuthService {

  private static final int MAX_FAILURES = 5;
  private static final int LOCK_MINUTES = 15;

  private final PlatformDb db;
  private final PasswordEncoder passwordEncoder;
  private final VerificationService verification;
  private final AcademyProvisioner provisioner;
  private final TokenIssuer tokens;
  private final RefreshTokens refreshTokens;
  private final AuditLogger audit;
  private final MfaService mfa;

  /** 존재하지 않는 아이디에도 같은 시간이 걸리도록 비교에 쓰는 해시 (사용자 존재 여부 추측 방지) */
  private final String dummyHash;

  AuthService(
      PlatformDb db,
      PasswordEncoder passwordEncoder,
      VerificationService verification,
      AcademyProvisioner provisioner,
      TokenIssuer tokens,
      RefreshTokens refreshTokens,
      AuditLogger audit,
      MfaService mfa) {
    this.mfa = mfa;
    this.db = db;
    this.passwordEncoder = passwordEncoder;
    this.verification = verification;
    this.provisioner = provisioner;
    this.tokens = tokens;
    this.refreshTokens = refreshTokens;
    this.audit = audit;
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  record SessionTokens(TokenIssuer.IssuedToken access, RefreshTokens.Issued refresh) {}

  // =====================================================================
  // 가입 (FR-CM-001, 008)
  // =====================================================================
  SessionTokens signup(AuthDtos.SignupRequest request, String ip, String userAgent) {
    if (!request.password().matches(".*[A-Za-z].*") || !request.password().matches(".*\\d.*")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "비밀번호는 영문과 숫자를 모두 포함해야 합니다.");
    }
    Set<UUID> agreed =
        request.agreements().stream()
            .filter(AuthDtos.Agreement::isAgreed)
            .map(AuthDtos.Agreement::termsId)
            .collect(Collectors.toSet());
    List<UUID> required =
        db.jdbc()
            .sql(
                "select id from terms t where required and effective_at <= now() and version = (select max(version) from terms t2 where t2.type = t.type)")
            .query(UUID.class)
            .list();
    if (!agreed.containsAll(required)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "필수 약관에 모두 동의해야 합니다.");
    }
    AcademyProvisioner.Result created =
        db.transaction()
            .execute(
                status -> {
                  verification.consume(request.verificationId(), request.verificationCode());
                  if (provisioner.loginIdTaken(request.loginId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "이미 사용 중인 아이디입니다.");
                  }
                  var a = request.academy();
                  AcademyProvisioner.Result result =
                      provisioner.create(
                          new AcademyProvisioner.Owner(
                              request.loginId(),
                              request.password(),
                              request.name(),
                              request.email(),
                              request.phone()),
                          new AcademyProvisioner.Academy(
                              a.name(), a.businessNo(), a.academyRegNo(), a.address()));
                  provisioner.agreeTerms(result.userId(), request.agreements(), ip);
                  return result;
                });
    audit.record(
        ActorType.USER,
        created.userId(),
        created.tenantId(),
        "SIGNUP",
        "TENANT",
        created.tenantId(),
        Map.of("academy", request.academy().name()));
    return tenantSession(created.userId(), created.tenantId(), null, ip, userAgent);
  }

  List<AuthDtos.TermsView> currentTerms() {
    return db.jdbc()
        .sql(
            """
            select id, type, version, content, required from terms t
             where effective_at <= now() and version = (select max(version) from terms t2 where t2.type = t.type)
             order by required desc, type
            """)
        .query(
            (rs, i) ->
                new AuthDtos.TermsView(
                    rs.getObject("id", UUID.class),
                    rs.getString("type"),
                    rs.getString("version"),
                    rs.getString("content"),
                    rs.getBoolean("required")))
        .list();
  }

  // =====================================================================
  // 로그인 (FR-CM-002) — 5회 실패 시 15분 잠금
  // =====================================================================
  AuthDtos.LoginResponse login(String loginId, String password) {
    return loginResponse(authenticate(loginId, password));
  }

  /** 아이디·비밀번호 확인 (실패 횟수·잠금 포함). 맞으면 계정 행을 돌려준다 */
  private Map<String, Object> authenticate(String loginId, String password) {
    Map<String, Object> user =
        db
            .jdbc()
            .sql(
                """
                select id, name, password_hash, status, failed_login_count, mfa_enabled, locked_until > now() as locked,
                       ceil(extract(epoch from (locked_until - now())) / 60) as locked_minutes
                  from user_account where lower(login_id) = lower(?) or lower(email) = lower(?)
                 order by (lower(login_id) = lower(?)) desc limit 1
                """)
            .params(loginId, loginId, loginId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElse(null);
    if (user == null) {
      passwordEncoder.matches(password, dummyHash);
      audit.record(
          ActorType.USER,
          null,
          null,
          "LOGIN_FAILURE",
          "USER",
          null,
          Map.of("reason", "UNKNOWN_ID"));
      throw invalidCredentials();
    }
    UUID userId = (UUID) user.get("id");
    if (Boolean.TRUE.equals(user.get("locked"))) {
      throw new BusinessException(
          ErrorCode.ACCOUNT_LOCKED,
          "로그인 실패가 많아 계정이 잠겼습니다. "
              + ((Number) user.get("locked_minutes")).intValue()
              + "분 후 다시 시도하세요.");
    }
    if (!"ACTIVE".equals(user.get("status")) && !"LOCKED".equals(user.get("status"))) {
      throw invalidCredentials();
    }
    String hash = (String) user.get("password_hash");
    if (hash == null || !passwordEncoder.matches(password, hash)) {
      int failures = ((Number) user.get("failed_login_count")).intValue() + 1;
      if (failures >= MAX_FAILURES) {
        db.jdbc()
            .sql(
                "update user_account set failed_login_count = 0, locked_until = now() + make_interval(mins => ?) where id = ?")
            .params(LOCK_MINUTES, userId)
            .update();
        audit.record(
            ActorType.USER,
            userId,
            null,
            "ACCOUNT_LOCKED",
            "USER",
            userId,
            Map.of("failures", failures));
        throw new BusinessException(
            ErrorCode.ACCOUNT_LOCKED,
            "비밀번호를 " + MAX_FAILURES + "회 틀려 계정이 " + LOCK_MINUTES + "분 동안 잠겼습니다.");
      }
      db.jdbc()
          .sql("update user_account set failed_login_count = ? where id = ?")
          .params(failures, userId)
          .update();
      audit.record(
          ActorType.USER,
          userId,
          null,
          "LOGIN_FAILURE",
          "USER",
          userId,
          Map.of("failures", failures));
      throw invalidCredentials();
    }
    db.jdbc()
        .sql(
            "update user_account set failed_login_count = 0, locked_until = null, status = 'ACTIVE', last_login_at = now() where id = ?")
        .param(userId)
        .update();
    audit.record(ActorType.USER, userId, null, "LOGIN_SUCCESS", "USER", userId, null);
    return user;
  }

  private AuthDtos.LoginResponse loginResponse(Map<String, Object> user) {
    UUID userId = (UUID) user.get("id");
    boolean operator = isOperator(userId);
    boolean mfaOn = Boolean.TRUE.equals(user.get("mfa_enabled"));
    return new AuthDtos.LoginResponse(
        tokens.loginToken(userId, mfaOn).value(),
        mfaOn,
        operator && !mfaOn && mfa.operatorRequired(),
        operator,
        (String) user.get("name"),
        memberships(userId));
  }

  // =====================================================================
  // 간편 로그인 (FR-CM-003) — 플랫폼 운영자는 쓸 수 없다
  // =====================================================================

  /** 이미 연결된 간편 로그인 계정으로 로그인 */
  AuthDtos.LoginResponse socialLogin(UUID userId, String provider) {
    Map<String, Object> user =
        db.jdbc()
            .sql(
                "select id, name, status, mfa_enabled, coalesce(locked_until > now(), false) as locked from user_account where id = ?")
            .param(userId)
            .query()
            .singleRow();
    if (Boolean.TRUE.equals(user.get("locked"))) {
      throw new BusinessException(ErrorCode.ACCOUNT_LOCKED, "로그인 실패가 많아 계정이 잠겼습니다. 잠시 후 다시 시도하세요.");
    }
    if (!"ACTIVE".equals(user.get("status")) && !"LOCKED".equals(user.get("status"))) {
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "사용할 수 없는 계정입니다.");
    }
    rejectOperator(userId);
    db.jdbc()
        .sql(
            "update user_account set failed_login_count = 0, status = 'ACTIVE', last_login_at = now() where id = ?")
        .param(userId)
        .update();
    audit.record(
        ActorType.USER, userId, null, "LOGIN_SUCCESS", "USER", userId, Map.of("method", provider));
    return loginResponse(user);
  }

  /** 처음 쓰는 간편 로그인 계정을 아이디·비밀번호로 확인한 기존 계정에 연결하고 로그인 */
  AuthDtos.LoginResponse linkSocial(
      String loginId, String password, String provider, String providerUserId, String email) {
    Map<String, Object> user = authenticate(loginId, password);
    UUID userId = (UUID) user.get("id");
    rejectOperator(userId);
    // 탈퇴(삭제)된 계정에 남아 있던 연결은 정리하고 새로 연결한다
    db.jdbc()
        .sql(
            """
            delete from user_social_account a using user_account u
             where u.id = a.user_id and u.status = 'WITHDRAWN' and a.provider = ? and a.provider_user_id = ?
            """)
        .params(provider, providerUserId)
        .update();
    boolean taken =
        db.jdbc()
            .sql(
                "select exists (select 1 from user_social_account where provider = ? and provider_user_id = ?)")
            .params(provider, providerUserId)
            .query(Boolean.class)
            .single();
    if (taken) {
      throw new BusinessException(ErrorCode.CONFLICT, "이 간편 로그인 계정은 이미 다른 아이디에 연결되어 있습니다.");
    }
    boolean hasOther =
        db.jdbc()
            .sql(
                "select exists (select 1 from user_social_account where user_id = ? and provider = ?)")
            .params(userId, provider)
            .query(Boolean.class)
            .single();
    if (hasOther) {
      throw new BusinessException(
          ErrorCode.CONFLICT,
          "이 아이디에는 이미 다른 " + label(provider) + " 계정이 연결되어 있습니다. 내 정보에서 연결을 해제한 뒤 다시 시도하세요.");
    }
    db.jdbc()
        .sql(
            "insert into user_social_account (user_id, provider, provider_user_id, email) values (?, ?, ?, ?)")
        .params(userId, provider, providerUserId, email)
        .update();
    audit.record(
        ActorType.USER, userId, null, "SOCIAL_LINK", "USER", userId, Map.of("provider", provider));
    return loginResponse(user);
  }

  /** 내 간편 로그인 연결 목록 */
  List<AuthDtos.SocialAccount> socialAccounts(UUID userId) {
    return db.jdbc()
        .sql(
            "select provider, email, linked_at from user_social_account where user_id = ? order by provider")
        .param(userId)
        .query(
            (rs, i) ->
                new AuthDtos.SocialAccount(
                    rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant()))
        .list();
  }

  /** 간편 로그인 연결 해제. 비밀번호도 다른 간편 로그인도 없으면 로그인할 수단이 없어지므로 막는다 */
  void unlinkSocial(UUID userId, String provider) {
    boolean hasPassword =
        db.jdbc()
            .sql("select password_hash is not null from user_account where id = ?")
            .param(userId)
            .query(Boolean.class)
            .single();
    int others =
        db.jdbc()
            .sql("select count(*) from user_social_account where user_id = ? and provider <> ?")
            .params(userId, provider)
            .query(Integer.class)
            .single();
    if (!hasPassword && others == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "다른 로그인 수단이 없어 연결을 해제할 수 없습니다.");
    }
    int removed =
        db.jdbc()
            .sql("delete from user_social_account where user_id = ? and provider = ?")
            .params(userId, provider)
            .update();
    if (removed == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "연결된 " + label(provider) + " 계정이 없습니다.");
    }
    audit.record(
        ActorType.USER,
        userId,
        null,
        "SOCIAL_UNLINK",
        "USER",
        userId,
        Map.of("provider", provider));
  }

  private void rejectOperator(UUID userId) {
    if (isOperator(userId)) {
      throw new BusinessException(
          ErrorCode.PERMISSION_DENIED, "운영자 계정은 간편 로그인을 쓸 수 없습니다. 아이디·비밀번호로 로그인하세요.");
    }
  }

  static String label(String provider) {
    return switch (provider) {
      case "NAVER" -> "네이버";
      case "KAKAO" -> "카카오";
      case "GOOGLE" -> "Google";
      default -> provider;
    };
  }

  private static BusinessException invalidCredentials() {
    return new BusinessException(ErrorCode.UNAUTHENTICATED, "아이디 또는 비밀번호가 올바르지 않습니다.");
  }

  private List<AuthDtos.TenantOption> memberships(UUID userId) {
    return db.jdbc()
        .sql(
            """
            select t.id, t.name, t.logo_url, r.code, t.status
              from tenant_member m
              join tenant t on t.id = m.tenant_id
              join tenant_role r on r.id = m.role_id
             where m.user_id = ? and m.status = 'ACTIVE' and t.status <> 'CANCELED'
             order by t.name
            """)
        .param(userId)
        .query(
            (rs, i) ->
                new AuthDtos.TenantOption(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("logo_url"),
                    rs.getString("code"),
                    rs.getString("status")))
        .list();
  }

  private boolean isOperator(UUID userId) {
    return db.jdbc()
        .sql(
            "select exists (select 1 from platform_operator where user_id = ? and status = 'ACTIVE')")
        .param(userId)
        .query(Boolean.class)
        .single();
  }

  // =====================================================================
  // 학원 선택 → 토큰 (FR-CM-007)
  // =====================================================================
  SessionTokens selectSession(
      CurrentUser user, AuthDtos.TenantSessionRequest request, String ip, String userAgent) {
    if (CurrentUser.mfaPending()) {
      throw new BusinessException(ErrorCode.MFA_REQUIRED, "인증 앱의 6자리 코드를 먼저 확인하세요.");
    }
    if (request.isPlatform()) {
      if (mfa.operatorSetupMissing(user.userId())) {
        throw new BusinessException(ErrorCode.MFA_REQUIRED, "운영 콘솔은 2단계 인증(OTP)을 등록해야 들어갈 수 있습니다.");
      }
      String role =
          db.jdbc()
              .sql("select role from platform_operator where user_id = ? and status = 'ACTIVE'")
              .param(user.userId())
              .query(String.class)
              .optional()
              .orElseThrow(
                  () -> new BusinessException(ErrorCode.PERMISSION_DENIED, "운영 콘솔 권한이 없습니다."));
      audit.record(
          ActorType.OPERATOR, user.userId(), null, "PLATFORM_SESSION", "USER", user.userId(), null);
      return new SessionTokens(
          tokens.platformAccess(user.userId(), role),
          refreshTokens.issue(
              new RefreshTokens.Session(user.userId(), null, null, true), null, ip, userAgent));
    }
    if (request.tenantId() == null) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학원을 선택하세요.");
    }
    return tenantSession(user.userId(), request.tenantId(), null, ip, userAgent);
  }

  SessionTokens tenantSession(
      UUID userId, UUID tenantId, UUID familyId, String ip, String userAgent) {
    Map<String, Object> member =
        db
            .jdbc()
            .sql(
                """
                select m.id, r.code, r.data_scope from tenant_member m
                  join tenant_role r on r.id = m.role_id
                  join tenant t on t.id = m.tenant_id
                 where m.user_id = ? and m.tenant_id = ? and m.status = 'ACTIVE' and t.status <> 'CANCELED'
                """)
            .params(userId, tenantId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(
                () -> new BusinessException(ErrorCode.PERMISSION_DENIED, "이 학원에 소속되어 있지 않습니다."));
    UUID memberId = (UUID) member.get("id");
    return new SessionTokens(
        tokens.tenantAccess(
            userId,
            tenantId,
            memberId,
            (String) member.get("code"),
            (String) member.get("data_scope")),
        refreshTokens.issue(
            new RefreshTokens.Session(userId, tenantId, memberId, false), familyId, ip, userAgent));
  }

  /** Refresh 토큰으로 새 Access 토큰. 소속·권한이 바뀌었으면 새 값으로 발급된다. */
  SessionTokens refresh(String rawRefresh, String ip, String userAgent) {
    RefreshTokens.Issued next = refreshTokens.rotate(rawRefresh, ip, userAgent);
    RefreshTokens.Session s = next.session();
    if (s.platform()) {
      // OTP 필수화 이전에 만든 콘솔 로그인도 등록하지 않았으면 끊는다
      if (mfa.operatorSetupMissing(s.userId())) {
        refreshTokens.revokeByRaw(next.rawToken());
        throw new BusinessException(ErrorCode.UNAUTHENTICATED, "2단계 인증(OTP)을 등록해야 합니다. 다시 로그인하세요.");
      }
      String role =
          db.jdbc()
              .sql("select role from platform_operator where user_id = ? and status = 'ACTIVE'")
              .param(s.userId())
              .query(String.class)
              .optional()
              .orElseThrow(
                  () ->
                      new BusinessException(
                          ErrorCode.UNAUTHENTICATED, "운영 콘솔 권한이 없어졌습니다. 다시 로그인하세요."));
      return new SessionTokens(tokens.platformAccess(s.userId(), role), next);
    }
    Map<String, Object> member =
        db
            .jdbc()
            .sql(
                """
                select r.code, r.data_scope from tenant_member m join tenant_role r on r.id = m.role_id join tenant t on t.id = m.tenant_id
                 where m.id = ? and m.status = 'ACTIVE' and t.status <> 'CANCELED'
                """)
            .param(s.memberId())
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(
                () ->
                    new BusinessException(ErrorCode.UNAUTHENTICATED, "학원 소속이 해제되었습니다. 다시 로그인하세요."));
    return new SessionTokens(
        tokens.tenantAccess(
            s.userId(),
            s.tenantId(),
            s.memberId(),
            (String) member.get("code"),
            (String) member.get("data_scope")),
        next);
  }

  void logout(String rawRefresh) {
    refreshTokens.revokeByRaw(rawRefresh);
  }

  // =====================================================================
  // 비밀번호 변경 (로그인한 본인) — 현재 비밀번호 확인, 다른 기기의 로그인은 끊는다
  // =====================================================================
  void changePassword(CurrentUser user, AuthDtos.PasswordChange request, String rawRefresh) {
    String hash =
        db.jdbc()
            .sql("select password_hash from user_account where id = ?")
            .param(user.userId())
            .query(String.class)
            .optional()
            .orElse(null);
    if (hash == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "비밀번호로 로그인하지 않는 계정입니다 (소셜 로그인 전용).");
    }
    if (!passwordEncoder.matches(request.currentPassword(), hash)) {
      audit.record(
          ActorType.USER,
          user.userId(),
          user.tenantId(),
          "PASSWORD_CHANGE_FAILURE",
          "USER",
          user.userId(),
          Map.of("reason", "WRONG_CURRENT"));
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "현재 비밀번호가 맞지 않습니다.");
    }
    String next = request.newPassword();
    if (!next.matches(".*[A-Za-z].*") || !next.matches(".*\\d.*")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "비밀번호는 영문과 숫자를 모두 포함해야 합니다.");
    }
    if (passwordEncoder.matches(next, hash)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "현재 비밀번호와 다른 비밀번호를 입력하세요.");
    }
    db.jdbc()
        .sql(
            "update user_account set password_hash = ?, failed_login_count = 0, updated_at = now() where id = ?")
        .params(passwordEncoder.encode(next), user.userId())
        .update();
    int revoked = refreshTokens.revokeOthers(user.userId(), rawRefresh);
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "PASSWORD_CHANGED",
        "USER",
        user.userId(),
        Map.of("revokedSessions", revoked));
  }

  // =====================================================================
  // 내 정보 (화면 메뉴 표시용, 서버는 요청마다 권한을 다시 검사)
  // =====================================================================
  AuthDtos.Me me(CurrentUser user) {
    Map<String, Object> u =
        db.jdbc()
            .sql("select name, login_id from user_account where id = ?")
            .param(user.userId())
            .query()
            .singleRow();
    if (user.isOperator()) {
      return new AuthDtos.Me(
          user.userId(),
          (String) u.get("name"),
          (String) u.get("login_id"),
          null,
          null,
          List.of(),
          user.operatorRole());
    }
    UUID tenantId = user.requireTenant();
    Map<String, Object> t =
        db.jdbc()
            .sql(
                """
                select t.name, t.status, t.trial_ends_at, p.code as plan_code, p.id as plan_id
                  from tenant t
                  left join subscription s on s.tenant_id = t.id and s.status <> 'CANCELED'
                  left join plan p on p.id = s.plan_id
                 where t.id = ?
                """)
            .param(tenantId)
            .query()
            .singleRow();
    List<String> features =
        t.get("plan_id") == null
            ? List.of()
            : db.jdbc()
                .sql(
                    "select feature_code from plan_feature where plan_id = ? and enabled order by 1")
                .param(t.get("plan_id"))
                .query(String.class)
                .list();
    Map<String, Object> m =
        db.jdbc()
            .sql(
                "select m.id, m.display_name, r.code, r.data_scope, r.id as role_id from tenant_member m join tenant_role r on r.id = m.role_id where m.id = ?")
            .param(user.memberId())
            .query()
            .singleRow();
    List<String> permissions =
        db.jdbc()
            .sql("select permission_code from tenant_role_permission where role_id = ? order by 1")
            .param(m.get("role_id"))
            .query(String.class)
            .list();
    Timestamp trial = (Timestamp) t.get("trial_ends_at");
    Instant trialEnds = trial == null ? null : trial.toInstant();
    return new AuthDtos.Me(
        user.userId(),
        (String) u.get("name"),
        (String) u.get("login_id"),
        new AuthDtos.MeTenant(
            tenantId,
            (String) t.get("name"),
            (String) t.get("status"),
            (String) t.get("plan_code"),
            trialEnds,
            features),
        new AuthDtos.MeMember(
            (UUID) m.get("id"),
            (String) m.get("display_name"),
            (String) m.get("code"),
            (String) m.get("data_scope")),
        permissions,
        null);
  }
}
