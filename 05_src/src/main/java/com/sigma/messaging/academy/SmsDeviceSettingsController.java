package com.sigma.messaging.academy;

import com.sigma.messaging.dispatch.SmsDeviceQueue;
import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * 학원 설정 — 휴대폰 문자. 문자(SMS·LMS)를 문자 대행사(솔라피 등, 메시지 포인트 차감)로 보낼지 학원 휴대폰의 Sigma 문자 앱(휴대폰 요금제)으로 보낼지
 * 정하고, 휴대폰을 연결·관리한다. 연결 키는 10분 동안 한 번만 쓸 수 있고 서버에는 해시만 남는다. 권한: SETTINGS_WRITE. 앱 롤(RLS)로만 접근한다.
 */
@RestController
@RequestMapping("/api/v1/academy/settings/sms-device")
class SmsDeviceSettingsController {

  private static final int PAIRING_MINUTES = 10;
  private static final String TODAY_KST =
      "date_trunc('day', now() at time zone 'Asia/Seoul') at time zone 'Asia/Seoul'";

  record DeviceRow(
      UUID id,
      String name,
      String model,
      String appVersion,
      boolean enabled,
      boolean online,
      Integer battery,
      Boolean charging,
      Instant lastSeenAt,
      String lastError,
      int sentToday,
      Instant createdAt) {}

  record View(
      String route,
      int dailyLimit,
      Instant pairingExpiresAt,
      List<DeviceRow> devices,
      int waiting,
      String serverUrl,
      String apkUrl) {}

  record Save(
      @NotNull @Pattern(regexp = "VENDOR|DEVICE") String route,
      @NotNull @Min(1) @Max(2000) Integer dailyLimit) {}

  record PairingKey(String key, Instant expiresAt, String serverUrl) {}

  record SaveDevice(@Size(max = 40) String name, Boolean enabled) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final AuditLogger audit;
  private final String publicBaseUrl;

  SmsDeviceSettingsController(
      DataSource dataSource,
      AccessGuard guard,
      AuditLogger audit,
      @Value("${sigma.public-base-url:http://localhost:8080}") String publicBaseUrl) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.audit = audit;
    this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
  }

  @GetMapping
  @Transactional(readOnly = true)
  View get() {
    guard.read(Permission.SETTINGS_WRITE);
    return view();
  }

  @PutMapping
  @Transactional
  View save(@Valid @RequestBody Save r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    if ("DEVICE".equals(r.route())
        && !jdbc.sql("select exists (select 1 from sms_device where enabled)")
            .query(Boolean.class)
            .single()) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "먼저 휴대폰에 Sigma 문자 앱을 설치하고 연결 키로 연결하세요.");
    }
    jdbc.sql(
            """
            insert into tenant_sms_device_setting (tenant_id, sms_route, daily_limit, updated_by, updated_at)
            values (?, ?, ?, ?, now())
            on conflict (tenant_id) do update
               set sms_route = excluded.sms_route, daily_limit = excluded.daily_limit,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), r.route(), r.dailyLimit(), user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_SMS_DEVICE",
        null,
        Map.of("route", r.route(), "dailyLimit", String.valueOf(r.dailyLimit())));
    return view();
  }

  /** 1회용 연결 키 발급 (10분). 새로 발급하면 이전 키는 쓸 수 없다. 키 원문은 이 응답에만 나온다 */
  @PostMapping("/pairing-key")
  @Transactional
  PairingKey pairingKey() {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    String key = SmsDeviceQueue.newPairingKey();
    OffsetDateTime expires =
        jdbc.sql(
                """
                insert into tenant_sms_device_setting (tenant_id, pairing_key_hash, pairing_expires_at, updated_by, updated_at)
                values (?, ?, now() + make_interval(mins => ?), ?, now())
                on conflict (tenant_id) do update
                   set pairing_key_hash = excluded.pairing_key_hash, pairing_expires_at = excluded.pairing_expires_at,
                       updated_by = excluded.updated_by, updated_at = now()
                returning pairing_expires_at
                """)
            .params(
                user.tenantId(), SmsDeviceQueue.pairingKeyHash(key), PAIRING_MINUTES, user.userId())
            .query(OffsetDateTime.class)
            .single();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "TENANT_SMS_DEVICE",
        null,
        Map.of("action", "PAIRING_KEY"));
    return new PairingKey(key, expires.toInstant(), publicBaseUrl);
  }

  @PutMapping("/devices/{id}")
  @Transactional
  View saveDevice(@PathVariable UUID id, @Valid @RequestBody SaveDevice r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    int updated =
        jdbc.sql(
                "update sms_device set name = coalesce(nullif(btrim(?), ''), name), enabled = coalesce(?, enabled) where id = ?")
            .params(r.name(), r.enabled(), id)
            .update();
    if (updated == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "휴대폰을 찾을 수 없습니다.");
    }
    fallBackIfNoDevice();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "SMS_DEVICE",
        id,
        Map.of("enabled", String.valueOf(r.enabled())));
    return view();
  }

  /** 연결 해제: 기기 토큰이 무효가 되어 앱이 더 이상 문자를 가져가지 못한다 */
  @DeleteMapping("/devices/{id}")
  @ResponseStatus(HttpStatus.OK)
  @Transactional
  View deleteDevice(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    if (jdbc.sql("delete from sms_device where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "휴대폰을 찾을 수 없습니다.");
    }
    fallBackIfNoDevice();
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        "SMS_DEVICE",
        id,
        Map.of("action", "DELETE"));
    return view();
  }

  /** 사용 중인 휴대폰이 없어지면 문자 발송 방식을 대행사로 되돌린다 (문자가 쌓이기만 하지 않도록) */
  private void fallBackIfNoDevice() {
    jdbc.sql(
            """
            update tenant_sms_device_setting set sms_route = 'VENDOR', updated_at = now()
             where sms_route = 'DEVICE' and not exists (select 1 from sms_device where enabled)
            """)
        .update();
  }

  private View view() {
    Map<String, Object> s =
        jdbc.sql("select * from tenant_sms_device_setting").query().listOfRows().stream()
            .findFirst()
            .orElse(Map.of());
    List<DeviceRow> devices =
        jdbc.sql(
                """
                select d.*, d.last_seen_at > now() - interval '2 minutes' as online,
                       (select count(*) from message_recipient r
                         where r.device_id = d.id and r.status = 'SENT' and r.sent_at >= %s) as sent_today
                  from sms_device d order by d.created_at
                """
                    .formatted(TODAY_KST))
            .query(
                (rs, i) ->
                    new DeviceRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("model"),
                        rs.getString("app_version"),
                        rs.getBoolean("enabled"),
                        rs.getBoolean("online"),
                        (Integer) rs.getObject("battery"),
                        (Boolean) rs.getObject("charging"),
                        instant(rs.getTimestamp("last_seen_at")),
                        rs.getString("last_error"),
                        rs.getInt("sent_today"),
                        instant(rs.getTimestamp("created_at"))))
            .list();
    int waiting =
        jdbc.sql(
                """
                select count(*) from message_recipient r join message_send m on m.id = r.message_send_id
                 where m.route = 'DEVICE' and m.status in ('QUEUED','SENDING') and r.status = 'PENDING'
                """)
            .query(Integer.class)
            .single();
    Instant pairingExpires = instant(s.get("pairing_expires_at"));
    return new View(
        s.get("sms_route") == null ? "VENDOR" : (String) s.get("sms_route"),
        s.get("daily_limit") == null ? 400 : ((Number) s.get("daily_limit")).intValue(),
        pairingExpires != null && pairingExpires.isAfter(Instant.now()) ? pairingExpires : null,
        devices,
        waiting,
        publicBaseUrl,
        publicBaseUrl + "/api/v1/public/sms-app/sigma-sms.apk");
  }

  private static Instant instant(Object value) {
    return value instanceof Timestamp ts ? ts.toInstant() : null;
  }
}
