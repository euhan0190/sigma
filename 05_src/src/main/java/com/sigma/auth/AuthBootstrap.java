package com.sigma.auth;

import com.sigma.shared.db.PlatformDb;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 첫 기동 시 계정 준비.
 *
 * <ul>
 *   <li>최고 관리자: 운영자가 한 명도 없을 때만 {@code sigma.bootstrap.admin.*} 값으로 만든다. 운영 환경은 첫 기동 후 비밀번호를 바꾸고 이
 *       설정을 지운다
 *   <li>데모 학원: {@code sigma.bootstrap.demo.enabled=true}(로컬 전용)일 때 원장 계정과 학원을 만든다
 * </ul>
 */
@Component
@Order(0) // 다른 시드(데모 학생 등)보다 먼저 계정·학원을 만든다
class AuthBootstrap implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(AuthBootstrap.class);

  private final PlatformDb db;
  private final PasswordEncoder passwordEncoder;
  private final AcademyProvisioner provisioner;
  private final String adminLoginId;
  private final String adminPassword;
  private final boolean demoEnabled;

  AuthBootstrap(
      PlatformDb db,
      PasswordEncoder passwordEncoder,
      AcademyProvisioner provisioner,
      @Value("${sigma.bootstrap.admin.login-id:}") String adminLoginId,
      @Value("${sigma.bootstrap.admin.password:}") String adminPassword,
      @Value("${sigma.bootstrap.demo.enabled:false}") boolean demoEnabled) {
    this.db = db;
    this.passwordEncoder = passwordEncoder;
    this.provisioner = provisioner;
    this.adminLoginId = adminLoginId;
    this.adminPassword = adminPassword;
    this.demoEnabled = demoEnabled;
  }

  @Override
  public void run(ApplicationArguments args) {
    createAdminIfNone();
    if (demoEnabled) {
      createDemoAcademy();
    }
  }

  private void createAdminIfNone() {
    boolean exists =
        db.jdbc()
            .sql("select exists (select 1 from platform_operator)")
            .query(Boolean.class)
            .single();
    if (exists) {
      return;
    }
    // 운영·로컬 모두 8자 이상
    int minLength = 8;
    if (adminLoginId.isBlank() || adminPassword.length() < minLength) {
      log.warn(
          "플랫폼 운영자가 없습니다. SIGMA_BOOTSTRAP_ADMIN_LOGIN_ID / SIGMA_BOOTSTRAP_ADMIN_PASSWORD({}자 이상)를 설정하고 다시 기동하세요.",
          minLength);
      return;
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              UUID userId =
                  db.jdbc()
                      .sql(
                          "insert into user_account (login_id, password_hash, name) values (?, ?, '최고 관리자') returning id")
                      .params(adminLoginId, passwordEncoder.encode(adminPassword))
                      .query(UUID.class)
                      .single();
              db.jdbc()
                  .sql("insert into platform_operator (user_id, role) values (?, 'SUPER_ADMIN')")
                  .param(userId)
                  .update();
            });
    log.warn("최고 관리자 계정 '{}'을(를) 만들었습니다. 로그인 후 비밀번호를 바꾸고 부트스트랩 설정을 지우세요.", adminLoginId);
  }

  private void createDemoAcademy() {
    if (provisioner.loginIdTaken("owner")) {
      return;
    }
    db.transaction()
        .executeWithoutResult(
            status ->
                provisioner.create(
                    new AcademyProvisioner.Owner(
                        "owner", "owner123!", "김지훈", "owner@sigma.example", "010-5521-0001"),
                    new AcademyProvisioner.Academy(
                        "시그마 수학·영어학원", "214-86-12345", "제2019-서울강남-01234호", "서울특별시 강남구 대치동")));
    log.info("[로컬] 데모 학원을 만들었습니다: owner / owner123!");
  }
}
