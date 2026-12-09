package com.sigma.auth;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 간편 로그인 제공자(OAuth 2.0)와의 통신. 카카오·네이버·구글을 지원한다.
 *
 * <p>테스트에서는 이 빈을 바꿔 끼워 외부 서버 없이 콜백 흐름을 확인한다.
 */
@Component
class SocialOAuthClient {

  private static final Logger log = LoggerFactory.getLogger(SocialOAuthClient.class);
  private static final JsonMapper JSON = JsonMapper.shared();

  /** 제공자가 준 사용자 정보. id는 제공자 안에서 바뀌지 않는 식별자 */
  record Profile(String id, String name, String email, String mobile) {}

  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(5))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  boolean supports(String provider) {
    return "KAKAO".equals(provider) || "NAVER".equals(provider) || "GOOGLE".equals(provider);
  }

  /** 동의 화면 주소 */
  String authorizeUrl(String provider, String clientId, String redirectUri, String state) {
    requireSupported(provider);
    if ("KAKAO".equals(provider)) {
      // 동의 항목(닉네임·이메일 등)은 카카오 개발자 콘솔 설정을 따른다 (scope를 보내면 설정 안 된 항목에서 오류가 난다)
      return "https://kauth.kakao.com/oauth/authorize?response_type=code"
          + "&client_id="
          + enc(clientId)
          + "&redirect_uri="
          + enc(redirectUri)
          + "&state="
          + enc(state);
    }
    if ("GOOGLE".equals(provider)) {
      return "https://accounts.google.com/o/oauth2/v2/auth?response_type=code"
          + "&client_id="
          + enc(clientId)
          + "&redirect_uri="
          + enc(redirectUri)
          + "&scope="
          + enc("openid email profile")
          + "&prompt=select_account"
          + "&state="
          + enc(state);
    }
    return "https://nid.naver.com/oauth2.0/authorize?response_type=code"
        + "&client_id="
        + enc(clientId)
        + "&redirect_uri="
        + enc(redirectUri)
        + "&state="
        + enc(state);
  }

  /** 인가 코드 → 접근 토큰 → 사용자 정보 */
  Profile profile(
      String provider,
      String clientId,
      String clientSecret,
      String redirectUri,
      String code,
      String state) {
    requireSupported(provider);
    return switch (provider) {
      case "KAKAO" -> kakao(clientId, clientSecret, redirectUri, code);
      case "GOOGLE" -> google(clientId, clientSecret, redirectUri, code);
      default -> naver(clientId, clientSecret, code, state);
    };
  }

  /** 카카오: 토큰은 POST(form), 사용자 정보는 /v2/user/me. id(회원번호)가 바뀌지 않는 식별자 */
  private Profile kakao(String clientId, String clientSecret, String redirectUri, String code) {
    JsonNode token =
        call(
            HttpRequest.newBuilder(URI.create("https://kauth.kakao.com/oauth/token"))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .timeout(Duration.ofSeconds(10))
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "grant_type=authorization_code"
                            + "&client_id="
                            + enc(clientId)
                            + "&client_secret="
                            + enc(clientSecret)
                            + "&redirect_uri="
                            + enc(redirectUri)
                            + "&code="
                            + enc(code)))
                .build());
    String accessToken = token.path("access_token").asString("");
    if (accessToken.isBlank()) {
      log.warn(
          "kakao token error: {} {} {}",
          token.path("error").asString(""),
          token.path("error_code").asString(""),
          token.path("error_description").asString(""));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "카카오 인증에 실패했습니다. 잠시 후 다시 시도하세요.");
    }
    JsonNode me =
        call(
            HttpRequest.newBuilder(URI.create("https://kapi.kakao.com/v2/user/me"))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build());
    String id = me.path("id").asString("");
    if (id.isBlank()) {
      log.warn(
          "kakao profile error: {} {}", me.path("code").asString(""), me.path("msg").asString(""));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "카카오 회원 정보를 받지 못했습니다. 잠시 후 다시 시도하세요.");
    }
    JsonNode account = me.path("kakao_account");
    String name = account.path("name").asString("");
    if (name.isBlank()) {
      name = account.path("profile").path("nickname").asString("");
    }
    // 유효하고 인증된 이메일만 쓴다
    String email =
        account.path("is_email_valid").asBoolean(false)
                && account.path("is_email_verified").asBoolean(false)
            ? account.path("email").asString("")
            : "";
    return new Profile(
        id,
        blankToNull(name),
        blankToNull(email),
        blankToNull(account.path("phone_number").asString("")));
  }

  private Profile naver(String clientId, String clientSecret, String code, String state) {
    JsonNode token =
        call(
            HttpRequest.newBuilder(
                    URI.create(
                        "https://nid.naver.com/oauth2.0/token?grant_type=authorization_code"
                            + "&client_id="
                            + enc(clientId)
                            + "&client_secret="
                            + enc(clientSecret)
                            + "&code="
                            + enc(code)
                            + "&state="
                            + enc(state)))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build());
    String accessToken = token.path("access_token").asString("");
    if (accessToken.isBlank()) {
      log.warn(
          "naver token error: {} {}",
          token.path("error").asString(""),
          token.path("error_description").asString(""));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "네이버 인증에 실패했습니다. 잠시 후 다시 시도하세요.");
    }
    JsonNode me =
        call(
            HttpRequest.newBuilder(URI.create("https://openapi.naver.com/v1/nid/me"))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build());
    JsonNode r = me.path("response");
    String id = r.path("id").asString("");
    if (!"00".equals(me.path("resultcode").asString("")) || id.isBlank()) {
      log.warn("naver profile error: {}", me.path("message").asString(""));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "네이버 회원 정보를 받지 못했습니다. 잠시 후 다시 시도하세요.");
    }
    return new Profile(
        id,
        blankToNull(r.path("name").asString("")),
        blankToNull(r.path("email").asString("")),
        blankToNull(r.path("mobile").asString("")));
  }

  /** 구글: 토큰은 POST(form), 사용자 정보는 OpenID Connect userinfo. sub가 바뀌지 않는 식별자 */
  private Profile google(String clientId, String clientSecret, String redirectUri, String code) {
    String form =
        "grant_type=authorization_code"
            + "&client_id="
            + enc(clientId)
            + "&client_secret="
            + enc(clientSecret)
            + "&redirect_uri="
            + enc(redirectUri)
            + "&code="
            + enc(code);
    JsonNode token =
        call(
            HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build());
    String accessToken = token.path("access_token").asString("");
    if (accessToken.isBlank()) {
      log.warn(
          "google token error: {} {}",
          token.path("error").asString(""),
          token.path("error_description").asString(""));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "Google 인증에 실패했습니다. 잠시 후 다시 시도하세요.");
    }
    JsonNode me =
        call(
            HttpRequest.newBuilder(URI.create("https://openidconnect.googleapis.com/v1/userinfo"))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build());
    String id = me.path("sub").asString("");
    if (id.isBlank()) {
      log.warn("google profile error: {}", me.path("error").asString(""));
      throw new BusinessException(
          ErrorCode.UNAUTHENTICATED, "Google 회원 정보를 받지 못했습니다. 잠시 후 다시 시도하세요.");
    }
    // 확인되지 않은 이메일은 표시용으로도 쓰지 않는다
    String email = me.path("email_verified").asBoolean(false) ? me.path("email").asString("") : "";
    return new Profile(id, blankToNull(me.path("name").asString("")), blankToNull(email), null);
  }

  private JsonNode call(HttpRequest request) {
    try {
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      return JSON.readTree(response.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unavailable();
    } catch (Exception e) {
      log.warn("social oauth call failed: {}", e.toString());
      throw unavailable();
    }
  }

  private void requireSupported(String provider) {
    if (!supports(provider)) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "아직 지원하지 않는 간편 로그인입니다.");
    }
  }

  private static BusinessException unavailable() {
    return new BusinessException(
        ErrorCode.UNAUTHENTICATED, "간편 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도하세요.");
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
