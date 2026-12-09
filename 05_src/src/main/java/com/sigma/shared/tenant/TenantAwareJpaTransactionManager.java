package com.sigma.shared.tenant;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.PreparedStatement;
import java.util.UUID;
import org.hibernate.Session;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트랜잭션을 시작한 직후 현재 테넌트를 PostgreSQL 트랜잭션 로컬 설정 {@code app.tenant_id}로 지정한다. RLS 정책이 이 값으로 행을
 * 거른다(CL-011).
 *
 * <p>트랜잭션 로컬 설정이므로 커밋·롤백과 함께 사라져 커넥션 풀로 새지 않는다. 테넌트 컨텍스트가 없으면 아무것도 설정하지 않으며, 이때 테넌트 테이블은 0건으로
 * 보인다(안전한 기본값). 트랜잭션 밖의 조회도 같은 이유로 0건이 되므로 조회에도 트랜잭션을 건다.
 */
public class TenantAwareJpaTransactionManager extends JpaTransactionManager {

  static final String SET_TENANT_SQL = "select set_config('app.tenant_id', ?, true)";

  public TenantAwareJpaTransactionManager(EntityManagerFactory entityManagerFactory) {
    super(entityManagerFactory);
  }

  @Override
  protected void doBegin(Object transaction, TransactionDefinition definition) {
    super.doBegin(transaction, definition);
    var tenantId = TenantContext.current();
    if (tenantId.isEmpty()) {
      return;
    }
    try {
      applyTenant(tenantId.get());
    } catch (RuntimeException ex) {
      releaseAfterFailedBegin();
      throw new CannotCreateTransactionException("테넌트 컨텍스트를 DB에 설정하지 못했습니다", ex);
    }
  }

  private void applyTenant(UUID tenantId) {
    currentEntityManager()
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try (PreparedStatement statement = connection.prepareStatement(SET_TENANT_SQL)) {
                statement.setString(1, tenantId.toString());
                statement.execute();
              }
            });
  }

  private EntityManager currentEntityManager() {
    var holder =
        (EntityManagerHolder)
            TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
    return holder.getEntityManager();
  }

  private void releaseAfterFailedBegin() {
    var holder =
        (EntityManagerHolder)
            TransactionSynchronizationManager.unbindResourceIfPossible(
                obtainEntityManagerFactory());
    if (getDataSource() != null) {
      TransactionSynchronizationManager.unbindResourceIfPossible(getDataSource());
    }
    if (holder == null) {
      return;
    }
    EntityManager entityManager = holder.getEntityManager();
    try {
      if (entityManager.getTransaction().isActive()) {
        entityManager.getTransaction().rollback();
      }
    } finally {
      EntityManagerFactoryUtils.closeEntityManager(entityManager);
    }
  }
}
