package com.sigma.messaging.dispatch;

import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 학원 휴대폰(Sigma 문자 앱)으로 보내는 문자 큐.
 *
 * <p>학원이 문자 발송 방식을 '학원 휴대폰'으로 정하면 문자 요청은 route=DEVICE로 쌓이고, MessageDispatcher가 SENDING으로 바꿔 둔다. 휴대폰
 * 앱은 몇 초마다 {@link #sync}를 불러 보낼 문자를 가져가고(claimed_at), 휴대폰에서 보낸 결과를 다음 호출 때 돌려준다. 결과가 10분 안에 오지 않은
 * 건은 다시 가져갈 수 있고, 24시간 동안 아무 휴대폰도 보내지 않은 건은 실패로 마무리한다. 휴대폰 요금제로 보내므로 메시지 포인트는 쓰지 않는다.
 *
 * <p>기기 토큰으로 학원을 찾아야 하므로 RLS를 우회하는 PlatformDb를 쓰고, 모든 문장에 tenant_id·device_id 조건을 직접 건다.
 */
@Component
public class SmsDeviceQueue {

  private static final Logger log = LoggerFactory.getLogger(SmsDeviceQueue.class);
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String KEY_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
  private static final int MAX_JOBS = 20;

  /**
   * 휴대폰 일시 오류면 서버가 다시 나눠 주기 전에 기다리는 시간(초). n번째 재시도는 n번째 값만큼 기다린다. 모뎀이 몇 분씩 불안정한 경우가 있어 (2026-11-18
   * BPAD 코드 113) 간격을 점점 늘려 약 7분 동안 5번 다시 보낸다 (처음 1번 + 재시도 5번).
   */
  static final int[] DEVICE_RETRY_DELAYS_SECONDS = {10, 30, 60, 120, 180};

  static final int MAX_DEVICE_RETRIES = DEVICE_RETRY_DELAYS_SECONDS.length;

  /** device_retries(이미 다시 보낸 횟수)로 이번에 기다릴 초를 고르는 SQL 식 */
  private static final String RETRY_DELAY_SQL =
      "(array" + java.util.Arrays.toString(DEVICE_RETRY_DELAYS_SECONDS) + ")[device_retries + 1]";

  /**
   * 다시 보내면 대개 성공하는 모뎀·통신망 오류 (안드로이드 SmsManager 결과 코드). 1 일반 실패, 4 서비스 없음, 30 재시도 실패, 100~118 RIL
   * 무선·모뎀 오류. 번호·형식 오류(104·107·109·110 등)는 다시 보내도 실패하므로 뺀다.
   */
  private static final Set<Integer> TRANSIENT_CODES =
      Set.of(1, 4, 30, 100, 101, 103, 105, 106, 108, 111, 112, 113, 115, 116, 118);

  private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("코드 (\\d+)");
  private static final String TODAY_KST =
      "date_trunc('day', now() at time zone 'Asia/Seoul') at time zone 'Asia/Seoul'";

  /** 인증된 휴대폰 */
  public record Device(UUID id, UUID tenantId, String name, boolean enabled) {}

  /** 연결 결과: 앱이 보관할 기기 토큰 (서버에는 해시만 남는다) */
  public record Paired(UUID deviceId, String token, String academyName, String deviceName) {}

  /** 휴대폰에서 보낸 결과 한 건 */
  public record Report(UUID id, boolean ok, String error) {}

  /** 상태 보고 */
  public record Heartbeat(Integer battery, Boolean charging, String appVersion, String error) {}

  /** 휴대폰이 보낼 문자 한 건 */
  public record Job(UUID id, String phone, String text) {}

  public record SyncResult(
      String academyName,
      String deviceName,
      String route,
      boolean deviceEnabled,
      int sentToday,
      int dailyLimit,
      int pollSeconds,
      List<Job> jobs) {}

  private final PlatformDb db;
  private final PiiCipher cipher;

  SmsDeviceQueue(PlatformDb db, PiiCipher cipher) {
    this.db = db;
    this.cipher = cipher;
  }

  // ---------------------------------------------------------------------
  // 연결 키 · 기기 토큰
  // ---------------------------------------------------------------------

  /** 1회용 연결 키 (8자, 헷갈리는 0·1·O·I 제외). 화면에는 XXXX-XXXX로 보여 준다 */
  public static String newPairingKey() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 8; i++) {
      sb.append(KEY_CHARS.charAt(RANDOM.nextInt(KEY_CHARS.length())));
    }
    return sb.substring(0, 4) + "-" + sb.substring(4);
  }

  /** 입력한 연결 키를 정규화해 해시한다 (대소문자·하이픈·공백 무시) */
  public static String pairingKeyHash(String key) {
    return sha256(key.toUpperCase().replaceAll("[^0-9A-Z]", ""));
  }

  /**
   * 연결 키로 휴대폰을 등록한다. 키는 한 번 쓰면 사라진다.
   *
   * @return 키가 틀렸거나 만료됐으면 비어 있다
   */
  public Optional<Paired> pair(String key, String name, String model, String appVersion) {
    String hash = pairingKeyHash(key);
    return db.transaction()
        .execute(
            tx -> {
              Optional<UUID> tenant =
                  db.jdbc()
                      .sql(
                          """
                          update tenant_sms_device_setting set pairing_key_hash = null, pairing_expires_at = null, updated_at = now()
                           where pairing_key_hash = ? and pairing_expires_at > now()
                          returning tenant_id
                          """)
                      .param(hash)
                      .query(UUID.class)
                      .optional();
              if (tenant.isEmpty()) {
                return Optional.<Paired>empty();
              }
              String token = newToken();
              String deviceName =
                  truncate(name == null || name.isBlank() ? model : name.strip(), 40);
              if (deviceName == null || deviceName.isBlank()) {
                deviceName = "학원 휴대폰";
              }
              UUID deviceId =
                  db.jdbc()
                      .sql(
                          """
                          insert into sms_device (tenant_id, name, model, app_version, token_hash, last_seen_at)
                          values (?, ?, ?, ?, ?, now()) returning id
                          """)
                      .params(
                          tenant.get(),
                          deviceName,
                          truncate(model, 80),
                          truncate(appVersion, 20),
                          sha256(token))
                      .query(UUID.class)
                      .single();
              log.info("문자 휴대폰 연결: 학원 {} 기기 {} ({})", tenant.get(), deviceId, deviceName);
              return Optional.of(
                  new Paired(deviceId, token, academyName(tenant.get()), deviceName));
            });
  }

  /** 기기 토큰으로 휴대폰을 찾는다 (삭제된 기기면 비어 있다) */
  public Optional<Device> authenticate(String token) {
    if (token == null || token.isBlank() || token.length() > 100) {
      return Optional.empty();
    }
    return db.jdbc()
        .sql("select id, tenant_id, name, enabled from sms_device where token_hash = ?")
        .param(sha256(token.strip()))
        .query(
            (rs, i) ->
                new Device(
                    rs.getObject("id", UUID.class),
                    rs.getObject("tenant_id", UUID.class),
                    rs.getString("name"),
                    rs.getBoolean("enabled")))
        .optional();
  }

  /** 앱에서 '연결 해제': 기기를 지운다. 가져갔지만 결과가 없는 문자는 10분 뒤 다른 휴대폰이 가져갈 수 있다 */
  public void unpair(Device d) {
    db.jdbc()
        .sql("delete from sms_device where id = ? and tenant_id = ?")
        .params(d.id(), d.tenantId())
        .update();
    log.info("문자 휴대폰 연결 해제(앱): 학원 {} 기기 {}", d.tenantId(), d.id());
  }

  // ---------------------------------------------------------------------
  // 동기화: 상태 보고 → 결과 반영 → 새 문자 가져가기
  // ---------------------------------------------------------------------

  public SyncResult sync(Device d, Heartbeat hb, List<Report> reports) {
    return db.transaction()
        .execute(
            tx -> {
              db.jdbc()
                  .sql(
                      """
                      update sms_device set last_seen_at = now(), battery = coalesce(?, battery), charging = coalesce(?, charging),
                             app_version = coalesce(?, app_version), last_error = ?
                       where id = ? and tenant_id = ?
                      """)
                  .params(
                      hb.battery(),
                      hb.charging(),
                      truncate(hb.appVersion(), 20),
                      truncate(hb.error(), 300),
                      d.id(),
                      d.tenantId())
                  .update();

              Set<UUID> touched = new LinkedHashSet<>();
              for (Report r : reports == null ? List.<Report>of() : reports) {
                if (r == null || r.id() == null) {
                  continue;
                }
                if (!r.ok() && transientError(r.error()) && requeue(d, r)) {
                  continue;
                }
                db.jdbc()
                    .sql(
                        """
                        update message_recipient set status = ?, result_code = ?, sent_at = now()
                         where id = ? and tenant_id = ? and device_id = ? and status = 'PENDING'
                        returning message_send_id
                        """)
                    .params(
                        r.ok() ? "SENT" : "FAILED",
                        r.ok()
                            ? "DEVICE_SENT"
                            : truncate("DEVICE " + (r.error() == null ? "발송 실패" : r.error()), 200),
                        r.id(),
                        d.tenantId(),
                        d.id())
                    .query(UUID.class)
                    .optional()
                    .ifPresent(touched::add);
              }
              touched.forEach(this::finishIfDone);

              Map<String, Object> setting =
                  db
                      .jdbc()
                      .sql(
                          "select sms_route, daily_limit from tenant_sms_device_setting where tenant_id = ?")
                      .param(d.tenantId())
                      .query()
                      .listOfRows()
                      .stream()
                      .findFirst()
                      .orElse(Map.of("sms_route", "VENDOR", "daily_limit", 400));
              String route = (String) setting.get("sms_route");
              int dailyLimit = ((Number) setting.get("daily_limit")).intValue();
              int sentToday =
                  db.jdbc()
                      .sql(
                          "select count(*) from message_recipient where device_id = ? and status = 'SENT' and sent_at >= "
                              + TODAY_KST)
                      .param(d.id())
                      .query(Integer.class)
                      .single();
              int inFlight =
                  db.jdbc()
                      .sql(
                          "select count(*) from message_recipient where device_id = ? and status = 'PENDING' and claimed_at > now() - interval '10 minutes'")
                      .param(d.id())
                      .query(Integer.class)
                      .single();
              int room = Math.min(MAX_JOBS, dailyLimit - sentToday - inFlight);
              // 방식을 대행사로 바꾼 뒤에도 이미 휴대폰 경로로 쌓인 문자는 마저 보낸다
              List<Job> jobs = d.enabled() && room > 0 ? claim(d, room) : List.of();
              return new SyncResult(
                  academyName(d.tenantId()),
                  d.name(),
                  route,
                  d.enabled(),
                  sentToday,
                  dailyLimit,
                  jobs.isEmpty() ? 15 : 3,
                  jobs);
            });
  }

  private List<Job> claim(Device d, int limit) {
    List<Map<String, Object>> rows =
        db.jdbc()
            .sql(
                """
                update message_recipient set device_id = ?, claimed_at = now()
                 where id in (select r.id from message_recipient r join message_send s on s.id = r.message_send_id
                               where s.tenant_id = ? and s.route = 'DEVICE' and s.status = 'SENDING'
                                 and r.status = 'PENDING'
                                 and (r.claimed_at is null or r.claimed_at < now() - interval '10 minutes')
                               order by s.started_at, r.id
                               limit ? for update of r skip locked)
                returning id, phone_enc, rendered_content
                """)
            .params(d.id(), d.tenantId(), limit)
            .query()
            .listOfRows();
    List<Job> jobs = new ArrayList<>();
    for (Map<String, Object> r : rows) {
      jobs.add(
          new Job(
              (UUID) r.get("id"),
              cipher.decrypt((byte[]) r.get("phone_enc")).replaceAll("\\D", ""),
              (String) r.get("rendered_content")));
    }
    return jobs;
  }

  /**
   * 휴대폰 일시 오류(예: 코드 113 모뎀 내부 오류)면 실패로 닫지 않고 {@link #DEVICE_RETRY_DELAYS_SECONDS}만큼 기다렸다가 다시 나눠 준다
   * (학원에 휴대폰이 여러 대면 다른 휴대폰이 가져갈 수도 있다). 앱은 한 번 처리한 문자 ID를 기억해 두고 다시 보내지 않으므로 새 ID를 붙인다 (예전 앱도 그대로
   * 다시 보낸다).
   *
   * @return 다시 나눠 주게 했으면 true, 재시도 횟수를 다 썼으면 false (실패로 기록)
   */
  private boolean requeue(Device d, Report r) {
    int n =
        db.jdbc()
            .sql(
                """
                update message_recipient
                   set id = uuidv7(), device_retries = device_retries + 1, result_code = ?,
                       claimed_at = now() - interval '10 minutes' + make_interval(secs => %s)
                 where id = ? and tenant_id = ? and device_id = ? and status = 'PENDING' and device_retries < ?
                """
                    .formatted(RETRY_DELAY_SQL))
            .params(
                truncate("DEVICE_RETRY " + r.error(), 200),
                r.id(),
                d.tenantId(),
                d.id(),
                MAX_DEVICE_RETRIES)
            .update();
    if (n > 0) {
      log.info(
          "휴대폰 문자 일시 오류로 다시 보냄 (최대 {}번): 학원 {} 기기 {} ({})",
          MAX_DEVICE_RETRIES,
          d.tenantId(),
          d.id(),
          r.error());
    }
    return n > 0;
  }

  /** 앱이 이미 여러 번 시도한 결과('… · 3번 시도', 앱 1.0.3+)는 서버가 다시 보내지 않는다 */
  static boolean transientError(String error) {
    if (error == null || error.contains("번 시도")) {
      return false;
    }
    if (error.contains("통신 서비스 지역이 아닙니다")) {
      return true;
    }
    var m = CODE.matcher(error);
    return m.find() && TRANSIENT_CODES.contains(Integer.parseInt(m.group(1)));
  }

  /** 남은 수신자가 없으면 발송 요청을 마무리한다 (포인트는 쓰지 않았으므로 환원도 없다) */
  private void finishIfDone(UUID sendId) {
    db.jdbc()
        .sql(
            """
            update message_send s
               set success_count = c.ok, fail_count = c.ng, points_used = 0, completed_at = now(),
                   status = case when c.ng = 0 then 'DONE' when c.ok = 0 then 'FAILED' else 'PARTIAL' end,
                   error_message = c.first_error
              from (select count(*) filter (where status = 'SENT') as ok,
                           count(*) filter (where status = 'FAILED') as ng,
                           count(*) filter (where status = 'PENDING') as pending,
                           min(result_code) filter (where status = 'FAILED') as first_error
                      from message_recipient where message_send_id = ?) c
             where s.id = ? and s.status = 'SENDING' and c.pending = 0
            """)
        .params(sendId, sendId)
        .update();
  }

  /** 24시간 동안 어떤 휴대폰도 보내지 않은 문자는 실패로 마무리한다 (휴대폰이 꺼져 있거나 연결이 끊긴 경우) */
  public void expireStale() {
    List<UUID> sends =
        db.jdbc()
            .sql(
                """
                update message_recipient r set status = 'FAILED', result_code = 'DEVICE_TIMEOUT 휴대폰이 24시간 동안 보내지 않음'
                  from message_send s
                 where s.id = r.message_send_id and s.route = 'DEVICE' and s.status = 'SENDING'
                   and r.status = 'PENDING' and s.started_at < now() - interval '24 hours'
                returning r.message_send_id
                """)
            .query(UUID.class)
            .list();
    new LinkedHashSet<>(sends).forEach(this::finishIfDone);
    if (!sends.isEmpty()) {
      log.warn("휴대폰 문자 {}건을 24시간 미발송으로 실패 처리", sends.size());
    }
  }

  private String academyName(UUID tenantId) {
    return db.jdbc()
        .sql("select name from tenant where id = ?")
        .param(tenantId)
        .query(String.class)
        .optional()
        .orElse("");
  }

  private static String newToken() {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static String truncate(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
