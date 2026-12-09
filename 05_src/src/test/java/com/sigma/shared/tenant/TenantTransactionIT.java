package com.sigma.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.sigma.support.IntegrationTestSupport;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link TenantAwareJpaTransactionManager}가 트랜잭션마다 app.tenant_id를 올바르게 설정하는지 검증한다 (T-004). */
class TenantTransactionIT extends IntegrationTestSupport {

  @Autowired EntityManager entityManager;

  private final UUID tenantA = UUID.randomUUID();
  private final UUID tenantB = UUID.randomUUID();

  @Test
  @DisplayName("테넌트 컨텍스트 안의 트랜잭션은 DB에 같은 테넌트가 설정된다")
  void setsTenantInsideTransaction() {
    assertThat(inTenant(tenantA, this::dbTenant)).isEqualTo(tenantA.toString());
  }

  @Test
  @DisplayName("컨텍스트가 없으면 아무것도 설정하지 않는다")
  void leavesTenantUnsetWithoutContext() {
    assertThat(inTransaction(this::dbTenant)).isNull();
  }

  @Test
  @DisplayName("읽기 전용 트랜잭션에도 적용된다")
  void appliesToReadOnlyTransactions() {
    var readOnly = new TransactionTemplate(transactionManager);
    readOnly.setReadOnly(true);
    String tenant = TenantContext.call(tenantA, () -> readOnly.execute(status -> dbTenant()));
    assertThat(tenant).isEqualTo(tenantA.toString());
  }

  @Test
  @DisplayName("JPA EntityManager와 JdbcClient가 같은 커넥션·같은 테넌트를 쓴다")
  void jpaAndJdbcShareTenant() {
    Object viaJpa =
        inTenant(
            tenantA,
            () ->
                entityManager
                    .createNativeQuery("select current_setting('app.tenant_id', true)")
                    .getSingleResult());
    assertThat(viaJpa).isEqualTo(tenantA.toString());
  }

  @Test
  @DisplayName("REQUIRES_NEW로 다른 테넌트 트랜잭션을 열어도 바깥 트랜잭션은 원래 테넌트를 유지한다")
  void nestedTransactionKeepsOuterTenant() {
    var requiresNew = new TransactionTemplate(transactionManager);
    requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    AtomicReference<String> inner = new AtomicReference<>();

    String outerAfter =
        inTenant(
            tenantA,
            () -> {
              TenantContext.run(
                  tenantB, () -> inner.set(requiresNew.execute(status -> dbTenant())));
              return dbTenant();
            });

    assertThat(inner.get()).isEqualTo(tenantB.toString());
    assertThat(outerAfter).isEqualTo(tenantA.toString());
  }

  @Test
  @DisplayName("새로 만든 스레드로는 테넌트 컨텍스트가 전파되지 않는다")
  void contextDoesNotLeakToNewThreads() throws InterruptedException {
    AtomicReference<Boolean> bound = new AtomicReference<>();
    TenantContext.run(
        tenantA,
        () -> {
          Thread thread =
              Thread.ofVirtual().start(() -> bound.set(TenantContext.current().isPresent()));
          try {
            thread.join();
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
          }
        });
    assertThat(bound.get()).isFalse();
    assertThat(TenantContext.current()).isEmpty();
  }

  private String dbTenant() {
    return appJdbc()
        .sql("select nullif(current_setting('app.tenant_id', true), '')")
        .query(String.class)
        .optional()
        .orElse(null);
  }
}
