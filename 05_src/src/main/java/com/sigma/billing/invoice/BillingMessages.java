package com.sigma.billing.invoice;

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
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > 수납 알림: 청구서 발송·미납 안내의 발송 방법(문자/카카오 알림톡)과 기본 문구.
 *
 * <p>문자 문구와 알림톡 문구(카카오 승인 본문)를 따로 두고, 발송 방법에 맞는 쪽을 쓴다. 설정이 없으면 기본 문구(문자)를 쓴다.
 */
@RestController
class BillingMessages {

  static final String INVOICE_SEND = "INVOICE_SEND";
  static final String INVOICE_REMIND = "INVOICE_REMIND";

  /** 문구에 쓸 수 있는 변수 */
  static final Map<String, List<String>> VARIABLES =
      Map.of(
          INVOICE_SEND,
          List.of("학원명", "학생명", "보호자명", "제목", "청구번호", "금액", "기한", "포털링크", "결제링크"),
          INVOICE_REMIND,
          List.of("학원명", "학생명", "보호자명", "금액", "건수", "기한", "포털링크"));

  static final Map<String, String> DEFAULTS =
      Map.of(
          INVOICE_SEND,
          "[#{학원명}] #{학생명} 학생 #{제목} #{금액}원 청구서를 보내드립니다. 납부기한: #{기한}\n학부모 포털에서 확인: #{포털링크}",
          INVOICE_REMIND,
          "[#{학원명}] #{학생명} 학생 수강료 #{금액}원이 아직 납부되지 않았습니다. 납부기한: #{기한}. 확인 부탁드립니다.\n#{포털링크}");

  /** 저장된 설정 (없으면 기본값) */
  record Setting(
      String kind,
      String channel,
      String smsContent,
      String alimtalkTemplateCode,
      String alimtalkContent,
      boolean customized) {

    /** 발송 방법에 맞는 문구 */
    String content() {
      return "ALIMTALK".equals(channel) ? alimtalkContent : smsContent;
    }
  }

  record View(
      List<Setting> settings,
      Map<String, List<String>> variables,
      Map<String, String> defaults,
      long pointBalance) {}

  record Save(
      @NotNull @Pattern(regexp = "SMS|ALIMTALK", message = "발송 방법을 선택하세요") String channel,
      @NotBlank(message = "문자 문구를 입력하세요") @Size(max = 1000) String smsContent,
      @Size(max = 60) String alimtalkTemplateCode,
      @Size(max = 1000) String alimtalkContent) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  BillingMessages(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping("/api/v1/academy/settings/billing-messages")
  @Transactional(readOnly = true)
  View get() {
    guard.read(Permission.BILLING_READ);
    return view();
  }

  @PutMapping("/api/v1/academy/settings/billing-messages/{kind}")
  @Transactional
  View save(@PathVariable String kind, @Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.BILLING_WRITE);
    if (!VARIABLES.containsKey(kind)) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "알 수 없는 알림입니다: " + kind);
    }
    String alimtalk = blank(r.alimtalkContent()) ? null : r.alimtalkContent().strip();
    String code = blank(r.alimtalkTemplateCode()) ? null : r.alimtalkTemplateCode().strip();
    checkVariables(kind, r.smsContent());
    if (alimtalk != null) {
      checkVariables(kind, alimtalk);
    }
    if ("ALIMTALK".equals(r.channel()) && (code == null || alimtalk == null)) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "카카오 알림톡은 승인받은 템플릿 코드와 본문을 모두 입력해야 합니다.");
    }
    jdbc.sql(
            """
            insert into billing_message_setting (tenant_id, kind, channel, sms_content, alimtalk_template_code, alimtalk_content,
                                                 updated_by, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, now())
            on conflict (tenant_id, kind) do update set channel = excluded.channel, sms_content = excluded.sms_content,
                   alimtalk_template_code = excluded.alimtalk_template_code, alimtalk_content = excluded.alimtalk_content,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(
            user.tenantId(),
            kind,
            r.channel(),
            r.smsContent().strip(),
            code,
            alimtalk,
            user.userId())
        .update();
    return view();
  }

  /** 학원 트랜잭션 안에서 부른다 */
  Setting load(String kind) {
    return jdbc.sql(
            "select channel, sms_content, alimtalk_template_code, alimtalk_content from billing_message_setting where kind = ?")
        .param(kind)
        .query(
            (rs, i) ->
                new Setting(
                    kind, rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), true))
        .optional()
        .orElse(new Setting(kind, "SMS", DEFAULTS.get(kind), null, null, false));
  }

  long balance() {
    return jdbc.sql(
            "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
        .query(Long.class)
        .single();
  }

  private View view() {
    return new View(
        List.of(load(INVOICE_SEND), load(INVOICE_REMIND)), VARIABLES, DEFAULTS, balance());
  }

  private static void checkVariables(String kind, String content) {
    Set<String> unknown = new LinkedHashSet<>(TemplateText.variables(content));
    unknown.removeAll(VARIABLES.get(kind));
    if (!unknown.isEmpty()) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          "쓸 수 없는 변수입니다: "
              + String.join(", ", unknown.stream().map(v -> "#{" + v + "}").toList())
              + " (사용 가능: "
              + String.join(", ", VARIABLES.get(kind).stream().map(v -> "#{" + v + "}").toList())
              + ")");
    }
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
