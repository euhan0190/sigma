package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.SessionProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 인증 API (03_contracts/03_api-catalog.md 1장). Refresh 토큰은 HttpOnly 쿠키로만 주고받는다. */
@RestController
@RequestMapping("/api/v1")
class AuthController {

  static final String REFRESH_COOKIE = "sigma_rt";
  private static final String REFRESH_PATH = "/api/v1/auth";

  private final AuthService auth;
  private final VerificationService verification;
  private final LoginRateLimiter rateLimiter;
  private final SessionProperties session;
  private final MfaService mfa;

  AuthController(
      AuthService auth,
      VerificationService verification,
      LoginRateLimiter rateLimiter,
      SessionProperties session,
      MfaService mfa) {
    this.mfa = mfa;
    this.auth = auth;
    this.verification = verification;
    this.rateLimiter = rateLimiter;
    this.session = session;
  }

  @PostMapping("/public/signup/verification")
  @ResponseStatus(HttpStatus.ACCEPTED)
  AuthDtos.VerificationResponse sendVerification(
      @Valid @RequestBody AuthDtos.VerificationRequest request, HttpServletRequest http) {
    rateLimiter.check("verify:" + AuditLogger.clientIp(http));
    return verification.send(request);
  }

  @GetMapping("/public/terms")
  List<AuthDtos.TermsView> terms() {
    return auth.currentTerms();
  }

  @PostMapping("/public/signup")
  ResponseEntity<AuthDtos.TokenResponse> signup(
      @Valid @RequestBody AuthDtos.SignupRequest request, HttpServletRequest http) {
    rateLimiter.check("signup:" + AuditLogger.clientIp(http));
    return withCookie(
        HttpStatus.CREATED,
        auth.signup(request, AuditLogger.clientIp(http), http.getHeader("User-Agent")));
  }

  @PostMapping("/auth/login")
  AuthDtos.LoginResponse login(
      @Valid @RequestBody AuthDtos.LoginRequest request, HttpServletRequest http) {
    rateLimiter.check("login:" + AuditLogger.clientIp(http));
    return auth.login(request.loginId().strip(), request.password());
  }

  @PostMapping("/auth/tenant-session")
  ResponseEntity<AuthDtos.TokenResponse> tenantSession(
      @RequestBody AuthDtos.TenantSessionRequest request, HttpServletRequest http) {
    return withCookie(
        HttpStatus.OK,
        auth.selectSession(
            CurrentUser.require(),
            request,
            AuditLogger.clientIp(http),
            http.getHeader("User-Agent")));
  }

  @PostMapping("/auth/token/refresh")
  ResponseEntity<AuthDtos.TokenResponse> refresh(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
      HttpServletRequest http,
      HttpServletResponse response) {
    try {
      return withCookie(
          HttpStatus.OK,
          auth.refresh(refreshToken, AuditLogger.clientIp(http), http.getHeader("User-Agent")));
    } catch (RuntimeException ex) {
      response.addHeader(HttpHeaders.SET_COOKIE, clearCookie().toString());
      throw ex;
    }
  }

  @PostMapping("/auth/logout")
  ResponseEntity<Void> logout(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
    auth.logout(refreshToken);
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, clearCookie().toString())
        .build();
  }

  /** 로그인한 본인의 비밀번호 변경. 다른 기기의 로그인은 끊기고 지금 로그인은 유지된다. */
  @PostMapping("/auth/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void changePassword(
      @Valid @RequestBody AuthDtos.PasswordChange request,
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
    CurrentUser user = CurrentUser.require();
    rateLimiter.check("password:" + user.userId());
    auth.changePassword(user, request, refreshToken);
  }

  // ---------------------------------------------------------------------
  // 2단계 인증 (FR-CM-004). 로그인 토큰으로도 부를 수 있다: 운영자 첫 로그인 시 등록, OTP 확인
  // ---------------------------------------------------------------------
  @GetMapping("/auth/mfa")
  AuthDtos.MfaStatus mfaStatus() {
    return mfa.status(CurrentUser.require().userId());
  }

  @PostMapping("/auth/mfa/setup")
  AuthDtos.MfaSetup mfaSetup() {
    CurrentUser user = CurrentUser.require();
    rejectPending();
    rateLimiter.check("mfa:" + user.userId());
    return mfa.setup(user.userId());
  }

  @PostMapping("/auth/mfa/enable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void mfaEnable(@Valid @RequestBody AuthDtos.MfaCode request) {
    CurrentUser user = CurrentUser.require();
    rejectPending();
    rateLimiter.check("mfa:" + user.userId());
    mfa.enable(user.userId(), request.code());
  }

  /** 해제는 학원·콘솔에 들어간 뒤(로그인 토큰 불가) 현재 코드로 확인한다 */
  @PostMapping("/auth/mfa/disable")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void mfaDisable(@Valid @RequestBody AuthDtos.MfaCode request) {
    CurrentUser user = CurrentUser.require();
    if (CurrentUser.loginTokenOnly()) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "로그인을 마친 뒤 해제할 수 있습니다.");
    }
    rateLimiter.check("mfa:" + user.userId());
    mfa.disable(user.userId(), request.code());
  }

  /** 로그인 2단계: OTP를 확인하면 학원을 고를 수 있는 로그인 토큰을 새로 준다 */
  @PostMapping("/auth/mfa/verify")
  AuthDtos.MfaVerified mfaVerify(@Valid @RequestBody AuthDtos.MfaCode request) {
    CurrentUser user = CurrentUser.require();
    if (!CurrentUser.loginTokenOnly()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "로그인 단계에서만 사용합니다.");
    }
    rateLimiter.check("mfa:" + user.userId());
    return new AuthDtos.MfaVerified(mfa.verifyLogin(user.userId(), request.code()));
  }

  private static void rejectPending() {
    if (CurrentUser.mfaPending()) {
      throw new BusinessException(ErrorCode.MFA_REQUIRED, "인증 앱의 6자리 코드를 먼저 확인하세요.");
    }
  }

  @GetMapping("/auth/me")
  AuthDtos.Me me() {
    return auth.me(CurrentUser.require());
  }

  private ResponseEntity<AuthDtos.TokenResponse> withCookie(
      HttpStatus status, AuthService.SessionTokens tokens) {
    ResponseCookie cookie =
        ResponseCookie.from(REFRESH_COOKIE, tokens.refresh().rawToken())
            .httpOnly(true)
            .secure(session.cookieSecure())
            .sameSite("Strict")
            .path(REFRESH_PATH)
            .maxAge(session.refreshTokenTtl())
            .build();
    return ResponseEntity.status(status)
        .header(HttpHeaders.SET_COOKIE, cookie.toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new AuthDtos.TokenResponse(
                tokens.access().value(), tokens.access().expiresInSeconds()));
  }

  private ResponseCookie clearCookie() {
    return ResponseCookie.from(REFRESH_COOKIE, "")
        .httpOnly(true)
        .secure(session.cookieSecure())
        .sameSite("Strict")
        .path(REFRESH_PATH)
        .maxAge(0)
        .build();
  }
}
