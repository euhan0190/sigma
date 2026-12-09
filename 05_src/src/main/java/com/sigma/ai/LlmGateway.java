package com.sigma.ai;

import com.sigma.shared.crypto.PiiCipher;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 학원 기능이 AI를 부르는 창구. 쓸 키를 고르고(학원 자체 키 → 운영사 공용 키), 공용 키면 학원의 월 한도를 확인하며, 결과(토큰 수)를 사용 기록에 남긴다.
 *
 * <p>DB 트랜잭션 밖에서 불러야 한다(호출이 수십 초 걸릴 수 있다).
 */
@Component
public class LlmGateway {

  /**
   * AI 요청
   *
   * @param system 역할·규칙
   * @param prompt 사용자 요청
   * @param attachments PDF·이미지·텍스트 파일
   * @param json JSON 객체로만 답하게 할지
   */
  public record LlmRequest(
      String system, String prompt, List<Attachment> attachments, boolean json) {

    public LlmRequest {
      attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
  }

  public record Attachment(String fileName, String contentType, byte[] data) {}

  public record LlmResult(
      String text, String provider, String model, long inputTokens, long outputTokens) {}

  /**
   * 운영사 공용 키 기준 이번 달 사용량
   *
   * @param includedTokens null = 무제한
   * @param remainingTokens 포함량 중 남은 토큰 (무제한이면 null)
   */
  public record AiUsage(
      String month,
      long usedTokens,
      Long includedTokens,
      String overagePolicy,
      long overageTokens,
      Long remainingTokens,
      boolean blocked) {}

  /**
   * 학원의 AI 사용 가능 여부
   *
   * @param keySource 지금 호출하면 쓰일 키: TENANT(학원 자체 키) | PLATFORM(운영사 공용 키) | null(쓸 수 없음)
   * @param usage 운영사 공용 키를 쓸 때만 이번 달 한도 사용량, 아니면 null
   */
  public record AiStatus(
      boolean available,
      String keySource,
      String provider,
      String providerLabel,
      String model,
      boolean supportsFiles,
      boolean supportsImages,
      String message,
      AiUsage usage) {}

  static final String TENANT = "TENANT";
  static final String PLATFORM = "PLATFORM";
  static final String NO_KEY_MESSAGE = "학원 설정 > AI 연동에서 API 키를 등록하세요.";

  /** 호출에 쓸 키 (keySource: TENANT | PLATFORM) */
  record Resolved(LlmCaller.Config config, String keySource) {}

  private final PlatformDb db;
  private final PiiCipher cipher;
  private final LlmCaller caller;
  private final AiQuota quota;

  LlmGateway(PlatformDb db, PiiCipher cipher, LlmCaller caller, AiQuota quota) {
    this.db = db;
    this.cipher = cipher;
    this.caller = caller;
    this.quota = quota;
  }

  /** 학원이 지금 AI를 쓸 수 있는지, 어떤 키를 쓰는지, (공용 키면) 이번 달 사용량 */
  public AiStatus status(UUID tenantId) {
    Optional<Resolved> resolved = resolve(tenantId);
    if (resolved.isEmpty()) {
      return new AiStatus(false, null, null, null, null, false, false, NO_KEY_MESSAGE, null);
    }
    LlmCaller.Config c = resolved.get().config();
    LlmProvider p = c.provider();
    if (TENANT.equals(resolved.get().keySource())) {
      return new AiStatus(
          true,
          TENANT,
          p.name(),
          p.label(),
          c.model(),
          p.supportsFiles(),
          p.supportsImages(),
          null,
          null);
    }
    AiQuota.Effective e = quota.effective(tenantId);
    AiUsage usage = sharedUsage(tenantId);
    String block = AiQuota.blockReason(e, usage.usedTokens());
    return new AiStatus(
        block == null,
        PLATFORM,
        p.name(),
        p.label(),
        c.model(),
        p.supportsFiles(),
        p.supportsImages(),
        block,
        usage);
  }

  /**
   * 학원에 AI 키가 켜져 있는지 (학원 자체 키, 또는 학원이 허용한 운영사 공용 키). 한도 초과와는 무관하다 — 키를 끄면 AI 학습지 기능(생성·보내기·포털 풀기)을
   * 모두 막는다.
   */
  public boolean enabled(UUID tenantId) {
    return resolve(tenantId).isPresent();
  }

  /** 운영사 공용 키 기준 이번 달 사용량·한도 */
  AiUsage sharedUsage(UUID tenantId) {
    YearMonth month = AiQuota.currentMonth();
    AiQuota.Effective e = quota.effective(tenantId);
    long used = quota.usedTokens(tenantId, month);
    return new AiUsage(
        month.toString(),
        used,
        e.includedTokens(),
        e.overagePolicy(),
        AiQuota.overageTokens(e, used),
        e.includedTokens() == null ? null : Math.max(0, e.includedTokens() - used),
        AiQuota.blockReason(e, used) != null);
  }

  /**
   * AI 호출. 학원 자체 키가 있으면 그 키로(운영사 한도 없음), 없으면 운영사 공용 키로(한도 적용). 쓸 키가 없거나 한도를 넘으면 409, 공급자 오류면 502.
   *
   * @param purpose 사용 기록에 남길 용도 (예: WORKSHEET_GENERATE)
   */
  public LlmResult generate(UUID tenantId, String purpose, LlmRequest request) {
    Resolved r =
        resolve(tenantId)
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE, NO_KEY_MESSAGE));
    if (PLATFORM.equals(r.keySource())) {
      AiQuota.Effective e = quota.effective(tenantId);
      String block = AiQuota.blockReason(e, quota.usedTokens(tenantId, AiQuota.currentMonth()));
      if (block != null) {
        throw new BusinessException(ErrorCode.INVALID_STATE, block);
      }
    }
    LlmCaller.Config config = r.config();
    if (!config.provider().supportsImages()
        && request.attachments().stream().anyMatch(LlmCaller::isImage)) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          config.provider().label() + "는 이미지를 읽지 못합니다. PDF·텍스트 파일을 쓰세요.");
    }
    return callAndLog(tenantId, r.keySource(), purpose, config, request);
  }

  /** 키 선택: 학원 키(학원이 고른 공급자가 켜져 있고 키가 있음) → 운영사 공용 키(학원이 공용 사용을 허용) → 없음 */
  Optional<Resolved> resolve(UUID tenantId) {
    Map<String, Object> setting =
        db
            .jdbc()
            .sql("select active_provider, use_shared from tenant_llm_setting where tenant_id = ?")
            .param(tenantId)
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElse(Map.of());
    String active = (String) setting.get("active_provider");
    if (active != null) {
      LlmProvider provider = LlmProvider.valueOf(active);
      Optional<LlmCaller.Config> own =
          tenantConfig(tenantId, provider).filter(c -> tenantEnabled(tenantId, provider));
      if (own.isPresent()) {
        return Optional.of(new Resolved(own.get(), TENANT));
      }
    }
    boolean useShared = !Boolean.FALSE.equals(setting.get("use_shared"));
    return useShared ? platformConfig().map(c -> new Resolved(c, PLATFORM)) : Optional.empty();
  }

  /** 운영 콘솔의 연결 테스트 (학원 한도와 무관) */
  LlmResult test(LlmProvider provider) {
    LlmCaller.Config config =
        config(provider)
            .orElseThrow(
                () -> new BusinessException(ErrorCode.VALIDATION_FAILED, "API 키를 먼저 저장하세요."));
    return callAndLog(null, PLATFORM, "CONNECTION_TEST", config, testRequest());
  }

  /** 학원 설정의 연결 테스트 (학원 키) */
  LlmResult testTenant(UUID tenantId, LlmProvider provider) {
    LlmCaller.Config config =
        tenantConfig(tenantId, provider)
            .orElseThrow(
                () -> new BusinessException(ErrorCode.VALIDATION_FAILED, "API 키를 먼저 저장하세요."));
    return callAndLog(tenantId, TENANT, "CONNECTION_TEST", config, testRequest());
  }

  private static LlmRequest testRequest() {
    return new LlmRequest(
        "You are a connectivity check. Reply with a short JSON object only.",
        "Return {\"ok\": true}",
        List.of(),
        true);
  }

  private LlmResult callAndLog(
      UUID tenantId,
      String keySource,
      String purpose,
      LlmCaller.Config config,
      LlmRequest request) {
    try {
      LlmCaller.Output out = caller.call(config, request);
      log(tenantId, keySource, config, purpose, true, out.inputTokens(), out.outputTokens(), null);
      return new LlmResult(
          out.text(),
          config.provider().name(),
          config.model(),
          out.inputTokens(),
          out.outputTokens());
    } catch (LlmCaller.CallException ex) {
      log(tenantId, keySource, config, purpose, false, 0, 0, ex.getMessage());
      throw new BusinessException(ErrorCode.EXTERNAL_SERVICE_ERROR, ex.getMessage());
    } catch (RuntimeException ex) {
      log(tenantId, keySource, config, purpose, false, 0, 0, ex.getClass().getSimpleName());
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "AI 호출에 실패했습니다: " + LlmCaller.shorten(ex.getMessage()));
    }
  }

  private void log(
      UUID tenantId,
      String keySource,
      LlmCaller.Config config,
      String purpose,
      boolean ok,
      long in,
      long out,
      String message) {
    db.jdbc()
        .sql(
            """
            insert into llm_usage_log (tenant_id, key_source, provider, model, purpose, ok, input_tokens,
                                       output_tokens, message)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
        .params(
            tenantId,
            keySource,
            config.provider().name(),
            config.model(),
            purpose,
            ok,
            (int) Math.min(Integer.MAX_VALUE, in),
            (int) Math.min(Integer.MAX_VALUE, out),
            message)
        .update();
  }

  /** 운영사 공용 키: 지금 쓰는 공급자가 켜져 있고 키가 있을 때 */
  Optional<LlmCaller.Config> platformConfig() {
    return db.jdbc()
        .sql("select active_provider from llm_setting where id = 1")
        .query(String.class)
        .optional()
        .filter(p -> p != null && !p.isBlank())
        .flatMap(p -> config(LlmProvider.valueOf(p)))
        .filter(c -> isEnabled(c.provider()));
  }

  private boolean isEnabled(LlmProvider p) {
    return db.jdbc()
        .sql("select enabled from llm_provider_setting where provider = ?")
        .param(p.name())
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  private boolean tenantEnabled(UUID tenantId, LlmProvider p) {
    return db.jdbc()
        .sql("select enabled from tenant_llm_provider where tenant_id = ? and provider = ?")
        .params(tenantId, p.name())
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  /** 키가 저장된 운영사 공급자 설정 (사용 여부와 무관) */
  private Optional<LlmCaller.Config> config(LlmProvider p) {
    return toConfig(
        p,
        db.jdbc()
            .sql("select model, base_url, api_key_enc from llm_provider_setting where provider = ?")
            .param(p.name())
            .query()
            .listOfRows());
  }

  /** 키가 저장된 학원 공급자 설정 (사용 여부와 무관) */
  private Optional<LlmCaller.Config> tenantConfig(UUID tenantId, LlmProvider p) {
    return toConfig(
        p,
        db.jdbc()
            .sql(
                "select model, base_url, api_key_enc from tenant_llm_provider where tenant_id = ? and provider = ?")
            .params(tenantId, p.name())
            .query()
            .listOfRows());
  }

  private Optional<LlmCaller.Config> toConfig(LlmProvider p, List<Map<String, Object>> rows) {
    return rows.stream()
        .findFirst()
        .filter(row -> row.get("api_key_enc") != null)
        .map(
            row ->
                new LlmCaller.Config(
                    p,
                    blankToDefault((String) row.get("model"), p.defaultModel()),
                    (String) row.get("base_url"),
                    cipher.decrypt((byte[]) row.get("api_key_enc"))));
  }

  private static String blankToDefault(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value.strip();
  }
}
