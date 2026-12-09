package com.sigma.shared.security;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.tenant.TenantContextFilter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

/**
 * API 보안 설정.
 *
 * <ul>
 *   <li>Bearer JWT(HS256) 무상태 인증. 토큰 종류·클레임으로 권한(ROLE_*)을 정한다
 *   <li>Refresh 토큰은 HttpOnly·SameSite=Strict 쿠키이고 경로가 /api/v1/auth 로 한정되어 CSRF 위험이 낮아 CSRF 토큰을 쓰지
 *       않는다
 *   <li>화면(정적 파일)은 같은 서버에서 제공하며 CSP 등 보안 헤더를 붙인다
 *   <li>필터 단계의 401·403도 RFC 9457 형식으로 응답한다
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
class SecurityConfig {

  static final String ROLE_LOGIN = "LOGIN";
  static final String ROLE_MEMBER = "MEMBER";
  static final String ROLE_OPERATOR = "OPERATOR";

  private static final String[] STATIC = {
    "/",
    "/index.html",
    "/assets/**",
    "/favicon.svg",
    "/error",
    // 출결 등록 앱(PWA): 설치 정보·서비스 워커·아이콘
    "/checkin.manifest.json",
    "/sw.js",
    "/icons/**",
    // 메인 홈페이지(소개·요금·고객지원), 학원관리 앱(/app/), 사용자 문서, 홈페이지 이미지
    "/*.html",
    "/features/**",
    "/site/**",
    "/docs",
    "/docs/**",
    "/app",
    "/app/**"
  };
  private static final String[] PUBLIC_API = {
    "/actuator/health/**",
    "/api/v1/public/**",
    "/api/v1/auth/login",
    "/api/v1/auth/token/refresh",
    "/api/v1/auth/logout",
    // 간편 로그인: 제공자 이동·콜백, 콜백 결과 확인·계정 연결 (암호화 쿠키로 확인한다)
    "/api/v1/auth/oauth2/**",
    "/api/v1/auth/social/**",
    "/api/v1/webhooks/**",
    // Sigma 문자 앱(학원 휴대폰): 기기 토큰으로 따로 인증한다
    "/api/v1/sms-device/**"
  };

  /**
   * 화면은 Pretendard 글꼴만 외부(jsDelivr)에서 받는다. Naive UI가 인라인 스타일을 쓰므로 style-src에 'unsafe-inline'이 필요하다.
   */
  private static final String CSP =
      "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; "
          + "font-src 'self' data: https://cdn.jsdelivr.net; img-src 'self' data: blob:; connect-src 'self'; "
          + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'";

  @Bean
  SecurityFilterChain apiSecurity(HttpSecurity http, PlatformDb platformDb) throws Exception {
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(
            headers ->
                headers
                    .contentSecurityPolicy(csp -> csp.policyDirectives(CSP))
                    .referrerPolicy(
                        ref ->
                            ref.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy
                                    .STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                    .httpStrictTransportSecurity(
                        hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000)))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.GET, STATIC)
                    .permitAll()
                    .requestMatchers(PUBLIC_API)
                    .permitAll()
                    .requestMatchers("/api/v1/auth/tenant-session", "/api/v1/auth/mfa/**")
                    .hasAnyRole(ROLE_LOGIN, ROLE_MEMBER, ROLE_OPERATOR)
                    .requestMatchers("/api/v1/auth/**")
                    .hasAnyRole(ROLE_MEMBER, ROLE_OPERATOR)
                    .requestMatchers("/api/v1/platform/integrations/**")
                    .hasRole("OP_SUPER_ADMIN")
                    .requestMatchers("/api/v1/platform/**")
                    .hasRole(ROLE_OPERATOR)
                    .requestMatchers("/api/v1/academy/**", "/api/v1/portal/**")
                    .hasRole(ROLE_MEMBER)
                    .anyRequest()
                    .denyAll())
        .oauth2ResourceServer(
            oauth2 ->
                oauth2
                    .jwt(jwt -> jwt.jwtAuthenticationConverter(new TokenAuthorities()))
                    .authenticationEntryPoint(
                        (request, response, ex) ->
                            ProblemResponses.write(
                                request,
                                response,
                                isExpired(ex) ? ErrorCode.TOKEN_EXPIRED : ErrorCode.UNAUTHENTICATED,
                                null))
                    .accessDeniedHandler(
                        (request, response, ex) ->
                            ProblemResponses.write(
                                request, response, ErrorCode.PERMISSION_DENIED, null)))
        .exceptionHandling(
            ex ->
                ex.authenticationEntryPoint(
                        (request, response, e) ->
                            ProblemResponses.write(
                                request, response, ErrorCode.UNAUTHENTICATED, null))
                    .accessDeniedHandler(
                        (request, response, e) ->
                            ProblemResponses.write(
                                request, response, ErrorCode.PERMISSION_DENIED, null)))
        .addFilterAfter(new TenantContextFilter(), BearerTokenAuthenticationFilter.class)
        .addFilterAfter(new IdempotencyFilter(platformDb), TenantContextFilter.class);
    return http.build();
  }

  private static boolean isExpired(Exception ex) {
    return ex instanceof InvalidBearerTokenException
        && ex.getMessage() != null
        && ex.getMessage().contains("expired");
  }

  @Bean
  JwtDecoder jwtDecoder(JwtProperties properties) {
    var key = new SecretKeySpec(properties.secretBytes(), "HmacSHA256");
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(TokenIssuer.ISSUER));
    return decoder;
  }

  /** 비밀번호 해시: 기본 bcrypt, 저장 형식에 알고리즘 접두어가 붙어 나중에 교체할 수 있다 (NFR-SEC-002). */
  @Bean
  PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }

  /** 토큰 종류와 클레임으로 권한을 정한다. login 토큰은 학원·운영 API를 쓸 수 없다. */
  static final class TokenAuthorities implements Converter<Jwt, AbstractAuthenticationToken> {
    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
      Collection<GrantedAuthority> authorities = new ArrayList<>();
      String type = jwt.getClaimAsString(TokenIssuer.CLAIM_TYPE);
      if (TokenIssuer.TYPE_LOGIN.equals(type)) {
        authorities.add(new SimpleGrantedAuthority("ROLE_" + ROLE_LOGIN));
      } else if (TokenIssuer.TYPE_ACCESS.equals(type)) {
        String operator = jwt.getClaimAsString(TokenIssuer.CLAIM_OPERATOR);
        if (operator != null) {
          authorities.addAll(
              List.of(
                  new SimpleGrantedAuthority("ROLE_" + ROLE_OPERATOR),
                  new SimpleGrantedAuthority("ROLE_OP_" + operator)));
        } else if (jwt.getClaimAsString(TokenIssuer.CLAIM_TENANT) != null) {
          authorities.add(new SimpleGrantedAuthority("ROLE_" + ROLE_MEMBER));
        }
      }
      return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }
  }
}
