package com.sigma.shared.db;

import com.sigma.shared.tenant.TenantAwareJpaTransactionManager;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * DB 롤 분리(T-005).
 *
 * <ul>
 *   <li>기본 {@link DataSource}(JPA·JdbcClient): {@code sigma_app} — RLS 적용
 *   <li>{@link PlatformDb}: {@code sigma_platform} — RLS 우회, 빈으로 DataSource를 노출하지 않음
 *   <li>Flyway: {@code spring.flyway.*}의 테이블 소유자 계정
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class DataSourceConfig {

  @Bean
  @Primary
  DataSource dataSource(SigmaDataSourceProperties properties) {
    return hikari("sigma-app", properties.url(), properties.app());
  }

  @Bean(destroyMethod = "close")
  PlatformDb platformDb(SigmaDataSourceProperties properties) {
    return new PlatformDb(hikari("sigma-platform", properties.url(), properties.platform()));
  }

  @Bean
  @Primary
  PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
    return new TenantAwareJpaTransactionManager(entityManagerFactory);
  }

  private static HikariDataSource hikari(
      String poolName, String url, SigmaDataSourceProperties.Account account) {
    var dataSource = new HikariDataSource();
    dataSource.setPoolName(poolName);
    dataSource.setJdbcUrl(url);
    dataSource.setUsername(account.username());
    dataSource.setPassword(account.password());
    dataSource.setMaximumPoolSize(account.maximumPoolSize());
    return dataSource;
  }
}
