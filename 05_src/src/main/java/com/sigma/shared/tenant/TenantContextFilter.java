package com.sigma.shared.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 인증된 JWT의 {@code tid} 클레임으로 {@link TenantContext}를 바인딩한다. 학원 ID는 토큰에서만 읽고 헤더나 URL 값은 신뢰하지 않는다(API
 * 규약 3장).
 *
 * <p>Spring Security 필터 체인 안, Bearer 토큰 인증 다음에 둔다. {@code tid}가 없는 토큰(학원 선택 전, 운영자)은 테넌트 없이 진행한다.
 */
public class TenantContextFilter extends OncePerRequestFilter {

  public static final String TENANT_CLAIM = "tid";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<UUID> tenantId;
    try {
      tenantId = resolveTenantId();
    } catch (IllegalArgumentException ex) {
      response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
      return;
    }
    if (tenantId.isEmpty()) {
      chain.doFilter(request, response);
      return;
    }
    try {
      TenantContext.call(
          tenantId.get(),
          () -> {
            chain.doFilter(request, response);
            return null;
          });
    } catch (IOException | ServletException | RuntimeException ex) {
      throw ex;
    } catch (Exception ex) {
      throw new ServletException(ex);
    }
  }

  private static Optional<UUID> resolveTenantId() {
    if (!(SecurityContextHolder.getContext().getAuthentication()
        instanceof JwtAuthenticationToken jwt)) {
      return Optional.empty();
    }
    String claim = jwt.getToken().getClaimAsString(TENANT_CLAIM);
    return claim == null ? Optional.empty() : Optional.of(UUID.fromString(claim));
  }
}
