package com.sigma.messaging.platform;

import com.sigma.messaging.TemplateText;
import com.sigma.messaging.vendor.Alimtalk;
import com.sigma.messaging.vendor.AlimtalkSender;
import com.sigma.messaging.vendor.Sms;
import com.sigma.messaging.vendor.SmsSender;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 — 메시지 발송 연동 (FR-PA-026, FR-PA-017).
 *
 * <ul>
 *   <li>/api/v1/platform/integrations/messaging : 대행사 키, 문자 발신번호, 공용 채널 (최고 관리자)
 *   <li>/api/v1/platform/integrations/messaging/test : 실제 알림톡 테스트 발송
 *   <li>/api/v1/platform/integrations/channels : 학원별 카카오톡 채널
 *   <li>/api/v1/platform/tenants/{id}/message-points : 메시지 포인트 충전·조정
 * </ul>
 */
@RestController
class MessagingAdminController {

  record MaskedSecret(boolean configured, String last4, Instant updatedAt) {}

  record MessagingView(
      String vendor,
      String apiKey,
      MaskedSecret apiSecret,
      String smsSenderNumber,
      String sharedChannelId,
      MaskedSecret sharedSenderKey,
      boolean smsFallback,
      String smsAppKey,
      MaskedSecret smsSecret,
      String webhookUrl,
      String status,
      Instant lastTestedAt,
      String lastTestMessage) {}

  record SaveMessaging(
      @Pattern(regexp = "NHN_CLOUD|SOLAPI|ALIGO", message = "지원하는 대행사는 NHN Cloud, 솔라피, 알리고입니다")
          String vendor,
      @Size(max = 200) String apiKey,
      @Size(max = 300) String apiSecret,
      @Pattern(
              regexp = "^$|^(0\\d{1,2}-?\\d{3,4}-?\\d{4}|1\\d{3}-?\\d{4})$",
              message = "문자 발신번호 형식이 올바르지 않습니다")
          String smsSenderNumber,
      @Size(max = 60) String sharedChannelId,
      @Size(max = 300) String sharedSenderKey,
      Boolean smsFallback,
      @Size(max = 200) String smsAppKey,
      @Size(max = 300) String smsSecret) {}

  record TestSms(
      @NotBlank @Pattern(regexp = "^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다")
          String phone,
      @NotBlank(message = "보낼 내용을 입력하세요") @Size(max = 1000) String text) {}

  record TestSend(
      @NotBlank @Pattern(regexp = "^01\\d-?\\d{3,4}-?\\d{4}$", message = "휴대폰 번호 형식이 아닙니다")
          String phone,
      @NotBlank(message = "카카오에서 승인된 템플릿 코드를 입력하세요") @Size(max = 60) String templateCode,
      @Size(max = 1000) String templateContent,
      Map<String, String> variables) {}

  record TestResult(boolean ok, String message, String requestId) {}

  record ChannelView(
      UUID tenantId,
      String tenantName,
      String planCode,
      String channelId,
      MaskedSecret senderKey,
      String status,
      boolean useSharedChannel,
      long pointBalance) {}

  record SaveChannel(
      @Size(max = 60) String channelId,
      @Size(max = 300) String senderKey,
      @Pattern(regexp = "CONNECTED|PENDING|NOT_REGISTERED|ERROR") String status,
      Boolean useSharedChannel) {}

  record ChargePoints(@Min(-1_000_000) @Max(1_000_000) long amount, @Size(max = 100) String memo) {}

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final AuditLogger audit;
  private final MessagingSettings settings;
  private final AlimtalkSender sender;
  private final SmsSender smsSender;
  private final String publicBaseUrl;

  MessagingAdminController(
      PlatformDb db,
      PiiCipher cipher,
      AuditLogger audit,
      MessagingSettings settings,
      AlimtalkSender sender,
      SmsSender smsSender,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.db = db;
    this.cipher = cipher;
    this.audit = audit;
    this.settings = settings;
    this.sender = sender;
    this.smsSender = smsSender;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  // ---------------------------------------------------------------------
  @GetMapping("/api/v1/platform/integrations/messaging")
  MessagingView get() {
    Map<String, Object> s =
        db.jdbc().sql("select * from messaging_setting where id = 1").query().singleRow();
    boolean configured = !((String) s.get("api_key")).isBlank() && s.get("api_secret_enc") != null;
    Boolean lastOk = (Boolean) s.get("last_test_ok");
    return new MessagingView(
        (String) s.get("vendor"),
        (String) s.get("api_key"),
        masked(s.get("api_secret_enc"), s.get("api_secret_last4"), s.get("api_secret_updated_at")),
        (String) s.get("sms_sender_number"),
        (String) s.get("shared_channel_id"),
        masked(
            s.get("shared_sender_key_enc"),
            s.get("shared_sender_key_last4"),
            s.get("shared_sender_key_updated_at")),
        (Boolean) s.get("sms_fallback"),
        (String) s.get("sms_app_key"),
        masked(s.get("sms_secret_enc"), s.get("sms_secret_last4"), s.get("sms_secret_updated_at")),
        publicBaseUrl + "/api/v1/webhooks/messages/" + ((String) s.get("vendor")).toLowerCase(),
        !configured ? "NOT_CONFIGURED" : Boolean.FALSE.equals(lastOk) ? "ERROR" : "CONNECTED",
        instant(s.get("last_tested_at")),
        (String) s.get("last_test_message"));
  }

  @PutMapping("/api/v1/platform/integrations/messaging")
  MessagingView save(@Valid @RequestBody SaveMessaging r) {
    CurrentUser user = CurrentUser.require();
    List<String> changed =
        new ArrayList<>(
            List.of(
                "vendor",
                "apiKey",
                "smsSenderNumber",
                "sharedChannelId",
                "smsFallback",
                "smsAppKey"));
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      "update messaging_setting set vendor = ?, api_key = ?, sms_sender_number = ?, shared_channel_id = ?, sms_fallback = ?, sms_app_key = ?, updated_by = ?, updated_at = now() where id = 1")
                  .params(
                      r.vendor() == null ? "NHN_CLOUD" : r.vendor(),
                      nz(r.apiKey()),
                      nz(r.smsSenderNumber()),
                      nz(r.sharedChannelId()),
                      !Boolean.FALSE.equals(r.smsFallback()),
                      nz(r.smsAppKey()),
                      user.userId())
                  .update();
              if (hasValue(r.apiSecret())) {
                db.jdbc()
                    .sql(
                        "update messaging_setting set api_secret_enc = ?, api_secret_last4 = ?, api_secret_updated_at = now() where id = 1")
                    .params(cipher.encrypt(r.apiSecret().strip()), last4(r.apiSecret().strip()))
                    .update();
                changed.add("apiSecret");
              }
              if (hasValue(r.smsSecret())) {
                db.jdbc()
                    .sql(
                        "update messaging_setting set sms_secret_enc = ?, sms_secret_last4 = ?, sms_secret_updated_at = now() where id = 1")
                    .params(cipher.encrypt(r.smsSecret().strip()), last4(r.smsSecret().strip()))
                    .update();
                changed.add("smsSecret");
              }
              if (hasValue(r.sharedSenderKey())) {
                db.jdbc()
                    .sql(
                        "update messaging_setting set shared_sender_key_enc = ?, shared_sender_key_last4 = ?, shared_sender_key_updated_at = now() where id = 1")
                    .params(
                        cipher.encrypt(r.sharedSenderKey().strip()),
                        last4(r.sharedSenderKey().strip()))
                    .update();
                changed.add("sharedSenderKey");
              }
            });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "INTEGRATION_CHANGE",
        "MESSAGING",
        null,
        Map.of("vendor", String.valueOf(r.vendor()), "changed", changed));
    return get();
  }

  /** 공용 채널로 실제 알림톡을 1건 보낸다. 템플릿은 카카오 심사를 통과한 것이어야 한다. */
  @PostMapping("/api/v1/platform/integrations/messaging/test")
  TestResult test(@Valid @RequestBody TestSend r) {
    CurrentUser user = CurrentUser.require();
    StringBuilder reason = new StringBuilder();
    var resolved = settings.resolve(null, reason);
    TestResult result;
    if (resolved.isEmpty()) {
      result = new TestResult(false, reason.toString(), null);
    } else {
      Map<String, String> vars = r.variables() == null ? Map.of() : r.variables();
      String fallback =
          r.templateContent() == null || r.templateContent().isBlank()
              ? null
              : TemplateText.render(r.templateContent(), vars);
      var batches =
          sender.send(
              resolved.get().credentials(),
              r.templateCode().strip(),
              List.of(new Alimtalk.Message(r.phone().replaceAll("\\D", ""), vars, fallback)),
              null);
      Alimtalk.Result res = batches.getFirst().result();
      var one = res.recipients().getFirst();
      result =
          one.accepted()
              ? new TestResult(
                  true,
                  "대행사 접수 완료 (요청 ID " + res.requestId() + ") — 휴대폰에서 수신을 확인하세요",
                  res.requestId())
              : new TestResult(
                  false,
                  res.errorMessage() != null
                      ? res.errorMessage()
                      : "실패 " + one.code() + ": " + one.message(),
                  res.requestId());
    }
    db.jdbc()
        .sql(
            "update messaging_setting set last_tested_at = now(), last_test_ok = ?, last_test_message = ? where id = 1")
        .params(result.ok(), result.message())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "MESSAGING_TEST",
        "MESSAGING",
        null,
        Map.of("ok", result.ok()));
    return result;
  }

  /** 문자(SMS·LMS)를 1건 보낸다. 발신번호는 대행사에 사전 등록된 번호여야 한다. */
  @PostMapping("/api/v1/platform/integrations/messaging/test-sms")
  TestResult testSms(@Valid @RequestBody TestSms r) {
    CurrentUser user = CurrentUser.require();
    StringBuilder reason = new StringBuilder();
    var credentials = settings.resolveSms(reason);
    TestResult result;
    if (credentials.isEmpty()) {
      result = new TestResult(false, reason.toString(), null);
    } else {
      Alimtalk.Result res =
          smsSender.send(
              credentials.get(),
              List.of(new Sms.Message(r.phone().replaceAll("\\D", ""), r.text().strip())));
      var one = res.recipients().getFirst();
      result =
          one.accepted()
              ? new TestResult(
                  true,
                  "문자 접수 완료 (요청 ID " + res.requestId() + ") — 휴대폰에서 수신을 확인하세요",
                  res.requestId())
              : new TestResult(
                  false,
                  res.errorMessage() != null
                      ? res.errorMessage()
                      : "실패 " + one.code() + ": " + one.message(),
                  res.requestId());
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "MESSAGING_TEST_SMS",
        "MESSAGING",
        null,
        Map.of("ok", result.ok()));
    return result;
  }

  // ---------------------------------------------------------------------
  @GetMapping("/api/v1/platform/integrations/channels")
  List<ChannelView> channels() {
    return db.jdbc()
        .sql(
            """
            select t.id, t.name, p.code as plan_code, c.channel_id, c.sender_key_enc is not null as has_key, c.sender_key_last4,
                   c.sender_key_updated_at, coalesce(c.status, 'NOT_REGISTERED') as status, coalesce(c.use_shared_channel, true) as use_shared,
                   coalesce((select balance_after from message_point_ledger l where l.tenant_id = t.id order by created_at desc, id desc limit 1), 0) as balance
              from tenant t
              left join tenant_messaging_channel c on c.tenant_id = t.id
              left join subscription s on s.tenant_id = t.id and s.status <> 'CANCELED'
              left join plan p on p.id = s.plan_id
             where t.status <> 'CANCELED'
             order by t.name
            """)
        .query(
            (rs, i) ->
                new ChannelView(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("plan_code"),
                    rs.getString("channel_id"),
                    new MaskedSecret(
                        rs.getBoolean("has_key"),
                        rs.getString("sender_key_last4"),
                        instant(rs.getTimestamp("sender_key_updated_at"))),
                    rs.getString("status"),
                    rs.getBoolean("use_shared"),
                    rs.getLong("balance")))
        .list();
  }

  @PutMapping("/api/v1/platform/integrations/channels/{tenantId}")
  void saveChannel(@PathVariable UUID tenantId, @Valid @RequestBody SaveChannel r) {
    CurrentUser user = CurrentUser.require();
    boolean newKey = hasValue(r.senderKey());
    boolean hasKey =
        newKey
            || db.jdbc()
                .sql(
                    "select coalesce((select sender_key_enc is not null from tenant_messaging_channel where tenant_id = ?), false)")
                .param(tenantId)
                .query(Boolean.class)
                .single();
    if ("CONNECTED".equals(r.status()) && (!hasValue(r.channelId()) || !hasKey)) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "연결됨으로 두려면 채널 ID와 발신 프로필 키가 모두 필요합니다.");
    }
    db.transaction()
        .executeWithoutResult(
            status -> {
              db.jdbc()
                  .sql(
                      """
                      insert into tenant_messaging_channel (tenant_id, channel_id, status, use_shared_channel, updated_by, updated_at)
                      values (?, ?, ?, ?, ?, now())
                      on conflict (tenant_id) do update set channel_id = excluded.channel_id, status = excluded.status,
                        use_shared_channel = excluded.use_shared_channel, updated_by = excluded.updated_by, updated_at = now()
                      """)
                  .params(
                      tenantId,
                      hasValue(r.channelId()) ? r.channelId().strip() : null,
                      r.status() == null ? "NOT_REGISTERED" : r.status(),
                      !Boolean.FALSE.equals(r.useSharedChannel()),
                      user.userId())
                  .update();
              if (newKey) {
                db.jdbc()
                    .sql(
                        "update tenant_messaging_channel set sender_key_enc = ?, sender_key_last4 = ?, sender_key_updated_at = now() where tenant_id = ?")
                    .params(
                        cipher.encrypt(r.senderKey().strip()),
                        last4(r.senderKey().strip()),
                        tenantId)
                    .update();
              }
            });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "INTEGRATION_CHANGE",
        "TENANT_CHANNEL",
        tenantId,
        Map.of("status", String.valueOf(r.status()), "senderKeyReplaced", newKey));
  }

  /** 메시지 포인트 충전(+)·차감(-) (FR-PA-017). 잔액은 0 아래로 내려갈 수 없다. 최고 관리자·재무만 가능 */
  @PreAuthorize("hasAnyRole('OP_SUPER_ADMIN', 'OP_FINANCE')")
  @PostMapping("/api/v1/platform/tenants/{tenantId}/message-points")
  Map<String, Long> charge(@PathVariable UUID tenantId, @Valid @RequestBody ChargePoints r) {
    CurrentUser user = CurrentUser.require();
    long balance =
        db.transaction()
            .execute(
                status -> {
                  db.jdbc()
                      .sql("select pg_advisory_xact_lock(hashtext(?))")
                      .param("points:" + tenantId)
                      .query()
                      .listOfRows();
                  long current =
                      db.jdbc()
                          .sql(
                              "select coalesce((select balance_after from message_point_ledger where tenant_id = ? order by created_at desc, id desc limit 1), 0)")
                          .param(tenantId)
                          .query(Long.class)
                          .single();
                  long next = current + r.amount();
                  if (next < 0) {
                    throw new BusinessException(
                        ErrorCode.VALIDATION_FAILED, "잔액보다 많이 차감할 수 없습니다. 현재 잔액 " + current + "P");
                  }
                  db.jdbc()
                      .sql(
                          "insert into message_point_ledger (tenant_id, type, amount, balance_after, memo) values (?, ?, ?, ?, ?)")
                      .params(
                          tenantId,
                          r.amount() >= 0 ? "CHARGE" : "USE",
                          r.amount(),
                          next,
                          r.memo() == null ? "운영자 조정" : r.memo())
                      .update();
                  return next;
                });
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        tenantId,
        "MESSAGE_POINT_CHARGE",
        "TENANT",
        tenantId,
        Map.of("amount", r.amount(), "balance", balance));
    return Map.of("balance", balance);
  }

  // ---------------------------------------------------------------------
  private static MaskedSecret masked(Object enc, Object last4, Object updatedAt) {
    return new MaskedSecret(enc != null, (String) last4, instant(updatedAt));
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }

  private static boolean hasValue(String s) {
    return s != null && !s.isBlank();
  }

  private static String nz(String s) {
    return s == null ? "" : s.strip();
  }

  private static String last4(String secret) {
    return secret.length() <= 4 ? "" : secret.substring(secret.length() - 4);
  }
}
