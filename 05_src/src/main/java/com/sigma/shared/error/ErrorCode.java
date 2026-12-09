package com.sigma.shared.error;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpStatus;

/** API 오류 코드 (API 규약 5장). 응답의 {@code code} 필드로 내려간다. */
public enum ErrorCode {
  VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다"),
  UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다"),
  TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "토큰이 만료되었습니다"),
  PERMISSION_DENIED(HttpStatus.FORBIDDEN, "권한이 없습니다"),
  MFA_REQUIRED(HttpStatus.FORBIDDEN, "2단계 인증이 필요합니다"),
  FEATURE_NOT_IN_PLAN(HttpStatus.FORBIDDEN, "현재 요금제에서 사용할 수 없는 기능입니다"),
  TENANT_SUSPENDED(HttpStatus.FORBIDDEN, "구독이 정지된 학원입니다"),
  STUDENT_LIMIT_EXCEEDED(HttpStatus.FORBIDDEN, "학생 수 한도를 초과했습니다"),
  STAFF_LIMIT_EXCEEDED(HttpStatus.FORBIDDEN, "직원 수 한도를 초과했습니다"),
  BOARD_LOCKED(HttpStatus.FORBIDDEN, "비밀글입니다"),
  NOT_FOUND(HttpStatus.NOT_FOUND, "대상을 찾을 수 없습니다"),
  CONFLICT(HttpStatus.CONFLICT, "이미 있거나 겹치는 데이터가 있습니다"),
  INVALID_STATE(HttpStatus.CONFLICT, "현재 상태에서는 처리할 수 없습니다"),
  PRECONDITION_FAILED(HttpStatus.PRECONDITION_FAILED, "다른 사용자가 먼저 수정했습니다"),
  IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "같은 멱등 키로 다른 요청을 보냈습니다"),
  INSUFFICIENT_POINTS(HttpStatus.UNPROCESSABLE_CONTENT, "메시지 포인트가 부족합니다"),
  ACCOUNT_LOCKED(HttpStatus.LOCKED, "로그인 실패가 많아 계정이 잠겼습니다"),
  RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다"),
  INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다"),
  EXTERNAL_SERVICE_ERROR(HttpStatus.BAD_GATEWAY, "외부 서비스 연동에 실패했습니다");

  private static final String TYPE_BASE = "https://docs.sigma.example/errors/";

  private final HttpStatus status;
  private final String title;

  ErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  public HttpStatus status() {
    return status;
  }

  public String title() {
    return title;
  }

  public String typeUri() {
    return TYPE_BASE + name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /** Spring MVC 기본 예외처럼 상태 코드만 있을 때 대표 코드를 찾는다. */
  public static Optional<ErrorCode> representativeOf(int status) {
    return Arrays.stream(values()).filter(code -> code.status.value() == status).findFirst();
  }
}
