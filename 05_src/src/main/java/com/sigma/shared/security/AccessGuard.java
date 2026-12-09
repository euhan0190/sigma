package com.sigma.shared.security;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 학원 API 권한 판정 (01_permission-codes.md 1장).
 *
 * <ol>
 *   <li>학원 상태: 정지(SUSPENDED)면 조회만, 해지(CANCELED)면 거부
 *   <li>요금제 기능: 기능 코드가 꺼져 있으면 거부
 *   <li>역할 권한: 역할에 권한 코드가 있어야 함 (원장이 바꾸면 최대 60초 안에 반영)
 * </ol>
 *
 * 데이터 범위(전체/지점/담당 반/본인)는 각 조회 쿼리에서 적용한다.
 */
@Component
public class AccessGuard {

  private static final Duration CACHE_TTL = Duration.ofSeconds(60);

  private record Cached(
      Set<String> permissions, String tenantStatus, Set<String> features, Instant at) {}

  private final PlatformDb db;
  private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

  AccessGuard(PlatformDb db) {
    this.db = db;
  }

  /** 조회 권한 */
  public CurrentUser read(Permission permission) {
    return check(permission, false, null);
  }

  /** 등록·수정·발송 권한 (정지된 학원은 불가) */
  public CurrentUser write(Permission permission) {
    return check(permission, true, null);
  }

  public CurrentUser write(Permission permission, String feature) {
    return check(permission, true, feature);
  }

  public void evict(UUID memberId) {
    cache.remove(memberId);
  }

  private CurrentUser check(Permission permission, boolean write, String feature) {
    CurrentUser user = CurrentUser.require();
    user.requireTenant();
    Cached c =
        cache.compute(
            user.memberId(),
            (id, old) ->
                old != null && old.at().plus(CACHE_TTL).isAfter(Instant.now()) ? old : load(user));
    if ("CANCELED".equals(c.tenantStatus())) {
      throw new BusinessException(ErrorCode.TENANT_SUSPENDED, "해지된 학원입니다.");
    }
    if (write && "SUSPENDED".equals(c.tenantStatus())) {
      throw new BusinessException(
          ErrorCode.TENANT_SUSPENDED, "구독이 정지되어 조회만 할 수 있습니다. 결제 정보를 확인하세요.");
    }
    if (feature != null && !c.features().contains(feature)) {
      throw new BusinessException(ErrorCode.FEATURE_NOT_IN_PLAN);
    }
    if (!c.permissions().contains(permission.name())) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED);
    }
    return user;
  }

  /** 트랜잭션 밖(AI 호출 등)에서도 불리므로 결과를 list()로 다 읽어 연결을 바로 돌려준다 (stream()은 닫지 않으면 연결이 샌다) */
  private Cached load(CurrentUser user) {
    Set<String> permissions =
        db
            .jdbc()
            .sql(
                """
                select p.permission_code from tenant_member m
                  join tenant_role_permission p on p.role_id = m.role_id
                 where m.id = ? and m.tenant_id = ? and m.status = 'ACTIVE'
                """)
            .params(user.memberId(), user.tenantId())
            .query(String.class)
            .list()
            .stream()
            .collect(Collectors.toUnmodifiableSet());
    String status =
        db.jdbc()
            .sql("select status from tenant where id = ?")
            .param(user.tenantId())
            .query(String.class)
            .optional()
            .orElse("CANCELED");
    Set<String> features =
        db
            .jdbc()
            .sql(
                """
                select f.feature_code from subscription s join plan_feature f on f.plan_id = s.plan_id
                 where s.tenant_id = ? and s.status <> 'CANCELED' and f.enabled
                """)
            .param(user.tenantId())
            .query(String.class)
            .list()
            .stream()
            .collect(Collectors.toUnmodifiableSet());
    return new Cached(permissions, status, features, Instant.now());
  }

  /** 요금제 한도 (STUDENT_LIMIT 등). null = 무제한 */
  public Integer limit(UUID tenantId, String feature) {
    return db.jdbc()
        .sql(
            "select f.limit_value from subscription s join plan_feature f on f.plan_id = s.plan_id where s.tenant_id = ? and s.status <> 'CANCELED' and f.feature_code = ?")
        .params(tenantId, feature)
        .query(Integer.class)
        .optional()
        .orElse(null);
  }
}
