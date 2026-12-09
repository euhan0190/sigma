package com.sigma.shared.db;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RLS를 우회하는 {@code sigma_platform} 롤의 DB 접근 수단.
 *
 * <p>운영 콘솔, 배치(정기결제·일괄 처리), 로그인 시 소속 학원 조회처럼 여러 학원을 가로지르는 작업에만 쓴다. 학원·포털 API에서 쓰면 테넌트 격리가 무력화되므로 사용
 * 가능한 패키지를 {@code ArchitectureTest}가 제한한다. DataSource를 빈으로 노출하지 않아 다른 곳에서 주입받을 수 없다.
 */
public final class PlatformDb implements AutoCloseable {

  private final HikariDataSource dataSource;
  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;

  PlatformDb(HikariDataSource dataSource) {
    this.dataSource = dataSource;
    this.jdbc = JdbcClient.create(dataSource);
    this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
  }

  public JdbcClient jdbc() {
    return jdbc;
  }

  /** 여러 문장을 한 트랜잭션으로 묶을 때 사용한다. 안에서 {@link #jdbc()}를 호출하면 같은 트랜잭션에 참여한다. */
  public TransactionTemplate transaction() {
    return transaction;
  }

  @Override
  public void close() {
    dataSource.close();
  }
}
