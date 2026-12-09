package com.sigma.shared.security;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 멱등성 (API 규약 4.5, NFR-INT-003). 두 번 실행되면 안 되는 POST는 {@code Idempotency-Key} 헤더를 필수로 받고, 그 밖의 POST도
 * 헤더가 있으면 같은 규칙을 적용한다.
 *
 * <ul>
 *   <li>같은 사용자·같은 키로 다시 요청하면 처음 성공 응답을 그대로 돌려준다(24시간, {@code Idempotency-Replayed: true})
 *   <li>같은 키에 다른 본문이면 {@code 422 IDEMPOTENCY_KEY_REUSED}
 *   <li>첫 요청이 아직 처리 중이면 {@code 409 CONFLICT} — 동시에 두 번 눌러도 한 번만 실행된다
 *   <li>실패(2xx 아님)한 결과는 남기지 않는다. 고친 뒤 같은 키로 다시 시도할 수 있다
 * </ul>
 *
 * 인증 다음(사용자를 알아야 함)에 둔다. 인증되지 않은 요청은 그대로 보내 보안 단계가 거절하게 한다.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

  public static final String HEADER = "Idempotency-Key";
  public static final String REPLAYED = "Idempotency-Replayed";
  static final Duration TTL = Duration.ofHours(24);

  /** 헤더가 반드시 필요한 요청 (결제·청구·발송·구독 변경·포인트 충전) */
  static final List<String> REQUIRED =
      List.of(
          "/api/v1/academy/invoices/batch",
          "/api/v1/academy/invoices/{id}/payments",
          "/api/v1/academy/invoices/send",
          "/api/v1/academy/message-sends",
          "/api/v1/academy/subscription/change",
          "/api/v1/platform/tenants/{tenantId}/message-points");

  private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9_-]{8,100}$");
  private static final int MAX_BODY = 1024 * 1024;
  private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);

  private final PlatformDb db;
  private final List<org.springframework.web.util.pattern.PathPattern> required;

  public IdempotencyFilter(PlatformDb db) {
    this.db = db;
    PathPatternParser parser = new PathPatternParser();
    this.required = REQUIRED.stream().map(parser::parse).toList();
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !"POST".equals(request.getMethod());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String key = request.getHeader(HEADER);
    Optional<CurrentUser> user = CurrentUser.find();
    String path = request.getRequestURI().substring(request.getContextPath().length());
    if (user.isEmpty()) {
      chain.doFilter(request, response);
      return;
    }
    if (key == null || key.isBlank()) {
      if (isRequired(path)) {
        ProblemResponses.write(
            request, response, ErrorCode.VALIDATION_FAILED, HEADER + " 헤더가 필요합니다 (중복 실행 방지).");
        return;
      }
      chain.doFilter(request, response);
      return;
    }
    if (!KEY.matcher(key).matches()) {
      ProblemResponses.write(
          request, response, ErrorCode.VALIDATION_FAILED, HEADER + "는 8~100자의 영문·숫자·-·_ 입니다.");
      return;
    }
    String contentType = request.getContentType();
    if (contentType != null && contentType.startsWith("multipart/")) {
      // 파일 업로드는 본문을 메모리에 다시 읽지 않는다 (대상 API 없음)
      chain.doFilter(request, response);
      return;
    }
    byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
    if (body.length > MAX_BODY) {
      ProblemResponses.write(request, response, ErrorCode.VALIDATION_FAILED, "요청 본문이 너무 큽니다.");
      return;
    }
    CurrentUser u = user.get();
    String scope = "u:" + u.userId() + (u.tenantId() == null ? "" : "/t:" + u.tenantId());
    String hash = hash(request.getMethod(), path, body);

    if (!claim(scope, key, hash)) {
      Map<String, Object> row =
          db
              .jdbc()
              .sql(
                  "select request_hash, state, status, content_type, body from idempotency_key where scope = ? and key = ?")
              .params(scope, key)
              .query()
              .listOfRows()
              .stream()
              .findFirst()
              .orElse(null);
      if (row == null) {
        // 그 사이 실패해 지워졌다: 한 번 더 잡아 본다
        if (!claim(scope, key, hash)) {
          ProblemResponses.write(request, response, ErrorCode.CONFLICT, "같은 요청을 처리하고 있습니다.");
          return;
        }
      } else if (!hash.equals(row.get("request_hash"))) {
        ProblemResponses.write(request, response, ErrorCode.IDEMPOTENCY_KEY_REUSED, null);
        return;
      } else if (!"DONE".equals(row.get("state"))) {
        ProblemResponses.write(
            request, response, ErrorCode.CONFLICT, "같은 요청을 처리하고 있습니다. 잠시 후 결과를 확인하세요.");
        return;
      } else {
        replay(response, row);
        return;
      }
    }

    ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
    boolean stored = false;
    try {
      chain.doFilter(new CachedBodyRequest(request, body), wrapped);
      int status = wrapped.getStatus();
      if (status >= 200 && status < 300) {
        db.jdbc()
            .sql(
                "update idempotency_key set state = 'DONE', status = ?, content_type = ?, body = ? where scope = ? and key = ?")
            .params(status, wrapped.getContentType(), wrapped.getContentAsByteArray(), scope, key)
            .update();
        stored = true;
      }
    } finally {
      if (!stored) {
        release(scope, key);
      }
      wrapped.copyBodyToResponse();
    }
  }

  private boolean isRequired(String path) {
    PathContainer container = PathContainer.parsePath(path);
    return required.stream().anyMatch(p -> p.matches(container));
  }

  /** 키를 처음 쓰는 요청이면 '처리 중'으로 잡는다. 24시간이 지난 키는 새로 쓴다. */
  private boolean claim(String scope, String key, String hash) {
    db.jdbc()
        .sql(
            "delete from idempotency_key where scope = ? and key = ? and created_at < now() - make_interval(hours => ?)")
        .params(scope, key, (int) TTL.toHours())
        .update();
    return db.jdbc()
            .sql(
                "insert into idempotency_key (scope, key, request_hash, state) values (?, ?, ?, 'IN_PROGRESS') on conflict do nothing")
            .params(scope, key, hash)
            .update()
        == 1;
  }

  private void release(String scope, String key) {
    try {
      db.jdbc()
          .sql("delete from idempotency_key where scope = ? and key = ? and state = 'IN_PROGRESS'")
          .params(scope, key)
          .update();
    } catch (RuntimeException ex) {
      log.warn("멱등 키 해제 실패: {}", key, ex);
    }
  }

  private static void replay(HttpServletResponse response, Map<String, Object> row)
      throws IOException {
    response.setStatus(((Number) row.get("status")).intValue());
    response.setHeader(REPLAYED, "true");
    if (row.get("content_type") != null) {
      response.setContentType((String) row.get("content_type"));
    }
    byte[] body = (byte[]) row.get("body");
    if (body != null && body.length > 0) {
      response.setContentLength(body.length);
      response.getOutputStream().write(body);
    }
  }

  static String hash(String method, String path, byte[] body) {
    try {
      MessageDigest sha = MessageDigest.getInstance("SHA-256");
      sha.update((method + " " + path + "\n").getBytes(StandardCharsets.UTF_8));
      sha.update(body);
      return HexFormat.of().formatHex(sha.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 미리 읽은 본문을 컨트롤러가 다시 읽을 수 있게 한다 */
  private static final class CachedBodyRequest extends HttpServletRequestWrapper {
    private final byte[] body;

    CachedBodyRequest(HttpServletRequest request, byte[] body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      ByteArrayInputStream in = new ByteArrayInputStream(body);
      return new ServletInputStream() {
        @Override
        public int read() {
          return in.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
          return in.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
          return in.available() == 0;
        }

        @Override
        public boolean isReady() {
          return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
          throw new UnsupportedOperationException();
        }
      };
    }

    @Override
    public BufferedReader getReader() {
      String enc = getCharacterEncoding();
      return new BufferedReader(
          new InputStreamReader(
              new ByteArrayInputStream(body),
              enc == null ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(enc)));
    }

    @Override
    public int getContentLength() {
      return body.length;
    }

    @Override
    public long getContentLengthLong() {
      return body.length;
    }
  }
}
