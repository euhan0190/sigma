package com.sigma.shared.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/**
 * JWT 발급 (API 규약 3장).
 *
 * <ul>
 *   <li>login: 로그인 직후 학원 선택용 임시 토큰. 학원 API를 호출할 수 없다
 *   <li>access(학원): {@code tid}(학원), {@code mid}(소속), {@code role}, {@code scope}(데이터 범위)
 *   <li>access(운영자): {@code op}(운영자 역할), 학원 정보 없음
 * </ul>
 *
 * 권한 코드는 토큰에 넣지 않는다. 원장이 권한을 바꾸면 바로 반영되도록 서버가 조회한다.
 */
@Component
public class TokenIssuer {

  public static final String ISSUER = "sigma";
  public static final String CLAIM_TYPE = "typ";
  public static final String CLAIM_TENANT = "tid";
  public static final String CLAIM_MEMBER = "mid";
  public static final String CLAIM_ROLE = "role";
  public static final String CLAIM_SCOPE = "scope";
  public static final String CLAIM_OPERATOR = "op";
  public static final String TYPE_LOGIN = "login";
  public static final String TYPE_ACCESS = "access";
  public static final String CLAIM_MFA = "mfa";
  public static final String MFA_PENDING = "pending";

  private final JwtEncoder encoder;
  private final SessionProperties session;

  public TokenIssuer(JwtProperties jwt, SessionProperties session) {
    this.encoder =
        new NimbusJwtEncoder(
            new ImmutableSecret<>(new SecretKeySpec(jwt.secretBytes(), "HmacSHA256")));
    this.session = session;
  }

  public record IssuedToken(String value, long expiresInSeconds) {}

  public IssuedToken loginToken(UUID userId) {
    return loginToken(userId, false);
  }

  /**
   * @param mfaPending 2단계 인증(OTP)을 아직 통과하지 않음. 이 토큰으로는 학원·운영 콘솔 세션을 만들 수 없다
   */
  public IssuedToken loginToken(UUID userId, boolean mfaPending) {
    var claims = base(userId, session.loginTokenTtl().toSeconds()).claim(CLAIM_TYPE, TYPE_LOGIN);
    if (mfaPending) {
      claims.claim(CLAIM_MFA, MFA_PENDING);
    }
    return encode(claims, session.loginTokenTtl().toSeconds());
  }

  /** 로그인 토큰이 OTP 확인 전인지 */
  public static boolean isMfaPending(org.springframework.security.oauth2.jwt.Jwt jwt) {
    return MFA_PENDING.equals(jwt.getClaimAsString(CLAIM_MFA));
  }

  public IssuedToken tenantAccess(
      UUID userId, UUID tenantId, UUID memberId, String roleCode, String dataScope) {
    long ttl = session.accessTokenTtl().toSeconds();
    return encode(
        base(userId, ttl)
            .claim(CLAIM_TYPE, TYPE_ACCESS)
            .claim(CLAIM_TENANT, tenantId.toString())
            .claim(CLAIM_MEMBER, memberId.toString())
            .claim(CLAIM_ROLE, roleCode)
            .claim(CLAIM_SCOPE, dataScope),
        ttl);
  }

  public IssuedToken platformAccess(UUID userId, String operatorRole) {
    long ttl = session.accessTokenTtl().toSeconds();
    return encode(
        base(userId, ttl).claim(CLAIM_TYPE, TYPE_ACCESS).claim(CLAIM_OPERATOR, operatorRole), ttl);
  }

  private static JwtClaimsSet.Builder base(UUID userId, long ttlSeconds) {
    Instant now = Instant.now();
    return JwtClaimsSet.builder()
        .issuer(ISSUER)
        .subject(userId.toString())
        .issuedAt(now)
        .expiresAt(now.plusSeconds(ttlSeconds))
        .id(UUID.randomUUID().toString());
  }

  private IssuedToken encode(JwtClaimsSet.Builder claims, long ttl) {
    var header = JwsHeader.with(MacAlgorithm.HS256).build();
    return new IssuedToken(
        encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue(), ttl);
  }
}
