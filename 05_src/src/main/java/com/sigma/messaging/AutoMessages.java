package com.sigma.messaging;

import com.sigma.messaging.vendor.Alimtalk;
import com.sigma.shared.crypto.PiiCipher;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자동 발송 (등하원 알림 등, FR-AC-042·102). 다른 모듈이 학원 트랜잭션 안에서 부른다(앱 롤·RLS).
 *
 * <p>발송 큐(message_send, trigger_type=AUTO)에 1건을 넣고 1포인트를 차감한다. 실제 발송은 MessageDispatcher가 몇 초 안에
 * 처리하며, 실패하면 포인트를 돌려준다. 학원이 문자 발송 방식을 '학원 휴대폰'으로 정했으면 문자(SMS·LMS)는 학원 휴대폰(Sigma 문자 앱)으로 보내고 포인트를
 * 차감하지 않는다.
 */
@Component
public class AutoMessages {

  private static final JsonMapper JSON = JsonMapper.shared();

  public enum Channel {
    SMS,
    ALIMTALK
  }

  /**
   * @param phone 숫자만
   */
  public record Recipient(UUID studentId, UUID guardianId, String phone, String phoneHash) {}

  /**
   * @param channel 문자 또는 알림톡
   * @param alimtalkTemplateCode 알림톡일 때 카카오 승인 템플릿 코드
   * @param content 템플릿 본문 (#{변수} 포함). 알림톡은 승인된 본문과 같아야 한다
   */
  public record Request(
      String eventCode,
      Channel channel,
      String alimtalkTemplateCode,
      String title,
      String targetLabel,
      String content,
      Map<String, String> variables,
      Recipient recipient) {}

  /**
   * @param sendId 큐에 넣었으면 발송 요청 ID, 아니면 null
   * @param skipReason 넣지 못한 사유 (포인트 부족 등)
   */
  public record Result(UUID sendId, String skipReason) {

    public boolean queued() {
      return sendId != null;
    }
  }

  private final JdbcClient jdbc;
  private final PiiCipher cipher;
  private final MessagePricing pricing;

  AutoMessages(DataSource dataSource, PiiCipher cipher, MessagePricing pricing) {
    this.jdbc = JdbcClient.create(dataSource);
    this.cipher = cipher;
    this.pricing = pricing;
  }

  /** 호출자의 학원 트랜잭션 안에서 실행해야 한다. */
  public Result enqueue(UUID tenantId, UUID requestedBy, Request r) {
    if (r.channel() == Channel.ALIMTALK
        && (r.alimtalkTemplateCode() == null || r.alimtalkTemplateCode().isBlank())) {
      return new Result(null, "알림톡 템플릿 코드가 설정되지 않았습니다 (학원 설정 > 등하원 알림)");
    }
    if (r.channel() == Channel.ALIMTALK) {
      String blocked = pricing.alimtalkBlocked();
      if (blocked != null) {
        return new Result(null, blocked);
      }
    }
    Map<String, String> used = new LinkedHashMap<>();
    for (String name : TemplateText.variables(r.content())) {
      used.put(name, r.variables().getOrDefault(name, ""));
    }
    String rendered = TemplateText.render(r.content(), used);
    String channel =
        r.channel() == Channel.ALIMTALK ? "ALIMTALK" : Alimtalk.fallbackType(rendered); // SMS·LMS

    boolean device = r.channel() == Channel.SMS && smsViaDevice();
    // 1건당 차감 포인트 (운영 콘솔 > 메시지 포인트). 학원 휴대폰 문자는 0
    int unit = device ? 0 : pricing.unit(channel);
    long balance = 0;
    if (unit > 0) {
      jdbc.sql("select pg_advisory_xact_lock(hashtext(?))")
          .param("points:" + tenantId)
          .query()
          .listOfRows();
      balance =
          jdbc.sql(
                  "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
              .query(Long.class)
              .single();
      if (balance < unit) {
        return new Result(null, "메시지 포인트가 부족합니다 (필요 " + unit + "P, 잔액 " + balance + "P)");
      }
    }
    UUID sendId =
        jdbc.sql(
                """
                insert into message_send (tenant_id, channel, trigger_type, event_code, is_ad, content, status, total_count,
                                          points_reserved, point_unit, requested_by, title, target_label, alimtalk_template_code, route)
                values (?, ?, 'AUTO', ?, false, ?, 'QUEUED', 1, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                tenantId,
                channel,
                r.eventCode(),
                r.content(),
                unit,
                unit,
                requestedBy,
                r.title(),
                r.targetLabel(),
                r.channel() == Channel.ALIMTALK ? r.alimtalkTemplateCode().strip() : null,
                device ? "DEVICE" : "VENDOR")
            .query(UUID.class)
            .single();
    Recipient to = r.recipient();
    jdbc.sql(
            """
            insert into message_recipient (tenant_id, message_send_id, guardian_id, student_id, phone_enc, phone_hash, rendered_content, template_params)
            values (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
            """)
        .params(
            tenantId,
            sendId,
            to.guardianId(),
            to.studentId(),
            cipher.encrypt(to.phone()),
            to.phoneHash(),
            rendered,
            JSON.writeValueAsString(used))
        .update();
    if (unit > 0) {
      jdbc.sql(
              "insert into message_point_ledger (tenant_id, type, amount, balance_after, ref_type, ref_id, memo) values (?, 'USE', ?, ?, 'MESSAGE_SEND', ?, ?)")
          .params(tenantId, -unit, balance - unit, sendId, r.title())
          .update();
    }
    return new Result(sendId, null);
  }

  /** 문자 발송 방식을 '학원 휴대폰'으로 정했고 사용 중인 휴대폰이 한 대 이상 있으면 true (없으면 대행사로 보낸다. 학원 트랜잭션 안, RLS) */
  public boolean smsViaDevice() {
    return jdbc.sql(
            """
            select exists (select 1 from tenant_sms_device_setting where sms_route = 'DEVICE')
               and exists (select 1 from sms_device where enabled)
            """)
        .query(Boolean.class)
        .single();
  }
}
