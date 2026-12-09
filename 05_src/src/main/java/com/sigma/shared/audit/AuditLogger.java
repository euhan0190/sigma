package com.sigma.shared.audit;

import com.sigma.shared.db.PlatformDb;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 감사 로그 기록 (FR-PA-024, NFR-SEC-007). 비밀 값·개인정보 원문은 detail에 넣지 않는다.
 *
 * <p>업무 트랜잭션이 롤백돼도 보안 사건(로그인 실패 등)은 남아야 하므로 별도 커넥션(플랫폼 롤, 자동 커밋)으로 기록한다.
 */
@Component
public class AuditLogger {

  private static final Logger log = LoggerFactory.getLogger(AuditLogger.class);

  public enum ActorType {
    USER,
    OPERATOR,
    SYSTEM
  }

  private final PlatformDb db;

  public AuditLogger(PlatformDb db) {
    this.db = db;
  }

  public void record(
      ActorType actorType,
      UUID actorUserId,
      UUID tenantId,
      String action,
      String targetType,
      UUID targetId,
      Map<String, ?> detail) {
    HttpServletRequest request = currentRequest();
    try {
      db.jdbc()
          .sql(
              """
              insert into audit_log (tenant_id, actor_user_id, actor_type, action, target_type, target_id,
                                     detail, ip_address, user_agent)
              values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::inet, ?)
              """)
          .params(
              tenantId,
              actorUserId,
              actorType.name(),
              action,
              targetType,
              targetId,
              toJson(detail),
              request == null ? null : clientIp(request),
              request == null ? null : truncate(request.getHeader("User-Agent"), 300))
          .update();
    } catch (RuntimeException ex) {
      // 감사 로그 실패로 업무를 막지는 않되, 반드시 운영 로그에 남긴다
      log.error("감사 로그 기록 실패: action={}", action, ex);
    }
  }

  /** 프록시(로드밸런서) 뒤에서는 server.forward-headers-strategy 설정으로 원래 IP가 들어온다. */
  public static String clientIp(HttpServletRequest request) {
    return request.getRemoteAddr();
  }

  private static HttpServletRequest currentRequest() {
    return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
        ? attrs.getRequest()
        : null;
  }

  private static String truncate(String value, int max) {
    return value == null || value.length() <= max ? value : value.substring(0, max);
  }

  /** 단순 키-값만 기록하므로 최소한의 JSON 직렬화로 충분하다. */
  static String toJson(Map<String, ?> detail) {
    if (detail == null || detail.isEmpty()) {
      return null;
    }
    return detail.entrySet().stream()
        .map(e -> quote(e.getKey()) + ":" + value(e.getValue()))
        .collect(Collectors.joining(",", "{", "}"));
  }

  private static String value(Object v) {
    if (v == null) {
      return "null";
    }
    if (v instanceof Number || v instanceof Boolean) {
      return v.toString();
    }
    if (v instanceof Iterable<?> items) {
      StringBuilder sb = new StringBuilder("[");
      for (Object item : items) {
        if (sb.length() > 1) {
          sb.append(',');
        }
        sb.append(value(item));
      }
      return sb.append(']').toString();
    }
    return quote(v.toString());
  }

  static String quote(String s) {
    StringBuilder sb = new StringBuilder("\"");
    for (char c : s.toCharArray()) {
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.append('"').toString();
  }
}
