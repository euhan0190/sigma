package com.sigma.auth;

import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.security.Permission;
import com.sigma.shared.security.SystemRole;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 원장 계정과 학원(테넌트)을 만든다 (FR-CM-001). 호출자는 PlatformDb 트랜잭션 안에서 부른다.
 *
 * <p>함께 만드는 것: 기본 지점, 기본 역할 7종과 권한, 원장 소속, 체험 구독(14일), 체험 메시지 포인트, 기본 공통코드.
 */
@Component
class AcademyProvisioner {

  static final int TRIAL_DAYS = 14;
  static final int TRIAL_MESSAGE_POINTS = 100;

  record Owner(String loginId, String password, String name, String email, String phone) {}

  record Academy(String name, String businessNo, String academyRegNo, String address) {}

  record Result(UUID userId, UUID tenantId, UUID memberId) {}

  private final PlatformDb db;
  private final PasswordEncoder passwordEncoder;
  private final PiiCipher cipher;
  private final PiiHasher hasher;

  AcademyProvisioner(
      PlatformDb db, PasswordEncoder passwordEncoder, PiiCipher cipher, PiiHasher hasher) {
    this.db = db;
    this.passwordEncoder = passwordEncoder;
    this.cipher = cipher;
    this.hasher = hasher;
  }

  Result create(Owner owner, Academy academy) {
    String phone = blankToNull(owner.phone());
    UUID userId =
        db.jdbc()
            .sql(
                """
                insert into user_account (login_id, email, password_hash, name, phone_enc, phone_hash)
                values (?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                owner.loginId(),
                blankToNull(owner.email()),
                passwordEncoder.encode(owner.password()),
                owner.name(),
                cipher.encrypt(phone),
                hasher.hashPhone(phone))
            .query(UUID.class)
            .single();
    OffsetDateTime trialEnds = OffsetDateTime.now(ZoneOffset.UTC).plusDays(TRIAL_DAYS);
    UUID tenantId =
        db.jdbc()
            .sql(
                """
                insert into tenant (name, business_no, academy_reg_no, owner_user_id, status, trial_ends_at)
                values (?, ?, ?, ?, 'TRIAL', ?) returning id
                """)
            .params(
                academy.name(),
                blankToNull(academy.businessNo()),
                blankToNull(academy.academyRegNo()),
                userId,
                trialEnds)
            .query(UUID.class)
            .single();
    db.jdbc()
        .sql("insert into branch (tenant_id, name, address, is_default) values (?, '본점', ?, true)")
        .params(tenantId, blankToNull(academy.address()))
        .update();

    UUID ownerRoleId = null;
    for (SystemRole role : SystemRole.values()) {
      UUID roleId =
          db.jdbc()
              .sql(
                  "insert into tenant_role (tenant_id, code, name, is_system, data_scope) values (?, ?, ?, true, ?) returning id")
              .params(tenantId, role.name(), role.label(), role.dataScope())
              .query(UUID.class)
              .single();
      for (Permission permission : role.permissions()) {
        db.jdbc()
            .sql(
                "insert into tenant_role_permission (tenant_id, role_id, permission_code) values (?, ?, ?)")
            .params(tenantId, roleId, permission.name())
            .update();
      }
      if (role == SystemRole.OWNER) {
        ownerRoleId = roleId;
      }
    }
    UUID memberId =
        db.jdbc()
            .sql(
                "insert into tenant_member (tenant_id, user_id, role_id, display_name) values (?, ?, ?, ?) returning id")
            .params(tenantId, userId, ownerRoleId, owner.name())
            .query(UUID.class)
            .single();

    // 체험 구독: Standard 기능으로 14일 (체험 종료 전 요금제를 고르면 첫 결제)
    db.jdbc()
        .sql(
            """
            insert into subscription (tenant_id, plan_id, billing_cycle, price, status, current_period_start, current_period_end)
            select ?, id, 'MONTHLY', monthly_price, 'TRIAL', now(), ? from plan where code = 'STANDARD'
            """)
        .params(tenantId, trialEnds)
        .update();
    db.jdbc()
        .sql(
            """
            insert into message_point_ledger (tenant_id, type, amount, balance_after, memo)
            values (?, 'GRANT', ?, ?, '체험 지급')
            """)
        .params(tenantId, TRIAL_MESSAGE_POINTS, TRIAL_MESSAGE_POINTS)
        .update();
    db.jdbc()
        .sql("insert into tenant_messaging_channel (tenant_id) values (?)")
        .param(tenantId)
        .update();
    // 기본 공통코드 (학년·상태·결제 수단 등. V7__common_code.sql)
    db.jdbc().sql("select seed_common_codes(?)").param(tenantId).query((rs, i) -> 1).single();
    return new Result(userId, tenantId, memberId);
  }

  void agreeTerms(UUID userId, List<AuthDtos.Agreement> agreements, String ip) {
    for (AuthDtos.Agreement agreement : agreements) {
      db.jdbc()
          .sql(
              "insert into terms_agreement (user_id, terms_id, agreed, ip_address) values (?, ?, ?, ?::inet)")
          .params(userId, agreement.termsId(), agreement.isAgreed(), ip)
          .update();
    }
  }

  boolean loginIdTaken(String loginId) {
    return db.jdbc()
        .sql("select exists (select 1 from user_account where lower(login_id) = lower(?))")
        .param(loginId)
        .query(Boolean.class)
        .single();
  }

  static String maskedPhone(String phone) {
    return phone == null ? null : Masking.phone(phone);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
