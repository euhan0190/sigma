package com.sigma.shared.db;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 애플리케이션 DB 접속 정보. 같은 DB에 두 개의 롤로 접속한다.
 *
 * @param url JDBC URL
 * @param app RLS가 적용되는 {@code sigma_app} 계정
 * @param platform RLS를 우회하는 {@code sigma_platform} 계정
 */
@ConfigurationProperties("sigma.datasource")
public record SigmaDataSourceProperties(String url, Account app, Account platform) {

  public record Account(
      String username, String password, @DefaultValue("10") int maximumPoolSize) {}
}
