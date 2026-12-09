package com.sigma.shared.security;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** 현재 요청의 인증 정보 (JWT 클레임). */
public record CurrentUser(
    UUID userId,
    UUID tenantId,
    UUID memberId,
    String roleCode,
    String dataScope,
    String operatorRole) {

  public static CurrentUser require() {
    return find().orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
  }

  public static Optional<CurrentUser> find() {
    if (!(SecurityContextHolder.getContext().getAuthentication()
        instanceof JwtAuthenticationToken auth)) {
      return Optional.empty();
    }
    Jwt jwt = auth.getToken();
    return Optional.of(
        new CurrentUser(
            UUID.fromString(jwt.getSubject()),
            uuid(jwt.getClaimAsString(TokenIssuer.CLAIM_TENANT)),
            uuid(jwt.getClaimAsString(TokenIssuer.CLAIM_MEMBER)),
            jwt.getClaimAsString(TokenIssuer.CLAIM_ROLE),
            jwt.getClaimAsString(TokenIssuer.CLAIM_SCOPE),
            jwt.getClaimAsString(TokenIssuer.CLAIM_OPERATOR)));
  }

  /** 지금 요청의 토큰이 OTP 확인 전 로그인 토큰인지 (FR-CM-004) */
  public static boolean mfaPending() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken auth
        && TokenIssuer.TYPE_LOGIN.equals(auth.getToken().getClaimAsString(TokenIssuer.CLAIM_TYPE))
        && TokenIssuer.isMfaPending(auth.getToken());
  }

  /** 지금 요청의 토큰이 로그인 직후 임시 토큰인지 */
  public static boolean loginTokenOnly() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken auth
        && TokenIssuer.TYPE_LOGIN.equals(auth.getToken().getClaimAsString(TokenIssuer.CLAIM_TYPE));
  }

  public boolean isOperator() {
    return operatorRole != null;
  }

  public UUID requireTenant() {
    if (tenantId == null) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "학원을 선택한 뒤 이용하세요.");
    }
    return tenantId;
  }

  private static UUID uuid(String value) {
    return value == null ? null : UUID.fromString(value);
  }
}
