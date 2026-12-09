package com.sigma.messaging.dispatch;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sigma 문자 앱(학원 휴대폰) 전용 API (로그인 없음). 학원 설정에서 발급한 1회용 연결 키로 기기를 등록하고, 이후에는 {@code X-Device-Token}
 * 헤더의 기기 토큰으로 인증한다. 학원 설정에서 기기를 지우면 토큰이 무효가 되어 401(DEVICE_REVOKED)을 돌려준다.
 */
@RestController
@RequestMapping("/api/v1/sms-device")
class SmsDeviceController {

  static final String TOKEN_HEADER = "X-Device-Token";
  private static final Map<String, String> REVOKED =
      Map.of("code", "DEVICE_REVOKED", "message", "학원 설정에서 이 휴대폰의 연결이 해제되었습니다. 연결 키로 다시 연결하세요.");

  record PairRequest(
      @NotBlank(message = "연결 키를 입력하세요") @Size(max = 20) String key,
      @Size(max = 40) String name,
      @Size(max = 80) String model,
      @Size(max = 20) String appVersion) {}

  record SyncRequest(
      Integer battery,
      Boolean charging,
      @Size(max = 20) String appVersion,
      @Size(max = 300) String error,
      @Size(max = 200) List<SmsDeviceQueue.Report> results) {}

  private final SmsDeviceQueue queue;

  SmsDeviceController(SmsDeviceQueue queue) {
    this.queue = queue;
  }

  @PostMapping("/pair")
  ResponseEntity<?> pair(@Valid @RequestBody PairRequest r) {
    Optional<SmsDeviceQueue.Paired> paired =
        queue.pair(r.key(), r.name(), r.model(), r.appVersion());
    if (paired.isEmpty()) {
      return ResponseEntity.badRequest()
          .body(
              Map.of(
                  "code",
                  "PAIRING_KEY_INVALID",
                  "message",
                  "연결 키가 맞지 않거나 만료되었습니다. 학원 설정 > 휴대폰 문자에서 새 키를 발급하세요."));
    }
    return ResponseEntity.ok(paired.get());
  }

  @PostMapping("/sync")
  ResponseEntity<?> sync(
      @RequestHeader(name = TOKEN_HEADER, required = false) String token,
      @Valid @RequestBody SyncRequest r) {
    Optional<SmsDeviceQueue.Device> device = queue.authenticate(token);
    if (device.isEmpty()) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(REVOKED);
    }
    return ResponseEntity.ok(
        queue.sync(
            device.get(),
            new SmsDeviceQueue.Heartbeat(r.battery(), r.charging(), r.appVersion(), r.error()),
            r.results()));
  }

  @PostMapping("/unpair")
  ResponseEntity<Void> unpair(@RequestHeader(name = TOKEN_HEADER, required = false) String token) {
    queue.authenticate(token).ifPresent(queue::unpair);
    return ResponseEntity.noContent().build();
  }
}
