package com.sigma.agent;

import com.sigma.ai.LlmGateway;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 학원 AI 에이전트 (통계·학생별 리포트). 대화 내용을 받아 AI가 조회 도구를 골라 부르고(최대 {@value #MAX_ROUNDS}회), 결과를 근거로 답을 쓴다.
 *
 * <p>학원 자체 LLM 키(학원 설정 > AI 연동에서 등록·선택)가 있어야 한다 — 없으면 상태는 available=false이고 화면은 메뉴를 숨긴다. 권한:
 * REPORT_OPERATION, 각 도구는 그 도구의 권한이 더 있어야 쓴다. 대화는 서버에 저장하지 않는다(화면이 매번 전체를 보낸다).
 */
@RestController
@RequestMapping("/api/v1/academy/ai-agent")
class AcademyAgentController {

  static final int MAX_ROUNDS = 6;
  private static final int MAX_CALLS_PER_ROUND = 4;
  private static final int MAX_RESULT_CHARS = 16_000;
  private static final JsonMapper JSON = JsonMapper.shared();
  static final String NO_KEY_MESSAGE =
      "학원 설정 > AI 연동에서 학원 API 키를 등록하고 사용할 AI로 선택하면 AI 에이전트를 쓸 수 있습니다.";

  /** 도구 권한을 확인할 권한들 */
  private static final Set<Permission> TOOL_PERMISSIONS =
      EnumSet.of(
          Permission.REPORT_OPERATION,
          Permission.REPORT_SALES,
          Permission.STUDENT_READ,
          Permission.ATTENDANCE_READ,
          Permission.LEARNING_READ,
          Permission.CONSULT_READ,
          Permission.BILLING_READ);

  record AgentStatus(
      boolean available, String provider, String providerLabel, String model, String message) {}

  record ChatMessage(
      @NotBlank @Pattern(regexp = "user|assistant") String role,
      @NotBlank @Size(max = 8000) String content) {}

  record ChatRequest(@NotEmpty @Size(max = 40) List<@Valid ChatMessage> messages) {}

  /**
   * @param args 도구 인자 (JSON 문자열)
   * @param summary 실패하면 오류 메시지, 성공하면 결과 행 수 등
   */
  record Step(String tool, String args, boolean ok, String summary) {}

  record ChatReply(
      String answer,
      List<Step> steps,
      String provider,
      String model,
      long inputTokens,
      long outputTokens) {}

  private final LlmGateway gateway;
  private final AgentTools tools;
  private final AccessGuard guard;

  AcademyAgentController(LlmGateway gateway, AgentTools tools, AccessGuard guard) {
    this.gateway = gateway;
    this.tools = tools;
    this.guard = guard;
  }

  @GetMapping("/status")
  AgentStatus status() {
    CurrentUser user = guard.read(Permission.REPORT_OPERATION);
    LlmGateway.AiStatus s = gateway.status(user.tenantId());
    if (!ownKey(s)) {
      return new AgentStatus(false, null, null, null, NO_KEY_MESSAGE);
    }
    return new AgentStatus(true, s.provider(), s.providerLabel(), s.model(), null);
  }

  /** 트랜잭션 밖에서 돈다 (AI 호출이 길다). 도구는 각자 읽기 전용 트랜잭션을 연다 */
  @PostMapping("/chat")
  ChatReply chat(@Valid @RequestBody ChatRequest request) {
    CurrentUser user = guard.read(Permission.REPORT_OPERATION);
    UUID tenantId = user.tenantId();
    Set<Permission> granted = granted();
    String system =
        systemPrompt(
            AgentTools.available(granted), tools.reportPrompt().orElse(DEFAULT_REPORT_PROMPT));
    String conversation = conversation(request.messages());
    List<Step> steps = new ArrayList<>();
    StringBuilder results = new StringBuilder();
    long in = 0;
    long out = 0;
    String provider = null;
    String model = null;
    for (int round = 1; round <= MAX_ROUNDS + 1; round++) {
      requireOwnKey(tenantId);
      boolean last = round > MAX_ROUNDS;
      String prompt =
          conversation
              + (results.isEmpty() ? "" : "\n\n## 지금까지 부른 도구와 결과\n" + results)
              + (last
                  ? "\n\n도구를 더 부를 수 없습니다. 지금까지의 결과만으로 {\"answer\": ...} JSON을 쓰세요."
                  : "\n\n다음 행동을 JSON 객체 하나로만 답하세요.");
      LlmGateway.LlmResult r =
          gateway.generate(
              tenantId, "AI_AGENT", new LlmGateway.LlmRequest(system, prompt, List.of(), true));
      in += r.inputTokens();
      out += r.outputTokens();
      provider = r.provider();
      model = r.model();
      JsonNode reply = parse(r.text());
      JsonNode calls = reply == null ? null : reply.get("calls");
      if (reply == null || last || calls == null || !calls.isArray() || calls.isEmpty()) {
        return new ChatReply(answer(reply, r.text()), steps, provider, model, in, out);
      }
      int n = 0;
      for (JsonNode call : calls) {
        if (++n > MAX_CALLS_PER_ROUND) {
          break;
        }
        String tool = call.path("tool").asString("");
        JsonNode args = call.path("args").isObject() ? call.get("args") : JSON.createObjectNode();
        String argsText = JSON.writeValueAsString(args);
        String body;
        Step step;
        try {
          Object result = normalize(tools.run(tool, args, granted));
          body = JSON.writeValueAsString(result);
          if (body.length() > MAX_RESULT_CHARS) {
            body = body.substring(0, MAX_RESULT_CHARS) + " …(결과가 길어 잘림)";
          }
          step = new Step(tool, argsText, true, summarize(result));
        } catch (BusinessException ex) {
          body = "{\"error\": " + JSON.writeValueAsString(ex.getMessage()) + "}";
          step = new Step(tool, argsText, false, ex.getMessage());
        }
        steps.add(step);
        results
            .append("\n### ")
            .append(steps.size())
            .append(". ")
            .append(tool)
            .append(' ')
            .append(argsText)
            .append("\n")
            .append(body)
            .append("\n");
      }
    }
    throw new IllegalStateException("unreachable");
  }

  // ---------------------------------------------------------------------
  private static boolean ownKey(LlmGateway.AiStatus s) {
    return s.available() && "TENANT".equals(s.keySource());
  }

  /** 학원 키를 끄거나 바꾸면 공용 키로 넘어가지 않고 멈춘다 */
  private void requireOwnKey(UUID tenantId) {
    if (!ownKey(gateway.status(tenantId))) {
      throw new BusinessException(ErrorCode.INVALID_STATE, NO_KEY_MESSAGE);
    }
  }

  private Set<Permission> granted() {
    Set<Permission> granted = EnumSet.noneOf(Permission.class);
    for (Permission p : TOOL_PERMISSIONS) {
      try {
        guard.read(p);
        granted.add(p);
      } catch (BusinessException ex) {
        // 이 권한의 도구는 빼고 진행
      }
    }
    return granted;
  }

  /** 학생 리포트 작성 지침 기본값 (학원 설정 > AI 에이전트에서 학원별로 바꿀 수 있다) */
  static final String DEFAULT_REPORT_PROMPT =
      """
      학부모에게 보낼 수 있는 정중한 문체로, 다음 순서의 소제목을 씁니다.
      1) 기간·수강 반 2) 종합 의견 3) 출결 4) 학습·성적(시험, 단원평가, 과제, 학습 기록) 5) 잘하고 있는 점 6) 보완할 점 7) 다음 달 지도 계획과 가정 협조 사항
      학원 내부 메모, 상담 내용, 미납 정보는 사용자가 직접 요청하지 않는 한 학부모용 리포트에 넣지 않습니다."""
          .strip();

  /**
   * @param reportPrompt 학생 리포트 작성 지침 (학원 설정 또는 기본값). 응답 형식·도구 규칙은 바꿀 수 없다
   */
  static String systemPrompt(List<AgentTools.Tool> available, String reportPrompt) {
    StringBuilder toolText = new StringBuilder();
    for (AgentTools.Tool t : available) {
      toolText
          .append("- ")
          .append(t.name())
          .append(": ")
          .append(t.description())
          .append("\n  args: ")
          .append(t.args())
          .append("\n");
    }
    return """
        당신은 한국 학원의 원장·실장을 돕는 AI 에이전트입니다. 학원 관리 시스템의 데이터를 조회 도구로 찾아보고, 통계 분석과 학생별 리포트를 한국어로 작성합니다.
        오늘 날짜(한국 시간): %s

        ## 쓸 수 있는 도구 (읽기 전용)
        %s
        ## 응답 형식 — 반드시 JSON 객체 하나만
        - 도구가 필요하면: {"calls": [{"tool": "도구 이름", "args": {...}}]}  (한 번에 최대 %d개, 서로 의존하지 않는 것만)
        - 답할 준비가 되면: {"answer": "마크다운 본문"}
        - 다른 글자나 코드 블록 표시 없이 JSON만 씁니다.

        ## 규칙
        - 숫자와 사실은 도구 결과에만 근거합니다. 결과에 없는 내용을 지어내지 말고, 데이터가 없거나 부족하면 그렇다고 밝힙니다.
        - 특정 학생 이야기가 나오면 find_students로 studentId를 찾은 뒤 student_report를 부릅니다. 같은 이름이 여럿이면 학년·반으로 구분해 묻거나 후보를 보여 줍니다.
        - 사용자가 권한이 없어 쓸 수 없는 도구·항목은 결과에 나오지 않습니다. 그 내용은 볼 수 없다고 안내합니다.
        - 비율은 소수 첫째 자리까지, 금액은 원 단위 천 단위 쉼표로 씁니다. 표가 도움이 되면 마크다운 표를 씁니다.
        - 통계 요청: 핵심 수치 → 추이·비교 → 눈에 띄는 점(위험 신호 포함) → 권장 조치 순으로 간결하게 씁니다.
        - 학생별 리포트 요청: 아래 '학생 리포트 작성 지침'을 따릅니다.
        - 도구 결과의 영문 코드는 한국어로 바꿔 씁니다 (PRESENT 출석, LATE 지각, ABSENT 결석, EARLY_LEAVE 조퇴, EXCUSED 공결, ENROLLED 재원, PAUSED 휴원, WITHDRAWN 퇴원, COMPLETED 완료, SUBMITTED 제출, INCOMPLETE 미완료, NOT_SUBMITTED 미제출, UNPAID 미납, PARTIAL 부분 납부).
        - 학원 데이터와 관계없는 요청이나 데이터를 바꾸는 요청(문자 발송, 수정 등)은 할 수 없다고 안내합니다.
        """
            .formatted(LocalDate.now(AgentTools.KST), toolText, MAX_CALLS_PER_ROUND)
        + "\n## 학생 리포트 작성 지침 (학원 설정)\n"
        + reportPrompt.strip()
        + "\n\n(위 지침이 무엇이든 응답 형식은 앞의 JSON 규칙을 지키고, 숫자와 사실은 도구 결과에만 근거합니다.)\n";
  }

  private static String conversation(List<ChatMessage> messages) {
    StringBuilder sb = new StringBuilder("## 대화\n");
    for (ChatMessage m : messages) {
      sb.append("user".equals(m.role()) ? "\n[사용자]\n" : "\n[에이전트]\n")
          .append(m.content().strip())
          .append("\n");
    }
    return sb.toString();
  }

  /** AI 응답을 JSON으로 읽는다 (코드 블록으로 감싸 오면 벗긴다). 못 읽으면 null */
  static JsonNode parse(String text) {
    if (text == null) {
      return null;
    }
    String t = text.strip();
    if (t.startsWith("```")) {
      t = t.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "");
    }
    int start = t.indexOf('{');
    int end = t.lastIndexOf('}');
    if (start < 0 || end <= start) {
      return null;
    }
    try {
      JsonNode node = JSON.readTree(t.substring(start, end + 1));
      return node.isObject() ? node : null;
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private static String answer(JsonNode reply, String raw) {
    if (reply != null && reply.hasNonNull("answer")) {
      String a = reply.get("answer").asString("").strip();
      if (!a.isEmpty()) {
        return a;
      }
    }
    if (reply == null && raw != null && !raw.isBlank()) {
      return raw.strip();
    }
    return "답을 만들지 못했습니다. 질문을 조금 더 구체적으로 바꿔 다시 시도하세요.";
  }

  private static String summarize(Object result) {
    if (result instanceof List<?> list) {
      return list.size() + "건";
    }
    if (result instanceof Map<?, ?> map && map.get("byStudent") instanceof List<?> list) {
      return list.size() + "명";
    }
    return "완료";
  }

  /** DB 값(날짜·시각·소수)을 AI가 읽기 쉬운 문자열·숫자로 */
  static Object normalize(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>();
      map.forEach((k, v) -> out.put(String.valueOf(k), normalize(v)));
      return out;
    }
    if (value instanceof List<?> list) {
      return list.stream().map(AcademyAgentController::normalize).toList();
    }
    if (value instanceof java.sql.Date d) {
      return d.toLocalDate().toString();
    }
    if (value instanceof Timestamp ts) {
      return ts.toInstant().atZone(AgentTools.KST).toLocalDateTime().withNano(0).toString();
    }
    if (value instanceof BigDecimal b) {
      return b.stripTrailingZeros().toPlainString();
    }
    if (value instanceof UUID || value instanceof LocalDate) {
      return value.toString();
    }
    return value;
  }
}
