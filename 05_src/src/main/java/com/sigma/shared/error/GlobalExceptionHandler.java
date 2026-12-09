package com.sigma.shared.error;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** 모든 오류를 RFC 9457 Problem Details 형식과 {@link ErrorCode}로 응답한다 (T-007). */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /** 입력값 검증 실패의 필드별 사유. */
  public record FieldViolation(String field, String message) {}

  @ExceptionHandler(BusinessException.class)
  ResponseEntity<ProblemDetail> handleBusiness(BusinessException ex, HttpServletRequest request) {
    return respond(ex.errorCode(), ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(DataAccessException.class)
  ResponseEntity<ProblemDetail> handleDataAccess(
      DataAccessException ex, HttpServletRequest request) {
    var translation = DbErrorTranslator.translate(ex);
    if (translation.isEmpty()) {
      log.error("처리하지 못한 DB 오류: {}", request.getRequestURI(), ex);
      return respond(ErrorCode.INTERNAL_ERROR, null, request.getRequestURI());
    }
    if (DbErrorTranslator.isTenantBoundaryViolation(translation.get())) {
      log.error("테넌트 경계를 넘는 쓰기 시도가 DB에서 차단됨: {}", request.getRequestURI(), ex);
    } else {
      log.debug("DB 제약 위반: {}", ex.getMostSpecificCause().getMessage());
    }
    return respond(translation.get().code(), translation.get().detail(), request.getRequestURI());
  }

  @ExceptionHandler(AccessDeniedException.class)
  ResponseEntity<ProblemDetail> handleAccessDenied(
      AccessDeniedException ex, HttpServletRequest request) {
    return respond(ErrorCode.PERMISSION_DENIED, null, request.getRequestURI());
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
    log.error("처리하지 못한 오류: {}", request.getRequestURI(), ex);
    return respond(ErrorCode.INTERNAL_ERROR, null, request.getRequestURI());
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldViolation> violations =
        ex.getBindingResult().getFieldErrors().stream()
            .map(error -> new FieldViolation(error.getField(), error.getDefaultMessage()))
            .toList();
    ProblemDetail problem = problem(ErrorCode.VALIDATION_FAILED, null, path(request));
    problem.setProperty("errors", violations);
    return ResponseEntity.status(problem.getStatus())
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  /** Spring MVC 기본 예외(405, 415 등)에도 {@code code}를 붙인다. */
  @Override
  protected ResponseEntity<Object> createResponseEntity(
      Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
    if (body instanceof ProblemDetail problem
        && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
      problem.setProperty(
          "code",
          ErrorCode.representativeOf(statusCode.value())
              .map(Enum::name)
              .orElse("HTTP_" + statusCode.value()));
      addTraceId(problem);
    }
    return super.createResponseEntity(body, headers, statusCode, request);
  }

  private static ResponseEntity<ProblemDetail> respond(
      ErrorCode code, String detail, String instance) {
    return ResponseEntity.status(code.status())
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem(code, detail, instance));
  }

  static ProblemDetail problem(ErrorCode code, String detail, String instance) {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(code.status(), detail != null ? detail : code.title());
    problem.setType(URI.create(code.typeUri()));
    problem.setTitle(code.title());
    if (instance != null) {
      problem.setInstance(URI.create(instance));
    }
    problem.setProperty("code", code.name());
    addTraceId(problem);
    return problem;
  }

  private static void addTraceId(ProblemDetail problem) {
    String traceId = MDC.get("traceId");
    if (traceId != null) {
      problem.setProperty("traceId", traceId);
    }
  }

  private static String path(WebRequest request) {
    return request instanceof ServletWebRequest servlet
        ? servlet.getRequest().getRequestURI()
        : null;
  }
}
