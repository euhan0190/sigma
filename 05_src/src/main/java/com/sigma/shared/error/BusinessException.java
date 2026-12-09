package com.sigma.shared.error;

/** 업무 규칙 위반. {@link GlobalExceptionHandler}가 {@link ErrorCode}의 HTTP 상태와 코드로 응답한다. */
public class BusinessException extends RuntimeException {

  private final ErrorCode errorCode;

  public BusinessException(ErrorCode errorCode) {
    this(errorCode, errorCode.title());
  }

  public BusinessException(ErrorCode errorCode, String detail) {
    super(detail);
    this.errorCode = errorCode;
  }

  public ErrorCode errorCode() {
    return errorCode;
  }
}
