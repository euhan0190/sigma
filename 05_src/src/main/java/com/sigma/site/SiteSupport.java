package com.sigma.site;

import com.sigma.mail.MailSettings;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 홈페이지 문의 공통: 요청 제한, IP 해시, 이름 가림, 알림 메일. */
@Component
class SiteSupport {

  private static final Logger log = LoggerFactory.getLogger(SiteSupport.class);
  private static final int MAX_KEYS = 20_000;

  private final PlatformDb db;
  private final PiiHasher hasher;
  private final MailSettings mail;
  private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

  SiteSupport(PlatformDb db, PiiHasher hasher, MailSettings mail) {
    this.db = db;
    this.hasher = hasher;
    this.mail = mail;
  }

  /** 같은 키로 window 안에 limit 번을 넘으면 429. 서버 메모리 기준(인스턴스 1대 운영). */
  void limit(String key, int limit, long windowMillis) {
    long now = System.currentTimeMillis();
    if (hits.size() > MAX_KEYS) {
      hits.clear();
    }
    Deque<Long> times = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
    synchronized (times) {
      while (!times.isEmpty() && now - times.peekFirst() > windowMillis) {
        times.pollFirst();
      }
      if (times.size() >= limit) {
        throw new BusinessException(ErrorCode.RATE_LIMITED, "요청이 너무 많습니다. 잠시 후 다시 시도하세요.");
      }
      times.addLast(now);
    }
  }

  String ip(HttpServletRequest request) {
    return AuditLogger.clientIp(request);
  }

  String ipHash(HttpServletRequest request) {
    return hasher.hash("site-ip:" + ip(request));
  }

  /** 가운데 글자를 가린다 (김지훈 → 김*훈, 김훈 → 김*, 남궁민수 → 남**수) */
  static String mask(String name) {
    if (name == null || name.isBlank()) {
      return "";
    }
    String n = name.strip();
    int len = n.codePointCount(0, n.length());
    if (len == 1) {
      return "*";
    }
    String first = new String(Character.toChars(n.codePointAt(0)));
    if (len == 2) {
      return first + "*";
    }
    String last = new String(Character.toChars(n.codePointBefore(n.length())));
    return first + "*".repeat(len - 2) + last;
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

  static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  static Instant instant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }

  /** 운영자에게 알림 메일 (수신 메일이 설정돼 있고 공용 메일 계정이 있을 때만). 실패해도 접수는 막지 않는다. */
  void notifyOperator(String subject, String text) {
    String to =
        db.jdbc()
            .sql("select notify_email from site_setting where id = 1")
            .query(String.class)
            .optional()
            .orElse(null);
    if (to != null && !to.isBlank()) {
      send(to.strip(), subject, text);
    }
  }

  /** 메일 1건. 보냈으면 true, 메일 설정이 없거나 실패하면 false */
  boolean send(String to, String subject, String text) {
    try {
      return mail.sendFromPlatform(to, subject, text);
    } catch (RuntimeException ex) {
      log.warn("홈페이지 문의 메일 발송 실패: {}", ex.getMessage());
      return false;
    }
  }
}
