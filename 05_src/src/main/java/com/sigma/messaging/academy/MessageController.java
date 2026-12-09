package com.sigma.messaging.academy;

import com.sigma.messaging.AutoMessages;
import com.sigma.messaging.MessagePricing;
import com.sigma.messaging.TemplateText;
import com.sigma.messaging.vendor.Alimtalk;
import com.sigma.shared.crypto.Masking;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.crypto.PiiHasher;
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
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 학원 — 알림톡 템플릿·문자·알림톡 발송·이력·포인트 (FR-AC-070~072). 앱 롤(RLS)로만 접근한다.
 *
 * <p>발송 요청은 큐(message_send QUEUED)에 넣고 즉시 응답한다. 실제 발송은 MessageDispatcher가 몇 초 안에 처리한다. 1건 = 1포인트를
 * 요청 시 차감하고, 실패한 건은 처리 후 돌려준다. 알림톡은 광고성 내용을 보낼 수 없다(카카오 정책).
 *
 * <p>문자(SMS·LMS)는 템플릿 없이 내용을 직접 쓴다. 학원이 문자 발송 방식을 '학원 휴대폰'으로 정했으면 학원 휴대폰(Sigma 문자 앱)이 보내고 포인트를 차감하지
 * 않는다. 광고성 문자는 보내지 않는다(정보성 안내만).
 */
@RestController
@RequestMapping("/api/v1/academy")
class MessageController {

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final int MAX_DIRECT_PHONES = 1000;
  private static final int MAX_LMS_BYTES = 2000;

  record Template(
      UUID id, String name, String content, String alimtalkTemplateCode, List<String> variables) {}

  record SaveTemplate(
      @NotBlank(message = "템플릿 이름을 입력하세요") @Size(max = 60) String name,
      @NotBlank(message = "카카오 심사를 받은 템플릿 본문을 그대로 입력하세요") @Size(max = 1000) String content,
      @NotBlank(message = "대행사에 등록된 템플릿 코드를 입력하세요") @Size(max = 60) String alimtalkTemplateCode) {}

  record Recipients(
      @NotNull @Pattern(regexp = "ALL_GUARDIANS|STUDENTS|PHONES") String scope,
      List<UUID> studentIds,
      List<String> phones) {}

  /**
   * @param channel ALIMTALK(기본, templateId 필수) 또는 SMS(content 필수, 90byte 넘으면 LMS)
   */
  record SendRequest(
      @Pattern(regexp = "ALIMTALK|SMS", message = "발송 방식을 선택하세요") String channel,
      UUID templateId,
      @Size(max = 2000) String content,
      @Size(max = 100) String title,
      Map<String, String> variables,
      @NotNull @Valid Recipients recipients,
      Instant scheduledAt) {}

  /**
   * @param route 문자일 때 VENDOR(대행사, 포인트 차감) 또는 DEVICE(학원 휴대폰, 차감 없음). 알림톡은 null
   */
  record Estimate(
      int recipients,
      int excluded,
      long points,
      long balance,
      String blockedReason,
      String route) {}

  record SendSummary(
      UUID id, String status, int totalCount, long pointsReserved, Instant scheduledAt) {}

  record HistoryRow(
      UUID id,
      String title,
      String targetLabel,
      String status,
      int total,
      int success,
      int fail,
      long points,
      Instant createdAt,
      Instant scheduledAt,
      Instant completedAt,
      String errorMessage,
      String requester,
      String channel,
      String preview,
      boolean resendable,
      UUID resentId) {}

  /**
   * 수신자별 결과. content는 변수(학생명 등)를 채운 실제 발송 문구
   *
   * @param fallbackSms 알림톡 실패로 문자로 대신 보냄
   */
  record RecipientRow(
      String name,
      String phone,
      String status,
      String resultCode,
      Instant sentAt,
      String content,
      boolean fallbackSms) {}

  /** 발송 상세: 보낸 문구 원문(변수 채우기 전)과 발송 정보 */
  record SendDetail(
      UUID id,
      String title,
      String targetLabel,
      String channel,
      String route,
      String triggerType,
      String eventCode,
      boolean ad,
      String alimtalkTemplateCode,
      String content,
      Instant createdAt,
      Instant scheduledAt,
      Instant completedAt,
      String requester) {}

  /**
   * @param prices 1건당 차감 포인트 (ALIMTALK·SMS·LMS, 운영 콘솔에서 정한다)
   */
  record Points(long balance, List<Map<String, Object>> recent, Map<String, Integer> prices) {}

  private record Target(
      UUID studentId, UUID guardianId, String name, String phone, String phoneHash) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final PiiCipher cipher;
  private final PiiHasher hasher;
  private final AutoMessages autoMessages;
  private final MessagePricing pricing;

  MessageController(
      DataSource dataSource,
      AccessGuard guard,
      PiiCipher cipher,
      PiiHasher hasher,
      AutoMessages autoMessages,
      MessagePricing pricing) {
    this.pricing = pricing;
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.cipher = cipher;
    this.hasher = hasher;
    this.autoMessages = autoMessages;
  }

  // =====================================================================
  // 템플릿
  // =====================================================================
  @GetMapping("/message-templates")
  @Transactional(readOnly = true)
  List<Template> templates() {
    guard.read(Permission.MESSAGE_READ);
    return jdbc.sql(
            "select id, name, content, alimtalk_template_code from message_template where channel = 'ALIMTALK' order by name")
        .query(
            (rs, i) ->
                new Template(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getString("content"),
                    rs.getString("alimtalk_template_code"),
                    List.copyOf(TemplateText.variables(rs.getString("content")))))
        .list();
  }

  @PostMapping("/message-templates")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  Template createTemplate(@Valid @RequestBody SaveTemplate r) {
    CurrentUser user = guard.write(Permission.MESSAGE_SEND);
    UUID id =
        jdbc.sql(
                "insert into message_template (tenant_id, channel, name, content, alimtalk_template_code) values (?, 'ALIMTALK', ?, ?, ?) returning id")
            .params(
                user.tenantId(), r.name().strip(), r.content(), r.alimtalkTemplateCode().strip())
            .query(UUID.class)
            .single();
    return new Template(
        id,
        r.name().strip(),
        r.content(),
        r.alimtalkTemplateCode().strip(),
        List.copyOf(TemplateText.variables(r.content())));
  }

  @PutMapping("/message-templates/{id}")
  @Transactional
  void updateTemplate(@PathVariable UUID id, @Valid @RequestBody SaveTemplate r) {
    guard.write(Permission.MESSAGE_SEND);
    int n =
        jdbc.sql(
                "update message_template set name = ?, content = ?, alimtalk_template_code = ?, updated_at = now() where id = ?")
            .params(r.name().strip(), r.content(), r.alimtalkTemplateCode().strip(), id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
  }

  @DeleteMapping("/message-templates/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void deleteTemplate(@PathVariable UUID id) {
    guard.write(Permission.MESSAGE_SEND);
    boolean used =
        jdbc.sql("select exists (select 1 from message_send where template_id = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (used) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "발송 이력이 있는 템플릿은 삭제할 수 없습니다.");
    }
    jdbc.sql("delete from message_template where id = ?").param(id).update();
  }

  // =====================================================================
  // 발송
  // =====================================================================
  @PostMapping("/message-sends/estimate")
  @Transactional(readOnly = true)
  Estimate estimate(@Valid @RequestBody SendRequest r) {
    guard.read(Permission.MESSAGE_SEND);
    var targets = resolveTargets(r.recipients());
    long balance = balance();
    boolean sms = isSms(r);
    boolean device = sms && autoMessages.smsViaDevice();
    // 문자는 원문 길이로 SMS·LMS를 어림한다 (변수를 채우면 LMS가 될 수 있다)
    String channel =
        sms ? Alimtalk.fallbackType(r.content() == null ? "" : r.content()) : "ALIMTALK";
    long points = device ? 0 : (long) targets.targets().size() * pricing.unit(channel);
    String blocked = sms ? null : pricing.alimtalkBlocked();
    return new Estimate(
        targets.targets().size(),
        targets.excluded(),
        points,
        balance,
        blocked != null ? "ALIMTALK_BLOCKED" : points > balance ? "INSUFFICIENT_POINTS" : null,
        sms ? (device ? "DEVICE" : "VENDOR") : null);
  }

  @PostMapping("/message-sends")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Transactional
  SendSummary send(@Valid @RequestBody SendRequest r) {
    CurrentUser user = guard.write(Permission.MESSAGE_SEND);
    UUID tenantId = user.tenantId();
    boolean sms = isSms(r);
    Map<String, Object> template;
    if (sms) {
      if (r.content() == null || r.content().isBlank()) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "문자 내용을 입력하세요.");
      }
      template = Map.of("name", "문자 발송", "content", r.content().strip());
    } else {
      if (r.templateId() == null) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "템플릿을 선택하세요.");
      }
      template =
          jdbc
              .sql(
                  "select name, content, alimtalk_template_code from message_template where id = ? and channel = 'ALIMTALK'")
              .param(r.templateId())
              .query()
              .listOfRows()
              .stream()
              .findFirst()
              .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "템플릿을 찾을 수 없습니다."));
    }
    if (!sms) {
      String blocked = pricing.alimtalkBlocked();
      if (blocked != null) {
        throw new BusinessException(ErrorCode.INVALID_STATE, blocked);
      }
    }
    if (r.scheduledAt() != null && r.scheduledAt().isBefore(Instant.now().minusSeconds(60))) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "예약 시각이 이미 지났습니다.");
    }
    var resolved = resolveTargets(r.recipients());
    List<Target> targets = resolved.targets();
    if (targets.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "받을 사람이 없습니다. 보호자 연락처를 확인하세요.");
    }
    String academyName =
        jdbc.sql("select name from tenant where id = ?")
            .param(tenantId)
            .query(String.class)
            .optional()
            .orElse("");

    String content = (String) template.get("content");
    // 받는 사람마다 변수를 채운 본문
    List<Map<String, String>> params = new ArrayList<>();
    List<String> rendered = new ArrayList<>();
    for (Target t : targets) {
      Map<String, String> vars =
          new LinkedHashMap<>(r.variables() == null ? Map.of() : r.variables());
      if (t.name() != null) {
        vars.putIfAbsent("학생명", t.name());
      }
      vars.putIfAbsent("학원명", academyName);
      Map<String, String> used = new LinkedHashMap<>();
      for (String name : TemplateText.variables(content)) {
        used.put(name, vars.getOrDefault(name, ""));
      }
      params.add(used);
      rendered.add(TemplateText.render(content, used));
    }
    String channel = "ALIMTALK";
    if (sms) {
      if (rendered.stream().anyMatch(t -> bytes(t) > MAX_LMS_BYTES)) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, "문자는 " + MAX_LMS_BYTES + "byte(한글 약 1,000자)까지 보낼 수 있습니다.");
      }
      // 한 명이라도 90byte를 넘으면 전체를 LMS로 보낸다
      channel =
          rendered.stream().anyMatch(t -> "LMS".equals(Alimtalk.fallbackType(t))) ? "LMS" : "SMS";
    }
    // 문자를 학원 휴대폰으로 보내면 포인트를 차감하지 않는다. 1건 단가는 운영 콘솔 > 메시지 포인트
    boolean device = sms && autoMessages.smsViaDevice();
    int unit = device ? 0 : pricing.unit(channel);
    int points = unit * targets.size();
    // 포인트 차감 (학원별 잠금으로 동시 발송 시에도 잔액이 맞게)
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("points:" + tenantId)
        .query()
        .listOfRows();
    long balance = balance();
    if (balance < points) {
      throw new BusinessException(
          ErrorCode.INSUFFICIENT_POINTS, "메시지 포인트가 부족합니다. 필요 " + points + "P, 잔액 " + balance + "P");
    }
    String title =
        r.title() == null || r.title().isBlank()
            ? (String) template.get("name")
            : r.title().strip();
    String label =
        switch (r.recipients().scope()) {
          case "ALL_GUARDIANS" -> "전체 재원생 보호자";
          case "STUDENTS" -> "선택 학생 보호자 (" + targets.size() + "명)";
          default -> "직접 입력 번호 (" + targets.size() + "명)";
        };
    UUID sendId =
        jdbc.sql(
                """
                insert into message_send (tenant_id, channel, trigger_type, template_id, is_ad, content, scheduled_at, status,
                                          total_count, points_reserved, point_unit, requested_by, title, target_label, route)
                values (?, ?, 'MANUAL', ?, false, ?, ?, 'QUEUED', ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                channel,
                sms ? null : r.templateId(),
                content,
                r.scheduledAt() == null
                    ? null
                    : OffsetDateTime.ofInstant(r.scheduledAt(), ZoneOffset.UTC),
                targets.size(),
                points,
                unit,
                user.memberId(),
                title,
                label,
                device ? "DEVICE" : "VENDOR")
            .query(UUID.class)
            .single();
    for (int i = 0; i < targets.size(); i++) {
      Target t = targets.get(i);
      jdbc.sql(
              """
              insert into message_recipient (tenant_id, message_send_id, guardian_id, student_id, phone_enc, phone_hash, rendered_content, template_params)
              values (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
              """)
          .params(
              tenantId,
              sendId,
              t.guardianId(),
              t.studentId(),
              cipher.encrypt(t.phone()),
              t.phoneHash(),
              rendered.get(i),
              JSON.writeValueAsString(params.get(i)))
          .update();
    }
    if (points > 0) {
      jdbc.sql(
              "insert into message_point_ledger (tenant_id, type, amount, balance_after, ref_type, ref_id, memo) values (?, 'USE', ?, ?, 'MESSAGE_SEND', ?, ?)")
          .params(tenantId, -points, balance - points, sendId, title)
          .update();
    }
    return new SendSummary(sendId, "QUEUED", targets.size(), points, r.scheduledAt());
  }

  @PostMapping("/message-sends/{id}/cancel")
  @Transactional
  void cancel(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.MESSAGE_SEND);
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("points:" + user.tenantId())
        .query()
        .listOfRows();
    // 차감한 포인트만 돌려준다 (학원 휴대폰 문자는 0)
    Integer total =
        jdbc.sql(
                "update message_send set status = 'CANCELED', completed_at = now() where id = ? and status = 'QUEUED' returning points_reserved")
            .param(id)
            .query(Integer.class)
            .optional()
            .orElse(null);
    if (total == null) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 발송이 시작되어 취소할 수 없습니다.");
    }
    jdbc.sql(
            "update message_recipient set status = 'FAILED', result_code = 'CANCELED' where message_send_id = ? and status = 'PENDING'")
        .param(id)
        .update();
    if (total == 0) {
      return;
    }
    long balance = balance();
    jdbc.sql(
            "insert into message_point_ledger (tenant_id, type, amount, balance_after, ref_type, ref_id, memo) values (?, 'REFUND', ?, ?, 'MESSAGE_SEND', ?, '예약 취소')")
        .params(user.tenantId(), total, balance + total, id)
        .update();
  }

  @GetMapping("/message-sends")
  @Transactional(readOnly = true)
  List<HistoryRow> history() {
    guard.read(Permission.MESSAGE_READ);
    return jdbc.sql(
            """
            select s.id, s.title, s.target_label, s.status, s.total_count, s.success_count, s.fail_count, s.points_reserved,
                   s.created_at, s.scheduled_at, s.completed_at, s.error_message, m.display_name, s.channel,
                   left(regexp_replace(s.content, '\\s+', ' ', 'g'), 80) as preview,
                   (select x.id from message_send x where x.resend_of = s.id) as resent_id,
                   exists (select 1 from message_recipient r where r.message_send_id = s.id and r.status = 'FAILED'
                             and coalesce(r.result_code, '') <> 'CANCELED') as has_failed
              from message_send s left join tenant_member m on m.id = s.requested_by
             order by s.created_at desc limit 200
            """)
        .query(
            (rs, i) ->
                new HistoryRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("title"),
                    rs.getString("target_label"),
                    rs.getString("status"),
                    rs.getInt("total_count"),
                    rs.getInt("success_count"),
                    rs.getInt("fail_count"),
                    rs.getLong("points_reserved"),
                    instant(rs.getTimestamp("created_at")),
                    instant(rs.getTimestamp("scheduled_at")),
                    instant(rs.getTimestamp("completed_at")),
                    rs.getString("error_message"),
                    rs.getString("display_name"),
                    rs.getString("channel"),
                    rs.getString("preview"),
                    rs.getBoolean("has_failed")
                        && rs.getObject("resent_id") == null
                        && ("FAILED".equals(rs.getString("status"))
                            || "PARTIAL".equals(rs.getString("status"))),
                    rs.getObject("resent_id", UUID.class)))
        .list();
  }

  /**
   * 실패한 수신자에게만 다시 보낸다 (같은 문구·같은 번호). 문자는 지금 학원의 문자 발송 방식(휴대폰·대행사)을 따르고, 대행사면 포인트를 차감한다. 한 발송은 한 번만
   * 재발송할 수 있다.
   */
  @PostMapping("/message-sends/{id}/resend")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Transactional
  SendSummary resend(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.MESSAGE_SEND);
    UUID tenantId = user.tenantId();
    jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
        .param("points:" + tenantId)
        .query()
        .listOfRows();
    Map<String, Object> orig =
        jdbc
            .sql("select * from message_send where id = ? for update")
            .param(id)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "발송 기록을 찾을 수 없습니다."));
    String status = (String) orig.get("status");
    if (!"FAILED".equals(status) && !"PARTIAL".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "발송이 끝나고 실패한 수신자가 있을 때만 다시 보낼 수 있습니다.");
    }
    boolean already =
        jdbc.sql("select exists (select 1 from message_send where resend_of = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (already) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 재발송했습니다. 재발송한 건의 결과를 확인하세요.");
    }
    List<Map<String, Object>> failed =
        jdbc.sql(
                """
                select guardian_id, student_id, phone_enc, phone_hash, rendered_content, template_params::text as params
                  from message_recipient
                 where message_send_id = ? and status = 'FAILED' and coalesce(result_code, '') <> 'CANCELED'
                 order by id
                """)
            .param(id)
            .query()
            .listOfRows();
    if (failed.isEmpty()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "다시 보낼 실패 수신자가 없습니다.");
    }
    String channel = (String) orig.get("channel");
    boolean sms = !"ALIMTALK".equals(channel);
    if (!sms) {
      String blocked = pricing.alimtalkBlocked();
      if (blocked != null) {
        throw new BusinessException(ErrorCode.INVALID_STATE, blocked);
      }
    }
    boolean device = sms && autoMessages.smsViaDevice();
    int unit = device ? 0 : pricing.unit(channel);
    int points = unit * failed.size();
    long balance = balance();
    if (balance < points) {
      throw new BusinessException(
          ErrorCode.INSUFFICIENT_POINTS, "메시지 포인트가 부족합니다. 필요 " + points + "P, 잔액 " + balance + "P");
    }
    String title = "재발송 · " + orig.get("title");
    UUID sendId =
        jdbc.sql(
                """
                insert into message_send (tenant_id, channel, trigger_type, event_code, template_id, is_ad, content, status,
                                          total_count, points_reserved, point_unit, requested_by, title, target_label,
                                          alimtalk_template_code, route, resend_of)
                values (?, ?, 'MANUAL', ?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                channel,
                orig.get("event_code"),
                orig.get("template_id"),
                orig.get("is_ad"),
                orig.get("content"),
                failed.size(),
                points,
                unit,
                user.memberId(),
                title.length() > 200 ? title.substring(0, 200) : title,
                "실패 " + failed.size() + "명 재발송",
                orig.get("alimtalk_template_code"),
                device ? "DEVICE" : "VENDOR",
                id)
            .query(UUID.class)
            .single();
    for (Map<String, Object> f : failed) {
      jdbc.sql(
              """
              insert into message_recipient (tenant_id, message_send_id, guardian_id, student_id, phone_enc, phone_hash, rendered_content, template_params)
              values (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
              """)
          .params(
              tenantId,
              sendId,
              f.get("guardian_id"),
              f.get("student_id"),
              f.get("phone_enc"),
              f.get("phone_hash"),
              f.get("rendered_content"),
              f.get("params"))
          .update();
    }
    if (points > 0) {
      jdbc.sql(
              "insert into message_point_ledger (tenant_id, type, amount, balance_after, ref_type, ref_id, memo) values (?, 'USE', ?, ?, 'MESSAGE_SEND', ?, ?)")
          .params(tenantId, -points, balance - points, sendId, title)
          .update();
    }
    return new SendSummary(sendId, "QUEUED", failed.size(), points, null);
  }

  @GetMapping("/message-sends/{id}")
  @Transactional(readOnly = true)
  SendDetail detail(@PathVariable UUID id) {
    guard.read(Permission.MESSAGE_READ);
    return jdbc.sql(
            """
            select s.id, s.title, s.target_label, s.channel, s.route, s.trigger_type, s.event_code, s.is_ad,
                   coalesce(s.alimtalk_template_code, t.alimtalk_template_code) as alimtalk_template_code,
                   s.content, s.created_at, s.scheduled_at, s.completed_at, m.display_name
              from message_send s left join tenant_member m on m.id = s.requested_by
              left join message_template t on t.id = s.template_id
             where s.id = ?
            """)
        .param(id)
        .query(
            (rs, i) ->
                new SendDetail(
                    rs.getObject("id", UUID.class),
                    rs.getString("title"),
                    rs.getString("target_label"),
                    rs.getString("channel"),
                    rs.getString("route"),
                    rs.getString("trigger_type"),
                    rs.getString("event_code"),
                    rs.getBoolean("is_ad"),
                    rs.getString("alimtalk_template_code"),
                    rs.getString("content"),
                    instant(rs.getTimestamp("created_at")),
                    instant(rs.getTimestamp("scheduled_at")),
                    instant(rs.getTimestamp("completed_at")),
                    rs.getString("display_name")))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "발송 기록을 찾을 수 없습니다."));
  }

  @GetMapping("/message-sends/{id}/recipients")
  @Transactional(readOnly = true)
  List<RecipientRow> recipients(@PathVariable UUID id) {
    guard.read(Permission.MESSAGE_READ);
    return jdbc.sql(
            """
            select st.name, r.phone_enc, r.status, r.result_code, r.sent_at, r.rendered_content, r.fallback_sms
              from message_recipient r left join student st on st.id = r.student_id
             where r.message_send_id = ? order by r.id
            """)
        .param(id)
        .query(
            (rs, i) ->
                new RecipientRow(
                    rs.getString("name"),
                    Masking.phone(cipher.decrypt(rs.getBytes("phone_enc"))),
                    rs.getString("status"),
                    rs.getString("result_code"),
                    instant(rs.getTimestamp("sent_at")),
                    rs.getString("rendered_content"),
                    rs.getBoolean("fallback_sms")))
        .list();
  }

  @GetMapping("/message-points")
  @Transactional(readOnly = true)
  Points points() {
    guard.read(Permission.MESSAGE_READ);
    List<Map<String, Object>> recent =
        jdbc
            .sql(
                "select type, amount, balance_after, memo, created_at from message_point_ledger order by created_at desc, id desc limit 20")
            .query()
            .listOfRows()
            .stream()
            .map(
                row -> {
                  Map<String, Object> m = new LinkedHashMap<>(row);
                  m.put("created_at", instant(row.get("created_at")));
                  return m;
                })
            .toList();
    return new Points(
        balance(),
        recent,
        Map.of(
            "ALIMTALK", pricing.unit("ALIMTALK"),
            "SMS", pricing.unit("SMS"),
            "LMS", pricing.unit("LMS")));
  }

  // =====================================================================
  private record Resolved(List<Target> targets, int excluded) {}

  /** 받는 사람: 학생별 기본 보호자 1명. 같은 번호는 1번만 보낸다. 정보성 수신을 거부한 보호자는 제외 */
  private Resolved resolveTargets(Recipients r) {
    List<Target> targets = new ArrayList<>();
    int excluded = 0;
    Map<String, Boolean> seen = new LinkedHashMap<>();
    if ("PHONES".equals(r.scope())) {
      List<String> phones = r.phones() == null ? List.of() : r.phones();
      if (phones.size() > MAX_DIRECT_PHONES) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, "직접 입력은 한 번에 " + MAX_DIRECT_PHONES + "명까지 가능합니다.");
      }
      for (String raw : phones) {
        String digits = raw == null ? "" : raw.replaceAll("\\D", "");
        if (!digits.matches("^01\\d{8,9}$")) {
          excluded++;
          continue;
        }
        String hash = hasher.hashPhone(digits);
        if (seen.putIfAbsent(hash, true) == null) {
          targets.add(new Target(null, null, null, digits, hash));
        }
      }
      return new Resolved(targets, excluded);
    }
    List<UUID> studentIds = r.studentIds() == null ? List.of() : r.studentIds();
    if ("STUDENTS".equals(r.scope()) && studentIds.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학생을 선택하세요.");
    }
    List<Map<String, Object>> rows =
        jdbc.sql(
                """
                select s.id as student_id, s.name, g.id as guardian_id, g.phone_enc, g.phone_hash, g.receive_info
                  from student s
                  left join lateral (select g.* from student_guardian sg join guardian g on g.id = sg.guardian_id
                                      where sg.student_id = s.id order by sg.is_primary desc limit 1) g on true
                 where s.status = 'ENROLLED' and (? or s.id = any(?))
                 order by s.student_no
                """)
            .params("ALL_GUARDIANS".equals(r.scope()), studentIds.toArray(new UUID[0]))
            .query()
            .listOfRows();
    for (Map<String, Object> row : rows) {
      if (row.get("phone_enc") == null || !Boolean.TRUE.equals(row.get("receive_info"))) {
        excluded++;
        continue;
      }
      String hash = (String) row.get("phone_hash");
      if (seen.putIfAbsent(hash, true) == null) {
        targets.add(
            new Target(
                (UUID) row.get("student_id"),
                (UUID) row.get("guardian_id"),
                (String) row.get("name"),
                cipher.decrypt((byte[]) row.get("phone_enc")).replaceAll("\\D", ""),
                hash));
      }
    }
    return new Resolved(targets, excluded);
  }

  private static boolean isSms(SendRequest r) {
    return "SMS".equals(r.channel());
  }

  private static int bytes(String text) {
    int n = 0;
    for (char c : text.toCharArray()) {
      n += c > 127 ? 2 : 1;
    }
    return n;
  }

  private long balance() {
    return jdbc.sql(
            "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
        .query(Long.class)
        .single();
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
