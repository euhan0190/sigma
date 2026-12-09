package com.sigma.auth;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 로그인·인증번호 요청 횟수 제한 (API 규약 6장: IP당 분당 10회).
 *
 * <p>서버 한 대 기준 메모리 구현이다. 서버를 여러 대로 늘리면 Redis 등 공유 저장소로 옮겨야 한다. 계정 단위 잠금(5회 실패 15분)은 DB에서 따로 처리한다.
 */
@Component
class LoginRateLimiter {

  private static final long WINDOW_MILLIS = 60_000;
  private static final int MAX_KEYS = 50_000;

  private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
  private final Clock clock;
  private final int limit;

  @Autowired
  LoginRateLimiter(@Value("${sigma.auth.rate-limit-per-minute:10}") int limit) {
    this(Clock.systemUTC(), limit);
  }

  LoginRateLimiter(Clock clock, int limit) {
    this.clock = clock;
    this.limit = limit;
  }

  void check(String key) {
    long now = clock.millis();
    if (hits.size() > MAX_KEYS) {
      hits.clear();
    }
    Deque<Long> times = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
    synchronized (times) {
      while (!times.isEmpty() && now - times.peekFirst() > WINDOW_MILLIS) {
        times.pollFirst();
      }
      if (times.size() >= limit) {
        throw new BusinessException(ErrorCode.RATE_LIMITED, "요청이 너무 많습니다. 1분 후 다시 시도하세요.");
      }
      times.addLast(now);
    }
  }
}
