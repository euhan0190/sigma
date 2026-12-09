package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.SessionProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Refresh 토큰 (NFR-SEC-008): 불투명 랜덤 값, DB에는 SHA-256 해시만, 사용할 때마다 새로 발급(회전). 이미 사용(폐기)된 토큰이 다시 오면 탈취로
 * 보고 같은 로그인 묶음 전체를 폐기한다.
 */
@Component
class RefreshTokens {

  record Session(UUID userId, UUID tenantId, UUID memberId, boolean platform) {}

  record Issued(String rawToken, Session session) {}

  private final PlatformDb db;
  private final SessionProperties properties;
  private final AuditLogger audit;
  private final SecureRandom random = new SecureRandom();

  RefreshTokens(PlatformDb db, SessionProperties properties, AuditLogger audit) {
    this.db = db;
    this.properties = properties;
    this.audit = audit;
  }

  Issued issue(Session session, UUID familyId, String ip, String userAgent) {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.jdbc()
        .sql(
            """
            insert into refresh_token (user_id, family_id, token_hash, session_tenant_id, session_member_id, platform,
                                       expires_at, ip_address, user_agent)
            values (?, ?, ?, ?, ?, ?, ?, ?::inet, ?)
            """)
        .params(
            session.userId(),
            familyId == null ? UUID.randomUUID() : familyId,
            sha256(raw),
            session.tenantId(),
            session.memberId(),
            session.platform(),
            OffsetDateTime.now(ZoneOffset.UTC).plus(properties.refreshTokenTtl()),
            ip,
            userAgent == null ? null : userAgent.substring(0, Math.min(300, userAgent.length())))
        .update();
    return new Issued(raw, session);
  }

  /** 재사용 탐지 결과 (트랜잭션 밖에서 묶음 폐기를 확정하기 위해 값으로 돌려준다) */
  private record Reuse(UUID familyId, UUID userId, UUID tenantId) {}

  /** 토큰을 확인하고 폐기한 뒤 같은 묶음으로 새 토큰을 발급한다. */
  Issued rotate(String raw, String ip, String userAgent) {
    if (raw == null || raw.isBlank()) {
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "로그인이 필요합니다.");
    }
    Object outcome =
        db.transaction()
            .execute(
                status -> {
                  Map<String, Object> row =
                      db
                          .jdbc()
                          .sql(
                              """
                              select id, user_id, family_id, session_tenant_id, session_member_id, platform,
                                     expires_at < now() as expired, revoked_at is not null as revoked
                                from refresh_token where token_hash = ? for update
                              """)
                          .param(sha256(raw))
                          .query()
                          .listOfRows()
                          .stream()
                          .findFirst()
                          .orElse(null);
                  if (row == null || (Boolean) row.get("expired")) {
                    return null;
                  }
                  UUID familyId = (UUID) row.get("family_id");
                  UUID userId = (UUID) row.get("user_id");
                  if ((Boolean) row.get("revoked")) {
                    return new Reuse(familyId, userId, (UUID) row.get("session_tenant_id"));
                  }
                  Session session =
                      new Session(
                          userId,
                          (UUID) row.get("session_tenant_id"),
                          (UUID) row.get("session_member_id"),
                          (Boolean) row.get("platform"));
                  Issued next = issue(session, familyId, ip, userAgent);
                  db.jdbc()
                      .sql(
                          "update refresh_token set revoked_at = now(), replaced_by = (select id from refresh_token where token_hash = ?) where id = ?")
                      .params(sha256(next.rawToken()), row.get("id"))
                      .update();
                  return next;
                });
    if (outcome instanceof Issued issued) {
      return issued;
    }
    if (outcome instanceof Reuse reuse) {
      // 이미 쓴 토큰이 다시 왔다 = 탈취 가능성. 같은 로그인의 토큰을 모두 폐기한다(커밋 후 오류 응답)
      revokeFamily(reuse.familyId());
      audit.record(
          AuditLogger.ActorType.USER,
          reuse.userId(),
          reuse.tenantId(),
          "REFRESH_TOKEN_REUSE",
          "USER",
          reuse.userId(),
          Map.of("familyId", reuse.familyId().toString()));
      throw new BusinessException(ErrorCode.UNAUTHENTICATED, "보안을 위해 로그아웃되었습니다. 다시 로그인하세요.");
    }
    throw new BusinessException(ErrorCode.UNAUTHENTICATED, "로그인이 만료되었습니다. 다시 로그인하세요.");
  }

  void revokeByRaw(String raw) {
    if (raw == null || raw.isBlank()) {
      return;
    }
    db.jdbc()
        .sql("select family_id from refresh_token where token_hash = ?")
        .param(sha256(raw))
        .query(UUID.class)
        .optional()
        .ifPresent(this::revokeFamily);
  }

  /**
   * 이 사용자의 다른 로그인(다른 기기·브라우저)을 모두 끊는다. 지금 쓰는 로그인(raw가 속한 묶음)은 남긴다.
   *
   * @return 끊은 토큰 수
   */
  int revokeOthers(UUID userId, String raw) {
    return db.jdbc()
        .sql(
            """
            update refresh_token set revoked_at = now()
             where user_id = ? and revoked_at is null
               and family_id is distinct from (select family_id from refresh_token where token_hash = ?)
            """)
        .params(userId, raw == null ? "" : sha256(raw))
        .update();
  }

  private void revokeFamily(UUID familyId) {
    db.jdbc()
        .sql(
            "update refresh_token set revoked_at = coalesce(revoked_at, now()) where family_id = ?")
        .param(familyId)
        .update();
  }

  static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
