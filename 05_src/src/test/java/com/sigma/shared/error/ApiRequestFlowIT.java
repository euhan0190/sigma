package com.sigma.shared.error;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sigma.shared.security.JwtProperties;
import com.sigma.support.IntegrationTestSupport;
import com.sigma.support.TestData.Academy;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * HTTP 요청 → JWT 인증 → 테넌트 컨텍스트 → DB 경로와 오류 응답 형식(RFC 9457)을 검증한다 (T-004, T-007).
 *
 * <p>엔드포인트는 테스트 전용 {@code ProbeController}를 쓴다.
 */
class ApiRequestFlowIT extends IntegrationTestSupport {

  private static final String PROBE = "/api/v1/academy/_probe";

  @Autowired WebApplicationContext context;
  @Autowired JwtProperties jwtProperties;

  private MockMvc mvc;
  private Academy academy;

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    academy = testData().academy("요청흐름 학원");
  }

  @Test
  @DisplayName("토큰이 없으면 401")
  void rejectsMissingToken() throws Exception {
    mvc.perform(get(PROBE + "/tenant")).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("서명이 다른 토큰은 401")
  void rejectsForgedToken() throws Exception {
    byte[] otherKey = Base64.getDecoder().decode("KTyKjRnBA+yN/HLVA+mTMbXt5C6fldy+SzPscjLkB4c=");
    mvc.perform(
            get(PROBE + "/tenant").header("Authorization", bearer(otherKey, academy.tenantId())))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("토큰의 tid가 요청 컨텍스트와 DB 트랜잭션까지 전달된다")
  void propagatesTenantFromTokenToDatabase() throws Exception {
    String tenant = academy.tenantId().toString();
    mvc.perform(get(PROBE + "/tenant").header("Authorization", token(academy.tenantId())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.contextTenant").value(tenant))
        .andExpect(jsonPath("$.dbTenant").value(tenant));
  }

  @Test
  @DisplayName("학원(tid)이 없는 토큰으로는 학원 API를 쓸 수 없다 (403, Problem Details)")
  void tokenWithoutTenantIsForbidden() throws Exception {
    mvc.perform(get(PROBE + "/tenant").header("Authorization", token(null)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
  }

  @Test
  @DisplayName("업무 오류는 ErrorCode의 상태·코드로 Problem Details 응답")
  void businessErrorAsProblemDetail() throws Exception {
    mvc.perform(get(PROBE + "/business-error").header("Authorization", token(academy.tenantId())))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("STUDENT_LIMIT_EXCEEDED"))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.title").value("학생 수 한도를 초과했습니다"))
        .andExpect(jsonPath("$.detail").value("현재 요금제(Basic)의 재원생 한도 50명을 초과합니다."))
        .andExpect(
            jsonPath("$.type").value("https://docs.sigma.example/errors/student-limit-exceeded"))
        .andExpect(jsonPath("$.instance").value(PROBE + "/business-error"));
  }

  @Test
  @DisplayName("입력값 검증 실패는 400 VALIDATION_FAILED와 필드별 사유")
  void validationErrorListsFields() throws Exception {
    mvc.perform(
            post(PROBE + "/validation")
                .header("Authorization", token(academy.tenantId()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors[0].field").value("name"))
        .andExpect(jsonPath("$.errors[0].message").value("이름은 필수입니다"));
  }

  @Test
  @DisplayName("DB 유니크 위반은 409로 바꾸고 DB 메시지를 노출하지 않는다")
  void duplicateKeyBecomesConflict() throws Exception {
    mvc.perform(
            post(PROBE + "/duplicate-student")
                .param("branchId", academy.branchId().toString())
                .header("Authorization", token(academy.tenantId())))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.detail").value("이미 사용 중인 학생 번호입니다"))
        .andExpect(content().string(not(containsString("duplicate key"))))
        .andExpect(content().string(not(containsString("student_tenant_id_student_no_key"))));
  }

  @Test
  @DisplayName("예상하지 못한 오류는 500 INTERNAL_ERROR, 내부 메시지는 숨긴다")
  void unexpectedErrorHidesDetails() throws Exception {
    mvc.perform(get(PROBE + "/crash").header("Authorization", token(academy.tenantId())))
        .andExpect(status().isInternalServerError())
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(content().string(not(containsString("내부 비밀 정보"))));
  }

  @Test
  @DisplayName("지원하지 않는 메서드 같은 MVC 기본 오류에도 code가 붙는다")
  void frameworkErrorsGetCode() throws Exception {
    mvc.perform(post(PROBE + "/tenant").header("Authorization", token(academy.tenantId())))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.code").value("HTTP_405"));
  }

  private String token(UUID tenantId) {
    return bearer(jwtProperties.secretBytes(), tenantId);
  }

  private static String bearer(byte[] secret, UUID tenantId) {
    var encoder =
        new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(secret, "HmacSHA256")));
    Instant now = Instant.now();
    var claims =
        JwtClaimsSet.builder()
            .issuer("sigma")
            .claim("typ", "access")
            .subject(UUID.randomUUID().toString())
            .issuedAt(now)
            .expiresAt(now.plusSeconds(300));
    if (tenantId != null) {
      claims
          .claim("tid", tenantId.toString())
          .claim("mid", UUID.randomUUID().toString())
          .claim("role", "OWNER");
    }
    var header = JwsHeader.with(MacAlgorithm.HS256).build();
    return "Bearer "
        + encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
  }
}
