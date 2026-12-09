package com.sigma.messaging.dispatch;

import com.sigma.messaging.platform.MessagingSettings;
import com.sigma.messaging.vendor.Alimtalk;
import com.sigma.messaging.vendor.AlimtalkSender;
import com.sigma.messaging.vendor.Sms;
import com.sigma.messaging.vendor.SmsSender;
import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 발송 큐 처리기. 예약 시각이 된 발송 요청(QUEUED)을 가져와 대행사로 보내고 수신자별 결과를 기록한다.
 *
 * <ul>
 *   <li>여러 서버가 동시에 돌아도 같은 요청을 두 번 보내지 않도록 {@code FOR UPDATE SKIP LOCKED}로 가져간다
 *   <li>대행사 접속 실패 등 일시 오류는 1분 뒤 최대 3회까지 다시 시도한다
 *   <li>실패한 수신자 수만큼 메시지 포인트를 돌려준다
 *   <li>채널이 SMS·LMS면 문자로, ALIMTALK이면 알림톡으로 보낸다 (등하원 알림 등 자동 발송은 템플릿 코드를 요청에 직접 둔다)
 *   <li>경로가 DEVICE(학원 휴대폰)인 문자는 SENDING으로만 바꿔 두고, 휴대폰 앱이 {@link SmsDeviceQueue}로 가져가 보낸다
 * </ul>
 */
@Component
public class MessageDispatcher {

  private static final Logger log = LoggerFactory.getLogger(MessageDispatcher.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final int MAX_ATTEMPTS = 3;

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final MessagingSettings settings;
  private final AlimtalkSender sender;
  private final SmsSender smsSender;
  private final SmsDeviceQueue deviceQueue;

  MessageDispatcher(
      PlatformDb db,
      PiiCipher cipher,
      MessagingSettings settings,
      AlimtalkSender sender,
      SmsSender smsSender,
      SmsDeviceQueue deviceQueue) {
    this.db = db;
    this.cipher = cipher;
    this.settings = settings;
    this.sender = sender;
    this.smsSender = smsSender;
    this.deviceQueue = deviceQueue;
  }

  /** 운영 환경 스케줄 (sigma.messaging.dispatcher.enabled=false면 꺼진다. 테스트는 dispatchDue()를 직접 부른다) */
  @Component
  @ConditionalOnProperty(
      name = "sigma.messaging.dispatcher.enabled",
      havingValue = "true",
      matchIfMissing = true)
  static class Schedule {
    private final MessageDispatcher dispatcher;

    Schedule(MessageDispatcher dispatcher) {
      this.dispatcher = dispatcher;
    }

    @Scheduled(
        fixedDelayString = "${sigma.messaging.dispatcher.interval-ms:5000}",
        initialDelay = 10000)
    void run() {
      try {
        dispatcher.dispatchDue();
      } catch (RuntimeException ex) {
        log.error("발송 큐 처리 중 오류", ex);
      }
    }
  }

  /**
   * @return 처리한 발송 요청 수
   */
  public int dispatchDue() {
    List<UUID> claimed =
        db.jdbc()
            .sql(
                """
                update message_send set status = 'SENDING', started_at = now(), attempts = attempts + 1
                 where id in (select id from message_send
                               where status = 'QUEUED' and coalesce(scheduled_at, created_at) <= now()
                               order by coalesce(scheduled_at, created_at)
                               limit 5 for update skip locked)
                returning id
                """)
            .query(UUID.class)
            .list();
    for (UUID id : claimed) {
      process(id);
    }
    deviceQueue.expireStale();
    return claimed.size();
  }

  private void process(UUID sendId) {
    Map<String, Object> send =
        db.jdbc()
            .sql(
                """
                select s.tenant_id, s.attempts, s.title, s.channel, s.route,
                       coalesce(s.alimtalk_template_code, t.alimtalk_template_code) as alimtalk_template_code
                  from message_send s left join message_template t on t.id = s.template_id
                 where s.id = ?
                """)
            .param(sendId)
            .query()
            .singleRow();
    UUID tenantId = (UUID) send.get("tenant_id");
    String templateCode = (String) send.get("alimtalk_template_code");
    boolean sms = !"ALIMTALK".equals(send.get("channel"));
    if (sms && "DEVICE".equals(send.get("route"))) {
      // 학원 휴대폰이 가져가 보낸다 (결과 보고 시 SmsDeviceQueue가 마무리)
      db.jdbc()
          .sql("update message_send set vendor = 'DEVICE' where id = ?")
          .param(sendId)
          .update();
      return;
    }
    if (!sms && (templateCode == null || templateCode.isBlank())) {
      finishAllFailed(sendId, tenantId, "알림톡 템플릿 코드가 없습니다");
      return;
    }
    StringBuilder reason = new StringBuilder();
    var resolved =
        sms ? Optional.<MessagingSettings.Resolved>empty() : settings.resolve(tenantId, reason);
    var smsCredentials = sms ? settings.resolveSms(reason) : Optional.<Sms.Credentials>empty();
    if (sms ? smsCredentials.isEmpty() : resolved.isEmpty()) {
      finishAllFailed(sendId, tenantId, reason.toString());
      return;
    }
    String vendorName =
        sms ? smsCredentials.get().vendor().name() : resolved.get().credentials().vendor().name();

    List<Map<String, Object>> rows =
        db.jdbc()
            .sql(
                "select id, phone_enc, rendered_content, template_params::text as params from message_recipient where message_send_id = ? and status = 'PENDING' order by id")
            .param(sendId)
            .query()
            .listOfRows();
    List<UUID> ids = new ArrayList<>();
    List<Alimtalk.Message> messages = new ArrayList<>();
    for (Map<String, Object> r : rows) {
      ids.add((UUID) r.get("id"));
      messages.add(
          new Alimtalk.Message(
              cipher.decrypt((byte[]) r.get("phone_enc")).replaceAll("\\D", ""),
              params((String) r.get("params")),
              (String) r.get("rendered_content")));
    }

    List<AlimtalkSender.Batch> batches;
    try {
      if (sms) {
        Alimtalk.Result result =
            smsSender.send(
                smsCredentials.get(),
                messages.stream().map(m -> new Sms.Message(m.phone(), m.fallbackText())).toList());
        batches = List.of(new AlimtalkSender.Batch(result.requestId(), result));
      } else {
        batches =
            sender.send(resolved.get().credentials(), templateCode, messages, sendId.toString());
      }
    } catch (RuntimeException ex) {
      log.error("메시지 발송 중 오류: {}", sendId, ex);
      retryOrFail(
          sendId,
          tenantId,
          ((Number) send.get("attempts")).intValue(),
          "발송 중 오류: " + ex.getClass().getSimpleName());
      return;
    }
    // 요청 자체가 거절되고(접속 실패 등) 일부 재시도 여지가 있으면 다시 시도
    boolean allRequestsFailed = batches.stream().noneMatch(b -> b.result().requestOk());
    if (allRequestsFailed
        && ((Number) send.get("attempts")).intValue() < MAX_ATTEMPTS
        && batches.getFirst().result().errorMessage() != null
        && batches.getFirst().result().errorMessage().startsWith("대행사 접속 실패")) {
      retryOrFail(
          sendId,
          tenantId,
          ((Number) send.get("attempts")).intValue(),
          batches.getFirst().result().errorMessage());
      return;
    }

    int success = 0;
    int failed = 0;
    int offset = 0;
    String firstError = null;
    for (AlimtalkSender.Batch batch : batches) {
      for (Alimtalk.RecipientResult r : batch.result().recipients()) {
        UUID recipientId = ids.get(offset + r.index());
        if (r.accepted()) {
          success++;
        } else {
          failed++;
          if (firstError == null) {
            firstError =
                batch.result().errorMessage() != null
                    ? batch.result().errorMessage()
                    : r.code() + " " + r.message();
          }
        }
        db.jdbc()
            .sql(
                "update message_recipient set status = ?, result_code = ?, vendor_msg_id = ?, recipient_seq = ?, sent_at = now() where id = ?")
            .params(
                r.accepted() ? "SENT" : "FAILED",
                truncate(
                    r.code()
                        + (r.message() == null || r.message().isBlank() ? "" : " " + r.message()),
                    200),
                batch.requestId(),
                r.index() + 1,
                recipientId)
            .update();
      }
      offset += batch.result().recipients().size();
    }
    String status = failed == 0 ? "DONE" : success == 0 ? "FAILED" : "PARTIAL";
    final int ok = success;
    final int ng = failed;
    final String error = firstError;
    db.transaction()
        .executeWithoutResult(
            tx -> {
              db.jdbc()
                  .sql(
                      """
                      update message_send set status = ?, success_count = success_count + ?, fail_count = fail_count + ?,
                             points_used = points_used + ?, vendor = ?, vendor_request_id = ?, error_message = ?, completed_at = now()
                       where id = ?
                      """)
                  .params(
                      status,
                      ok,
                      ng,
                      ok * unitOf(sendId),
                      vendorName,
                      batches.getFirst().requestId(),
                      truncate(error, 500),
                      sendId)
                  .update();
              refund(tenantId, sendId, ng);
            });
    log.info("{} 발송 완료: {} 성공 {} 실패 {}", sms ? "문자" : "알림톡", sendId, ok, ng);
  }

  private void retryOrFail(UUID sendId, UUID tenantId, int attempts, String error) {
    if (attempts < MAX_ATTEMPTS) {
      db.jdbc()
          .sql(
              "update message_send set status = 'QUEUED', scheduled_at = now() + interval '1 minute', error_message = ? where id = ?")
          .params(truncate(error, 500), sendId)
          .update();
      log.warn("알림톡 발송 재시도 예약 ({}회): {} — {}", attempts, sendId, error);
    } else {
      finishAllFailed(sendId, tenantId, error);
    }
  }

  private void finishAllFailed(UUID sendId, UUID tenantId, String error) {
    db.transaction()
        .executeWithoutResult(
            tx -> {
              int count =
                  db.jdbc()
                      .sql(
                          "update message_recipient set status = 'FAILED', result_code = ? where message_send_id = ? and status = 'PENDING'")
                      .params(truncate(error, 200), sendId)
                      .update();
              db.jdbc()
                  .sql(
                      "update message_send set status = 'FAILED', fail_count = fail_count + ?, error_message = ?, completed_at = now() where id = ?")
                  .params(count, truncate(error, 500), sendId)
                  .update();
              refund(tenantId, sendId, count);
            });
    log.warn("알림톡 발송 실패: {} — {}", sendId, error);
  }

  /** 발송 당시 1건 단가. 포인트를 차감하지 않은 발송(학원 휴대폰 문자)은 0 */
  private int unitOf(UUID sendId) {
    return db.jdbc()
        .sql(
            "select case when points_reserved = 0 then 0 else point_unit end from message_send where id = ?")
        .param(sendId)
        .query(Integer.class)
        .single();
  }

  /** 실패한 수신자 수 × 발송 당시 1건 단가만큼 포인트 환원 */
  private void refund(UUID tenantId, UUID sendId, int count) {
    int points = count * unitOf(sendId);
    if (points <= 0) {
      return;
    }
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
    db.jdbc()
        .sql(
            "insert into message_point_ledger (tenant_id, type, amount, balance_after, ref_type, ref_id, memo) values (?, 'REFUND', ?, ?, 'MESSAGE_SEND', ?, '발송 실패 환원')")
        .params(tenantId, points, current + points, sendId)
        .update();
  }

  private static Map<String, String> params(String json) {
    Map<String, String> map = new LinkedHashMap<>();
    if (json == null) {
      return map;
    }
    JsonNode node = JSON.readTree(json);
    for (Map.Entry<String, JsonNode> e : node.properties()) {
      map.put(e.getKey(), e.getValue().asString(""));
    }
    return map;
  }

  private static String truncate(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
