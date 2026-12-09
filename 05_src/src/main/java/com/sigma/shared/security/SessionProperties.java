package com.sigma.shared.security;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 로그인 세션 설정 (NFR-SEC-008).
 *
 * @param accessTokenTtl Access 토큰 유효 시간
 * @param refreshTokenTtl Refresh 토큰 유효 시간
 * @param loginTokenTtl 로그인 후 학원 선택까지의 임시 토큰 유효 시간
 * @param cookieSecure Refresh 쿠키 Secure 속성. HTTPS 운영 환경은 반드시 true (로컬 http 개발만 false)
 */
@ConfigurationProperties("sigma.security.session")
public record SessionProperties(
    @DefaultValue("15m") Duration accessTokenTtl,
    @DefaultValue("14d") Duration refreshTokenTtl,
    @DefaultValue("5m") Duration loginTokenTtl,
    @DefaultValue("true") boolean cookieSecure) {}
