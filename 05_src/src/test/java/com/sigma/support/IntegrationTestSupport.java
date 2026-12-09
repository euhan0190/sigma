package com.sigma.support;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.tenant.TenantContext;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * PostgreSQL 18 컨테이너를 띄우고 실제 마이그레이션(V1)과 DB 롤로 애플리케이션을 실행하는 통합 테스트 기반.
 *
 * <p>컨테이너는 테스트 JVM에서 한 번만 띄운다. 롤 생성은 로컬 docker compose와 같은 스크립트를 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:18.6")
          .withDatabaseName("sigma")
          .withUsername("sigma_owner")
          .withPassword("sigma_owner")
          .withCopyFileToContainer(
              MountableFile.forHostPath("docker/postgres/init/01-roles.sql"),
              "/docker-entrypoint-initdb.d/01-roles.sql");

  static {
    POSTGRES.start();
  }

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    registry.add("sigma.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.flyway.user", POSTGRES::getUsername);
    registry.add("spring.flyway.password", POSTGRES::getPassword);
  }

  @Autowired protected PlatformDb platformDb;
  @Autowired protected DataSource dataSource;
  @Autowired protected PlatformTransactionManager transactionManager;

  /** sigma_app 롤(RLS 적용)의 JdbcClient. 트랜잭션 안에서 써야 테넌트가 적용된다. */
  protected JdbcClient appJdbc() {
    return JdbcClient.create(dataSource);
  }

  /** 테넌트 컨텍스트를 바인딩하고 sigma_app 트랜잭션 안에서 실행한다. */
  protected <T> T inTenant(UUID tenantId, Supplier<T> work) {
    return TenantContext.call(tenantId, () -> inTransaction(work));
  }

  /** 테넌트 컨텍스트 없이 sigma_app 트랜잭션 안에서 실행한다. */
  protected <T> T inTransaction(Supplier<T> work) {
    return new TransactionTemplate(transactionManager).execute(status -> work.get());
  }

  protected TestData testData() {
    return new TestData(platformDb);
  }
}
