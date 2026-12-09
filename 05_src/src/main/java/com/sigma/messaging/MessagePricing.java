package com.sigma.messaging;

import com.sigma.messaging.vendor.Alimtalk;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 메시지 1건당 차감 포인트와 공용 알림톡 채널 사용 허용 여부. 운영 콘솔 > 메시지 포인트에서 정한다.
 *
 * <p>학원별 단가(tenant_messaging_channel.point_cost_*)가 있으면 그 값을, 없으면 기본 단가(message_point_price)를 쓴다.
 * 호출자의 학원 트랜잭션 안(RLS)에서 실행해야 한다.
 */
@Component
public class MessagePricing {

  private final JdbcClient jdbc;

  MessagePricing(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /**
   * @param channel ALIMTALK, SMS, LMS
   * @return 1건당 차감 포인트
   */
  public int unit(String channel) {
    Map<String, Object> row =
        jdbc.sql(
                """
                select coalesce(c.point_cost_alimtalk, p.alimtalk) as alimtalk,
                       coalesce(c.point_cost_sms, p.sms) as sms,
                       coalesce(c.point_cost_lms, p.lms) as lms
                  from message_point_price p
                  left join tenant_messaging_channel c on true
                 where p.id = 1
                """)
            .query()
            .singleRow();
    Object v =
        switch (channel) {
          case "SMS" -> row.get("sms");
          case "LMS" -> row.get("lms");
          default -> row.get("alimtalk");
        };
    return ((Number) v).intValue();
  }

  /** 문자 1건 단가. 90byte를 넘으면 LMS 단가 */
  public int unitForText(String text) {
    return unit(Alimtalk.fallbackType(text == null ? "" : text));
  }

  /**
   * 알림톡을 보낼 수 없는 사유. 학원 카카오톡 채널이 연결되지 않았고 운영사가 공용 채널 사용을 막았으면 사유를 돌려준다.
   *
   * @return 보낼 수 있으면 null
   */
  public String alimtalkBlocked() {
    boolean ok =
        jdbc.sql(
                """
                select coalesce((select status = 'CONNECTED' and sender_key_enc is not null or use_shared_channel
                                   from tenant_messaging_channel), true)
                """)
            .query(Boolean.class)
            .single();
    return ok ? null : "학원 카카오톡 채널이 연결되지 않았고 공용 알림톡 사용이 허용되지 않았습니다. 운영사에 문의하세요.";
  }
}
