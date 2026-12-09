package com.sigma.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 인증 API 요청·응답 (03_contracts/04_openapi.yaml). */
final class AuthDtos {

  private AuthDtos() {}

  record VerificationRequest(
      @NotNull(message = "인증 방식을 선택하세요") Channel channel,
      @NotBlank(message = "이메일 또는 휴대폰 번호를 입력하세요") @Size(max = 120) String target) {}

  enum Channel {
    EMAIL,
    SMS
  }

  record VerificationResponse(UUID verificationId, Instant expiresAt) {}

  record AcademyInput(
      @NotBlank(message = "학원 이름을 입력하세요") @Size(max = 100) String name,
      @Pattern(regexp = "^$|^\\d{3}-?\\d{2}-?\\d{5}$", message = "사업자등록번호 형식이 아닙니다")
          String businessNo,
      @Size(max = 60) String academyRegNo,
      @Size(max = 200) String address) {}

  record Agreement(@NotNull UUID termsId, Boolean agreed) {
    boolean isAgreed() {
      return Boolean.TRUE.equals(agreed);
    }
  }

  record SignupRequest(
      @NotNull(message = "인증을 먼저 진행하세요") UUID verificationId,
      @NotBlank(message = "인증번호를 입력하세요") @Pattern(regexp = "^\\d{6}$", message = "인증번호는 6자리 숫자입니다")
          String verificationCode,
      @NotBlank @Pattern(regexp = "^[a-zA-Z0-9._-]{4,30}$", message = "아이디는 영문·숫자 4~30자입니다")
          String loginId,
      @NotBlank @Size(min = 8, max = 64, message = "비밀번호는 8~64자입니다") String password,
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @Email(message = "이메일 형식이 아닙니다") @Size(max = 120) String email,
      @Pattern(regexp = "^$|^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다") String phone,
      @NotNull @Valid AcademyInput academy,
      @NotEmpty(message = "약관 동의가 필요합니다") List<@Valid Agreement> agreements) {}

  record LoginRequest(
      @NotBlank(message = "아이디를 입력하세요") String loginId,
      @NotBlank(message = "비밀번호를 입력하세요") String password) {}

  record PasswordChange(
      @NotBlank(message = "현재 비밀번호를 입력하세요") @Size(max = 64) String currentPassword,
      @NotBlank @Size(min = 8, max = 64, message = "비밀번호는 8~64자입니다") String newPassword) {}

  record TenantOption(
      UUID tenantId, String name, String logoUrl, String roleCode, String tenantStatus) {}

  /**
   * @param mfaRequired OTP를 켠 계정. {@code /auth/mfa/verify}로 코드를 확인해야 학원을 고를 수 있다
   * @param mfaSetupRequired 운영자인데 필수 OTP를 아직 등록하지 않음. 등록 전에는 운영 콘솔에 들어갈 수 없다
   */
  record LoginResponse(
      String loginToken,
      boolean mfaRequired,
      boolean mfaSetupRequired,
      boolean isPlatformOperator,
      String name,
      List<TenantOption> tenants) {}

  /** 내 간편 로그인 연결 */
  record SocialAccount(String provider, String email, Instant linkedAt) {}

  /** 간편 로그인 콜백 뒤 화면이 받는 결과. 연결된 계정이면 login이 있고, 처음 쓰는 계정이면 linkRequired와 제공자 쪽 이름·이메일만 있다 */
  record SocialResult(
      AuthDtos.LoginResponse login,
      boolean linkRequired,
      String provider,
      String name,
      String email) {}

  record SocialLink(
      @NotBlank(message = "아이디를 입력하세요") String loginId,
      @NotBlank(message = "비밀번호를 입력하세요") String password) {}

  record MfaCode(
      @NotBlank(message = "인증 코드를 입력하세요")
          @Pattern(regexp = "^\\s*\\d{6}\\s*$", message = "인증 코드는 6자리 숫자입니다")
          String code) {}

  record MfaSetup(String secret, String otpauthUri) {}

  record MfaStatus(boolean enabled, Instant enabledAt, boolean required) {}

  record MfaVerified(String loginToken) {}

  /** Jackson 3는 없는 primitive 필드를 오류로 보므로 선택 값은 래퍼 타입으로 받는다 */
  record TenantSessionRequest(UUID tenantId, Boolean platform) {
    boolean isPlatform() {
      return Boolean.TRUE.equals(platform);
    }
  }

  record TokenResponse(String accessToken, long expiresIn) {}

  record TermsView(UUID id, String type, String version, String content, boolean required) {}

  record MeTenant(
      UUID id,
      String name,
      String status,
      String planCode,
      Instant trialEndsAt,
      List<String> features) {}

  record MeMember(UUID id, String displayName, String roleCode, String dataScope) {}

  record Me(
      UUID userId,
      String name,
      String loginId,
      MeTenant tenant,
      MeMember member,
      List<String> permissions,
      String operatorRole) {}
}
