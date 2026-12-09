package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴대폰 분실 등으로 OTP를 쓸 수 없는 사용자의 2단계 인증 해제 (고객센터, 최고 관리자만). 본인 확인 사유를 감사 로그에 남긴다. 해제된 운영자는 다음 로그인 때 다시
 * 등록해야 콘솔에 들어갈 수 있다.
 */
@RestController
@RequestMapping("/api/v1/platform/mfa-reset")
class MfaAdminController {

  record ResetRequest(
      @NotBlank(message = "아이디를 입력하세요") @Size(max = 120) String loginId,
      @NotBlank(message = "본인 확인 내용을 입력하세요") @Size(max = 500) String reason) {}

  private final PlatformDb db;
  private final AuditLogger audit;

  MfaAdminController(PlatformDb db, AuditLogger audit) {
    this.db = db;
    this.audit = audit;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void reset(@Valid @RequestBody ResetRequest request) {
    CurrentUser operator = CurrentUser.require();
    if (!"SUPER_ADMIN".equals(operator.operatorRole())) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "최고 관리자만 2단계 인증을 해제할 수 있습니다.");
    }
    UUID userId =
        db.jdbc()
            .sql("select id from user_account where lower(login_id) = lower(?)")
            .param(request.loginId().strip())
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "아이디를 찾을 수 없습니다."));
    if (userId.equals(operator.userId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "본인 계정은 다른 최고 관리자가 해제해야 합니다.");
    }
    int updated =
        db.jdbc()
            .sql(
                "update user_account set mfa_enabled = false, mfa_secret_enc = null, mfa_enabled_at = null, mfa_last_step = null, mfa_failed_count = 0, updated_at = now() where id = ? and mfa_enabled")
            .param(userId)
            .update();
    if (updated == 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "2단계 인증을 사용하지 않는 계정입니다.");
    }
    audit.record(
        ActorType.OPERATOR,
        operator.userId(),
        null,
        "MFA_RESET",
        "USER",
        userId,
        Map.of("reason", request.reason().strip()));
  }
}
