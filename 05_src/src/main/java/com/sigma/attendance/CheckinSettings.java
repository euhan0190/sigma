package com.sigma.attendance;

import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > 출결 설정: 출결 등록 앱(키오스크) 동작.
 *
 * <ul>
 *   <li>하원 시 '오늘 학습' 등록: REQUIRED(진도표가 있으면 등록해야 하원) / OPTIONAL(탭은 보이지만 바로 하원) / OFF(탭 숨김)
 * </ul>
 *
 * <p>설정이 없으면 REQUIRED(기존 동작)로 본다.
 */
@RestController
class CheckinSettings {

  static final String DEFAULT_STUDY = "REQUIRED";

  record Setting(String studyOnCheckout) {}

  record Save(
      @NotNull @Pattern(regexp = "REQUIRED|OPTIONAL|OFF", message = "하원 시 학습 등록 방식을 선택하세요")
          String studyOnCheckout) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  CheckinSettings(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping("/api/v1/academy/settings/checkin")
  @Transactional(readOnly = true)
  Setting get() {
    guard.read(Permission.SETTINGS_WRITE);
    return load();
  }

  @PutMapping("/api/v1/academy/settings/checkin")
  @Transactional
  Setting save(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql(
            """
            insert into checkin_setting (tenant_id, study_on_checkout, updated_by, updated_at)
            values (?, ?, ?, now())
            on conflict (tenant_id) do update set study_on_checkout = excluded.study_on_checkout,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), r.studyOnCheckout(), user.userId())
        .update();
    return load();
  }

  /** 현재 학원 설정 (없으면 기본값). 학원 트랜잭션 안에서 부른다 */
  Setting load() {
    return jdbc.sql("select study_on_checkout from checkin_setting")
        .query((rs, i) -> new Setting(rs.getString(1)))
        .optional()
        .orElse(new Setting(DEFAULT_STUDY));
  }
}
