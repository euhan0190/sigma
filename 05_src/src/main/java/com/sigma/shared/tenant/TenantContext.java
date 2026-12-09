package com.sigma.shared.tenant;

import java.util.Optional;
import java.util.UUID;

/**
 * 현재 요청의 테넌트(학원) ID. {@link ScopedValue}로 보관하므로 바인딩한 범위 밖이나 새로 만든 스레드로는 전파되지 않는다.
 *
 * <p>HTTP 요청은 {@link TenantContextFilter}가 JWT의 {@code tid}로 바인딩하고, 배치·비동기 작업은 {@link #run(UUID,
 * Runnable)} 또는 {@link #call(UUID, ScopedValue.CallableOp)}으로 명시적으로 바인딩한다.
 */
public final class TenantContext {

  private static final ScopedValue<UUID> TENANT_ID = ScopedValue.newInstance();

  private TenantContext() {}

  public static Optional<UUID> current() {
    return TENANT_ID.isBound() ? Optional.of(TENANT_ID.get()) : Optional.empty();
  }

  public static UUID require() {
    return current().orElseThrow(() -> new IllegalStateException("테넌트 컨텍스트가 없습니다"));
  }

  public static void run(UUID tenantId, Runnable action) {
    ScopedValue.where(TENANT_ID, requireNonNull(tenantId)).run(action);
  }

  public static <T, X extends Throwable> T call(UUID tenantId, ScopedValue.CallableOp<T, X> action)
      throws X {
    return ScopedValue.where(TENANT_ID, requireNonNull(tenantId)).call(action);
  }

  private static UUID requireNonNull(UUID tenantId) {
    if (tenantId == null) {
      throw new IllegalArgumentException("tenantId는 null일 수 없습니다");
    }
    return tenantId;
  }
}
