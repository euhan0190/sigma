package com.sigma.auth;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
 * 운영 콘솔 > 학원 직접 개설. 본인 인증(메일·문자) 없이 운영자가 원장 계정과 학원을 만든다 — 오프라인 계약·이전 고객 등록용.
 *
 * <p>가입과 같은 {@link AcademyProvisioner}로 만들므로 기본 지점·역할·체험 구독·공통코드가 똑같이 생긴다. 약관 동의는 원장이 처음 로그인한 뒤 받지
 * 않으므로 계약서로 대신한다.
 */
@RestController
@RequestMapping("/api/v1/platform/academies")
class PlatformAcademyController {

  record CreateAcademy(
      @NotBlank @Pattern(regexp = "^[a-zA-Z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @NotBlank @Size(min = 8, max = 64, message = "비밀번호는 8~64자입니다") String password,
      @NotBlank(message = "원장 이름을 입력하세요") @Size(max = 50) String ownerName,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @NotNull @Valid AuthDtos.AcademyInput academy) {}

  record Created(UUID tenantId, UUID userId) {}

  private final PlatformDb db;
  private final AcademyProvisioner provisioner;
  private final AuditLogger audit;

  PlatformAcademyController(PlatformDb db, AcademyProvisioner provisioner, AuditLogger audit) {
    this.db = db;
    this.provisioner = provisioner;
    this.audit = audit;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Created create(@Valid @RequestBody CreateAcademy r) {
    CurrentUser operator = CurrentUser.require();
    if (!r.password().matches(".*[A-Za-z].*") || !r.password().matches(".*\\d.*")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "비밀번호는 영문과 숫자를 모두 포함해야 합니다.");
    }
    AcademyProvisioner.Result result =
        db.transaction()
            .execute(
                tx -> {
                  if (provisioner.loginIdTaken(r.loginId())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "이미 사용 중인 아이디입니다.");
                  }
                  var a = r.academy();
                  return provisioner.create(
                      new AcademyProvisioner.Owner(
                          r.loginId(), r.password(), r.ownerName(), r.email(), r.phone()),
                      new AcademyProvisioner.Academy(
                          a.name(), a.businessNo(), a.academyRegNo(), a.address()));
                });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        operator.userId(),
        result.tenantId(),
        "TENANT_CREATE",
        "TENANT",
        result.tenantId(),
        Map.of("academy", r.academy().name(), "loginId", r.loginId()));
    return new Created(result.tenantId(), result.userId());
  }
}
