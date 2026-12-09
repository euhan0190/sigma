package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.SessionProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 간편 로그인 (FR-CM-003, 03_contracts/03_api-catalog.md 1장).
 *
 * <ol>
 *   <li>GET /auth/oauth2/{provider}: state를 쿠키에 두고 제공자 동의 화면으로 보낸다. 공개 주소(sigma.public-base-url)와
 *       다른 주소로 들어오면 공개 주소로 먼저 옮긴다(콜백 주소·쿠키가 한 곳이어야 하므로)
 *   <li>GET /auth/oauth2/{provider}/callback: state 확인 → 제공자 사용자 정보 → 결과를 암호화 쿠키에 담아 로그인
 *       화면(/app/#/login?social=..)으로 돌려보낸다
 *   <li>POST /auth/social/complete: 연결된 계정이면 로그인 응답(학원 선택), 처음 쓰는 계정이면 연결이 필요하다고 알린다
 *   <li>POST /auth/social/link: 기존 아이디·비밀번호를 확인해 연결하고 로그인한다
 * </ol>
 *
 * <p>플랫폼 운영자는 간편 로그인을 쓸 수 없다. 쿠키는 HttpOnly·10분, 결과 쿠키는 AES-GCM으로 암호화해 위조할 수 없다.
 */
@RestController
class SocialLoginController {

  private static final Logger log = LoggerFactory.getLogger(SocialLoginController.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String STATE_COOKIE = "sigma_oauth_state";
  private static final String STATE_PATH = "/api/v1/auth/oauth2";
  static final String RESULT_COOKIE = "sigma_social";
  private static final String RESULT_PATH = "/api/v1/auth/social";
  private static final Duration TTL = Duration.ofMinutes(10);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final SocialOAuthClient client;
  private final AuthService auth;
  private final LoginRateLimiter rateLimiter;
  private final SessionProperties session;
  private final String publicBaseUrl;

  SocialLoginController(
      PlatformDb db,
      PiiCipher cipher,
      SocialOAuthClient client,
      AuthService auth,
      LoginRateLimiter rateLimiter,
      SessionProperties session,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.db = db;
    this.cipher = cipher;
    this.client = client;
    this.auth = auth;
    this.rateLimiter = rateLimiter;
    this.session = session;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  private record Setting(String clientId, String clientSecret) {}

  // =====================================================================
  // 1. 시작
  // =====================================================================
  @GetMapping("/api/v1/auth/oauth2/{provider}")
  ResponseEntity<Void> start(@PathVariable String provider, HttpServletRequest http) {
    String p = provider.toUpperCase(Locale.ROOT);
    String publicHost = URI.create(publicBaseUrl).getHost();
    if (publicHost != null && !publicHost.equalsIgnoreCase(http.getServerName())) {
      return redirect(publicBaseUrl + STATE_PATH + "/" + p.toLowerCase(Locale.ROOT), null);
    }
    Setting s;
    try {
      s = setting(p);
    } catch (BusinessException e) {
      return redirect(loginPage(p, e.getMessage()), null);
    }
    String state = random();
    ResponseCookie cookie = cookie(STATE_COOKIE, state, STATE_PATH, TTL);
    return redirect(client.authorizeUrl(p, s.clientId(), callbackUrl(p), state), cookie);
  }

  // =====================================================================
  // 2. 제공자 콜백
  // =====================================================================
  @GetMapping("/api/v1/auth/oauth2/{provider}/callback")
  ResponseEntity<Void> callback(
      @PathVariable String provider,
      @RequestParam(required = false) String code,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String error,
      @CookieValue(name = STATE_COOKIE, required = false) String expected,
      HttpServletRequest http) {
    String p = provider.toUpperCase(Locale.ROOT);
    ResponseCookie clearState = cookie(STATE_COOKIE, "", STATE_PATH, Duration.ZERO);
    if (error != null) {
      return redirect(loginPage(p, AuthService.label(p) + " 로그인을 취소했습니다."), clearState);
    }
    if (code == null
        || state == null
        || expected == null
        || !MessageDigest.isEqual(
            state.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
      return redirect(loginPage(p, "로그인 요청이 만료되었습니다. 다시 시도하세요."), clearState);
    }
    try {
      rateLimiter.check("social:" + AuditLogger.clientIp(http));
      Setting s = setting(p);
      SocialOAuthClient.Profile profile =
          client.profile(p, s.clientId(), s.clientSecret(), callbackUrl(p), code, state);
      UUID userId =
          db.jdbc()
              .sql(
                  """
                  select a.user_id from user_social_account a join user_account u on u.id = a.user_id
                   where a.provider = ? and a.provider_user_id = ? and u.status <> 'WITHDRAWN'
                  """)
              .params(p, profile.id())
              .query(UUID.class)
              .optional()
              .orElse(null);
      ObjectNode payload = JSON.createObjectNode();
      payload.put("provider", p);
      payload.put("id", profile.id());
      payload.put("name", profile.name());
      payload.put("email", profile.email());
      payload.put("userId", userId == null ? null : userId.toString());
      payload.put("exp", Instant.now().plus(TTL).getEpochSecond());
      String sealed =
          Base64.getUrlEncoder()
              .withoutPadding()
              .encodeToString(cipher.encrypt(JSON.writeValueAsString(payload)));
      return ResponseEntity.status(HttpStatus.FOUND)
          .location(URI.create(loginPage(p, null)))
          .header(HttpHeaders.SET_COOKIE, clearState.toString())
          .header(
              HttpHeaders.SET_COOKIE, cookie(RESULT_COOKIE, sealed, RESULT_PATH, TTL).toString())
          .header(HttpHeaders.CACHE_CONTROL, "no-store")
          .build();
    } catch (BusinessException e) {
      return redirect(loginPage(p, e.getMessage()), clearState);
    } catch (RuntimeException e) {
      log.warn("social callback failed", e);
      return redirect(
          loginPage(p, AuthService.label(p) + " 로그인에 실패했습니다. 잠시 후 다시 시도하세요."), clearState);
    }
  }

  // =====================================================================
  // 3. 화면: 결과 확인 · 계정 연결
  // =====================================================================
  @PostMapping("/api/v1/auth/social/complete")
  ResponseEntity<AuthDtos.SocialResult> complete(
      @CookieValue(name = RESULT_COOKIE, required = false) String sealed) {
    JsonNode r = open(sealed);
    String p = r.path("provider").asString("");
    String userId = r.path("userId").asString("");
    if (userId.isBlank()) {
      return ResponseEntity.ok()
          .header(HttpHeaders.CACHE_CONTROL, "no-store")
          .body(
              new AuthDtos.SocialResult(
                  null, true, p.toLowerCase(Locale.ROOT), text(r, "name"), text(r, "email")));
    }
    AuthDtos.LoginResponse login = auth.socialLogin(UUID.fromString(userId), p);
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, clearResult().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new AuthDtos.SocialResult(
                login, false, p.toLowerCase(Locale.ROOT), text(r, "name"), text(r, "email")));
  }

  @PostMapping("/api/v1/auth/social/link")
  ResponseEntity<AuthDtos.LoginResponse> link(
      @Valid @RequestBody AuthDtos.SocialLink request,
      @CookieValue(name = RESULT_COOKIE, required = false) String sealed,
      HttpServletRequest http) {
    rateLimiter.check("login:" + AuditLogger.clientIp(http));
    JsonNode r = open(sealed);
    AuthDtos.LoginResponse login =
        auth.linkSocial(
            request.loginId().strip(),
            request.password(),
            r.path("provider").asString(""),
            r.path("id").asString(""),
            text(r, "email"));
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, clearResult().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(login);
  }

  // =====================================================================
  // 내 정보: 연결 목록 · 해제
  // =====================================================================
  @GetMapping("/api/v1/auth/social-accounts")
  List<AuthDtos.SocialAccount> mine() {
    return auth.socialAccounts(CurrentUser.require().userId());
  }

  @DeleteMapping("/api/v1/auth/social-accounts/{provider}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void unlink(@PathVariable String provider) {
    auth.unlinkSocial(CurrentUser.require().userId(), provider.toUpperCase(Locale.ROOT));
  }

  // =====================================================================
  private Setting setting(String p) {
    if (!client.supports(p)) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "아직 지원하지 않는 간편 로그인입니다.");
    }
    Map<String, Object> row =
        db
            .jdbc()
            .sql(
                """
                select s.enabled, s.client_id, s.client_secret_enc, ps.social_login_enabled
                  from social_login_setting s cross join platform_setting ps
                 where s.provider = ? and ps.id = 1
                """)
            .param(p)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "아직 지원하지 않는 간편 로그인입니다."));
    String clientId = (String) row.get("client_id");
    byte[] secret = (byte[]) row.get("client_secret_enc");
    if (!Boolean.TRUE.equals(row.get("social_login_enabled"))
        || !Boolean.TRUE.equals(row.get("enabled"))
        || clientId == null
        || clientId.isBlank()
        || secret == null) {
      throw new BusinessException(
          ErrorCode.INVALID_STATE, AuthService.label(p) + " 간편 로그인을 지금은 사용할 수 없습니다.");
    }
    return new Setting(clientId, cipher.decrypt(secret));
  }

  private JsonNode open(String sealed) {
    BusinessException expired =
        new BusinessException(ErrorCode.UNAUTHENTICATED, "간편 로그인 시간이 지났습니다. 다시 시도하세요.");
    if (sealed == null || sealed.isBlank()) {
      throw expired;
    }
    JsonNode r;
    try {
      r = JSON.readTree(cipher.decrypt(Base64.getUrlDecoder().decode(sealed)));
    } catch (RuntimeException e) {
      throw expired;
    }
    if (r.path("exp").asLong(0) < Instant.now().getEpochSecond()) {
      throw expired;
    }
    return r;
  }

  private String callbackUrl(String p) {
    return publicBaseUrl + STATE_PATH + "/" + p.toLowerCase(Locale.ROOT) + "/callback";
  }

  /** 로그인 화면으로 돌아갈 주소. error가 있으면 화면이 안내한다 */
  private String loginPage(String p, String error) {
    String url = publicBaseUrl + "/app/#/login?social=" + p.toLowerCase(Locale.ROOT);
    return error == null ? url : url + "&error=" + URLEncoder.encode(error, StandardCharsets.UTF_8);
  }

  private ResponseEntity<Void> redirect(String location, ResponseCookie cookie) {
    ResponseEntity.BodyBuilder b =
        ResponseEntity.status(HttpStatus.FOUND)
            .location(URI.create(location))
            .header(HttpHeaders.CACHE_CONTROL, "no-store");
    if (cookie != null) {
      b.header(HttpHeaders.SET_COOKIE, cookie.toString());
    }
    return b.build();
  }

  /** 제공자에서 돌아오는 이동(다른 사이트 → 이 사이트)에도 쿠키가 실리도록 SameSite=Lax */
  private ResponseCookie cookie(String name, String value, String path, Duration maxAge) {
    return ResponseCookie.from(name, value)
        .httpOnly(true)
        .secure(session.cookieSecure())
        .sameSite("Lax")
        .path(path)
        .maxAge(maxAge)
        .build();
  }

  private ResponseCookie clearResult() {
    return cookie(RESULT_COOKIE, "", RESULT_PATH, Duration.ZERO);
  }

  private static String text(JsonNode r, String field) {
    JsonNode v = r.get(field);
    return v == null || v.isNull() ? null : v.asString("");
  }

  private static String random() {
    byte[] b = new byte[24];
    RANDOM.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }
}
