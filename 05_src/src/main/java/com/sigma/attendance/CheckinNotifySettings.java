package com.sigma.attendance;

import com.sigma.messaging.TemplateText;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > 등하원 알림: 발송 방법(사용 안 함·문자·카카오 알림톡)과 등원·하원 문구.
 *
 * <p>설정이 없으면 '사용 안 함'과 기본 문구로 본다. 알림톡은 카카오 심사를 받은 템플릿 코드와 본문이 필요하다.
 */
@RestController
class CheckinNotifySettings {

  /** 문구에 쓸 수 있는 변수 */
  static final List<String> VARIABLES = List.of("학생명", "학원명", "시각", "날짜", "구분");

  static final String DEFAULT_IN = "[#{학원명}] #{학생명} 학생이 #{시각}에 등원했습니다.";
  static final String DEFAULT_OUT = "[#{학원명}] #{학생명} 학생이 #{시각}에 하원했습니다.";

  record View(
      String channel,
      String checkInContent,
      String checkOutContent,
      String checkInTemplateCode,
      String checkOutTemplateCode,
      List<String> variables,
      long pointBalance) {}

  record Save(
      @NotNull @Pattern(regexp = "NONE|SMS|ALIMTALK", message = "발송 방법을 선택하세요") String channel,
      @NotBlank(message = "등원 문구를 입력하세요") @Size(max = 1000) String checkInContent,
      @NotBlank(message = "하원 문구를 입력하세요") @Size(max = 1000) String checkOutContent,
      @Size(max = 60) String checkInTemplateCode,
      @Size(max = 60) String checkOutTemplateCode) {}

  /** 등하원 처리에서 쓰는 설정값 */
  record Setting(
      String channel,
      String checkInContent,
      String checkOutContent,
      String checkInTemplateCode,
      String checkOutTemplateCode) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  CheckinNotifySettings(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping("/api/v1/academy/settings/checkin-notify")
  @Transactional(readOnly = true)
  View get() {
    guard.read(Permission.SETTINGS_WRITE);
    return view(load());
  }

  @PutMapping("/api/v1/academy/settings/checkin-notify")
  @Transactional
  View save(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    Set<String> unknown = new LinkedHashSet<>(TemplateText.variables(r.checkInContent()));
    unknown.addAll(TemplateText.variables(r.checkOutContent()));
    unknown.removeAll(VARIABLES);
    if (!unknown.isEmpty()) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          "쓸 수 없는 변수입니다: "
              + String.join(", ", unknown.stream().map(v -> "#{" + v + "}").toList())
              + " (사용 가능: "
              + String.join(", ", VARIABLES.stream().map(v -> "#{" + v + "}").toList())
              + ")");
    }
    if ("ALIMTALK".equals(r.channel())
        && (blank(r.checkInTemplateCode()) || blank(r.checkOutTemplateCode()))) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "카카오 알림톡은 등원·하원 템플릿 코드를 모두 입력해야 합니다.");
    }
    jdbc.sql(
            """
            insert into checkin_notify_setting (tenant_id, channel, check_in_content, check_out_content, check_in_template_code,
                                                check_out_template_code, updated_by, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, now())
            on conflict (tenant_id) do update set channel = excluded.channel, check_in_content = excluded.check_in_content,
                   check_out_content = excluded.check_out_content, check_in_template_code = excluded.check_in_template_code,
                   check_out_template_code = excluded.check_out_template_code, updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(
            user.tenantId(),
            r.channel(),
            r.checkInContent().strip(),
            r.checkOutContent().strip(),
            blank(r.checkInTemplateCode()) ? null : r.checkInTemplateCode().strip(),
            blank(r.checkOutTemplateCode()) ? null : r.checkOutTemplateCode().strip(),
            user.userId())
        .update();
    return view(load());
  }

  /** 현재 학원 설정 (없으면 기본값). 학원 트랜잭션 안에서 부른다 */
  Setting load() {
    return jdbc.sql(
            "select channel, check_in_content, check_out_content, check_in_template_code, check_out_template_code from checkin_notify_setting")
        .query(
            (rs, i) ->
                new Setting(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5)))
        .optional()
        .orElse(new Setting("NONE", DEFAULT_IN, DEFAULT_OUT, null, null));
  }

  private View view(Setting s) {
    long balance =
        jdbc.sql(
                "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
            .query(Long.class)
            .single();
    return new View(
        s.channel(),
        s.checkInContent(),
        s.checkOutContent(),
        s.checkInTemplateCode(),
        s.checkOutTemplateCode(),
        VARIABLES,
        balance);
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
