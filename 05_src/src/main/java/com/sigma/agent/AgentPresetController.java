package com.sigma.agent;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학원 설정 > AI 에이전트: 빠른 질문과 학생 리포트 작성 지침. 학원이 바꾼 적이 없으면 기본값({@link #DEFAULTS}, {@link
 * AcademyAgentController#DEFAULT_REPORT_PROMPT})을 돌려준다.
 *
 * <p>조회: 에이전트를 쓰는 사람(REPORT_OPERATION) 또는 설정 관리자(SETTINGS_WRITE). 저장·기본값 복원: SETTINGS_WRITE.
 */
@RestController
@RequestMapping("/api/v1/academy/ai-agent")
class AgentPresetController {

  static final int MAX_PRESETS = 12;

  record Preset(
      @NotBlank @Size(max = 20) String label, @NotBlank @Size(max = 1000) String prompt) {}

  record Presets(boolean customized, List<Preset> presets) {}

  /**
   * @param customized 학원이 지침을 바꿨는지
   * @param prompt 지금 쓰는 지침
   * @param defaultPrompt 기본 지침 (되돌리기·비교용)
   */
  record ReportPrompt(boolean customized, String prompt, String defaultPrompt) {}

  record SaveReportPrompt(@NotBlank @Size(max = 4000) String prompt) {}

  record SavePresets(@NotNull @Size(max = MAX_PRESETS) List<@Valid Preset> presets) {}

  static final List<Preset> DEFAULTS =
      List.of(
          new Preset("이번 달 운영 요약", "이번 달 학원 운영 현황을 요약하고, 지난달과 비교해 눈에 띄는 점과 권장 조치를 알려 줘."),
          new Preset("최근 6개월 추이", "최근 6개월 재원생·등록·퇴원·출석률(가능하면 매출) 추이를 표로 보여 주고 해석해 줘."),
          new Preset("반별 현황 비교", "운영 중인 반별로 정원 대비 수강생, 출석률, 시험 평균, 과제 완료율을 비교하고 관리가 필요한 반을 짚어 줘."),
          new Preset("관리 필요 학생", "최근 결석·지각이 잦거나 성적·과제 관리가 필요한 학생을 정리하고 학생별 권장 조치를 알려 줘."),
          new Preset("미납 현황", "현재 미납 현황을 정리하고 연체된 학생 목록과 우선 연락할 순서를 알려 줘."));

  private final JdbcClient jdbc;
  private final AccessGuard guard;
  private final AuditLogger audit;

  AgentPresetController(DataSource dataSource, AccessGuard guard, AuditLogger audit) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
    this.audit = audit;
  }

  @GetMapping("/presets")
  @Transactional(readOnly = true)
  Presets get() {
    readAccess();
    return load();
  }

  private void readAccess() {
    try {
      guard.read(Permission.REPORT_OPERATION);
    } catch (BusinessException ex) {
      guard.read(Permission.SETTINGS_WRITE);
    }
  }

  @PutMapping("/presets")
  @Transactional
  Presets save(@Valid @RequestBody SavePresets r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql("delete from tenant_agent_preset").update();
    int order = 0;
    for (Preset p : r.presets()) {
      jdbc.sql(
              """
              insert into tenant_agent_preset (tenant_id, label, prompt, sort_order, updated_by)
              values (?, ?, ?, ?, ?)
              """)
          .params(user.tenantId(), p.label().strip(), p.prompt().strip(), order++, user.userId())
          .update();
    }
    jdbc.sql(
            """
            insert into tenant_agent_setting (tenant_id, presets_customized, updated_by, updated_at)
            values (?, true, ?, now())
            on conflict (tenant_id) do update set presets_customized = true,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), user.userId())
        .update();
    record(user, String.valueOf(r.presets().size()));
    return load();
  }

  /** 기본 빠른 질문으로 되돌린다 */
  @DeleteMapping("/presets")
  @Transactional
  Presets reset() {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    jdbc.sql("delete from tenant_agent_preset").update();
    jdbc.sql(
            "update tenant_agent_setting set presets_customized = false, updated_by = ?, updated_at = now()")
        .param(user.userId())
        .update();
    record(user, "RESET");
    return load();
  }

  // ---------------------------------------------------------------------
  // 학생 리포트 작성 지침
  // ---------------------------------------------------------------------
  @GetMapping("/report-prompt")
  @Transactional(readOnly = true)
  ReportPrompt reportPrompt() {
    readAccess();
    return loadReportPrompt();
  }

  @PutMapping("/report-prompt")
  @Transactional
  ReportPrompt saveReportPrompt(@Valid @RequestBody SaveReportPrompt r) {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    upsertReportPrompt(user, r.prompt().strip());
    audit(
        user, "AGENT_REPORT_PROMPT", Map.of("length", String.valueOf(r.prompt().strip().length())));
    return loadReportPrompt();
  }

  /** 기본 지침으로 되돌린다 */
  @DeleteMapping("/report-prompt")
  @Transactional
  ReportPrompt resetReportPrompt() {
    CurrentUser user = guard.write(Permission.SETTINGS_WRITE);
    upsertReportPrompt(user, null);
    audit(user, "AGENT_REPORT_PROMPT", Map.of("reset", "true"));
    return loadReportPrompt();
  }

  private void upsertReportPrompt(CurrentUser user, String prompt) {
    jdbc.sql(
            """
            insert into tenant_agent_setting (tenant_id, report_prompt, updated_by, updated_at)
            values (?, ?, ?, now())
            on conflict (tenant_id) do update set report_prompt = excluded.report_prompt,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), prompt, user.userId())
        .update();
  }

  private ReportPrompt loadReportPrompt() {
    String own =
        jdbc.sql("select report_prompt from tenant_agent_setting")
            .query(String.class)
            .optional()
            .filter(s -> !s.isBlank())
            .orElse(null);
    String def = AcademyAgentController.DEFAULT_REPORT_PROMPT;
    return new ReportPrompt(own != null, own != null ? own : def, def);
  }

  private Presets load() {
    boolean customized =
        jdbc.sql("select presets_customized from tenant_agent_setting")
            .query(Boolean.class)
            .optional()
            .orElse(false);
    if (!customized) {
      return new Presets(false, DEFAULTS);
    }
    return new Presets(
        true,
        jdbc.sql("select label, prompt from tenant_agent_preset order by sort_order, label")
            .query((rs, i) -> new Preset(rs.getString(1), rs.getString(2)))
            .list());
  }

  private void record(CurrentUser user, String count) {
    audit(user, "AGENT_PRESET", Map.of("presets", count));
  }

  private void audit(CurrentUser user, String target, Map<String, String> detail) {
    audit.record(
        AuditLogger.ActorType.USER,
        user.userId(),
        user.tenantId(),
        "SETTINGS_CHANGE",
        target,
        null,
        detail);
  }
}
