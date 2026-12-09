package com.sigma.learning;

import com.sigma.ai.LlmGateway;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * AI 문항 생성: 요청을 프롬프트로 만들고, 응답 JSON을 검사해 저장할 문항으로 바꾼다.
 *
 * <p>잘못된 문항(유형·보기·정답 형식이 맞지 않음)은 버린다. 하나도 남지 않으면 502.
 */
@Component
class WorksheetAi {

  private static final Logger log = LoggerFactory.getLogger(WorksheetAi.class);

  record Unit(String title, String description) {}

  /**
   * 생성 요청
   *
   * @param fromFile 첨부 자료 기반인지
   */
  record Spec(
      String subject,
      String grade,
      List<Unit> units,
      int count,
      String level,
      Set<String> types,
      String instructions,
      boolean fromFile) {}

  record Generated(
      String title, List<WorksheetStore.QuestionInput> questions, String provider, String model) {}

  private static final String SYSTEM =
      """
      당신은 한국 초·중·고 교과 전문 교사이자 시험 문항 출제자입니다.
      요청한 학년·단원·난이도·유형·문항 수를 정확히 지켜, 학생이 바로 풀 수 있는 새 문항을 한국어로 만듭니다.

      규칙:
      - 출력은 JSON 객체 하나뿐입니다. 설명 문장이나 코드 블록 표시(```)를 붙이지 않습니다.
      - 수식은 LaTeX를 쓰지 말고 일반 텍스트로 씁니다. 예: x^2, √2, 3/4, ×, ÷, ≤, π
      - 그림이 꼭 필요한 문항은 만들지 않습니다(글로만 풀 수 있게).
      - 정답이 하나로 정해지게 만들고, 계산 결과를 스스로 검산합니다.
      - 객관식은 보기 5개(오답도 그럴듯하게), answer는 정답 보기 번호(1~5) 숫자 문자열입니다.
      - 단답형 answer는 최종 답만 씁니다(숫자·식·낱말). 같은 뜻의 다른 표기가 있으면 "|"로 이어 씁니다(예: "0.5|1/2").
      - 서술형 answer에는 모범 답안을, explanation에는 채점 기준을 씁니다.
      - explanation에는 풀이 과정을 2~5문장으로 씁니다.
      - level은 EASY, MEDIUM, HARD 중 하나입니다.

      출력 형식:
      {"title":"학습지 제목","questions":[{"type":"MULTIPLE_CHOICE|SHORT_ANSWER|ESSAY","stem":"문제","choices":["보기1","보기2","보기3","보기4","보기5"],"answer":"정답","explanation":"풀이","level":"EASY|MEDIUM|HARD","unit":"단원 이름"}]}
      객관식이 아니면 choices는 null입니다.
      """;

  private final LlmGateway gateway;

  WorksheetAi(LlmGateway gateway) {
    this.gateway = gateway;
  }

  Generated generate(UUID tenantId, Spec spec, List<LlmGateway.Attachment> attachments) {
    LlmGateway.LlmResult result =
        gateway.generate(
            tenantId,
            "WORKSHEET_GENERATE",
            new LlmGateway.LlmRequest(SYSTEM, prompt(spec), attachments, true));
    Generated g = parse(result.text(), spec);
    return new Generated(g.title(), g.questions(), result.provider(), result.model());
  }

  static String prompt(Spec s) {
    StringBuilder p = new StringBuilder();
    p.append("과목: ").append(s.subject()).append('\n');
    p.append("학년: ").append(s.grade()).append('\n');
    if (!s.units().isEmpty()) {
      p.append("단원:\n");
      for (Unit u : s.units()) {
        p.append("- ").append(u.title());
        if (u.description() != null && !u.description().isBlank()) {
          p.append(" (").append(u.description().strip()).append(')');
        }
        p.append('\n');
      }
    }
    if (s.fromFile()) {
      p.append(
          "첨부 자료를 분석해 다루는 개념·범위·문제 유형을 파악하고, 그 범위 안에서 새 문항을 만드세요. 자료의 문제를 그대로 베끼지 말고 숫자·상황을 바꿔 새로 만드세요.\n");
    }
    p.append("문항 수: ").append(s.count()).append("개 (정확히 이 개수)\n");
    p.append("난이도: ")
        .append(
            switch (s.level()) {
              case "EASY" -> "쉬움 (기본 개념 확인)";
              case "HARD" -> "어려움 (응용·심화)";
              case "MIXED" -> "섞어서 (쉬움 30%, 보통 40%, 어려움 30%)";
              default -> "보통 (교과서 수준)";
            })
        .append('\n');
    p.append("문항 유형: ")
        .append(
            String.join(
                ", ",
                s.types().stream()
                    .sorted()
                    .map(
                        t ->
                            switch (t) {
                              case "MULTIPLE_CHOICE" -> "객관식(MULTIPLE_CHOICE)";
                              case "SHORT_ANSWER" -> "단답형(SHORT_ANSWER)";
                              default -> "서술형(ESSAY)";
                            })
                    .toList()))
        .append(" — 여러 유형이면 고르게 섞으세요\n");
    if (s.instructions() != null && !s.instructions().isBlank()) {
      p.append("추가 요청: ").append(s.instructions().strip()).append('\n');
    }
    p.append("\n위 조건으로 학습지를 JSON으로 만드세요.");
    return p.toString();
  }

  /** AI 응답 문자열 → 문항. 요청 유형 밖의 문항과 형식이 틀린 문항은 버린다 */
  static Generated parse(String text, Spec spec) {
    JsonNode root = extractJson(text);
    List<WorksheetStore.QuestionInput> out = new ArrayList<>();
    String fallbackLevel = "MIXED".equals(spec.level()) ? "MEDIUM" : spec.level();
    for (JsonNode q : root.path("questions")) {
      if (out.size() >= spec.count()) {
        break;
      }
      String type = q.path("type").asString("").strip().toUpperCase(Locale.ROOT);
      if (!spec.types().contains(type)) {
        continue;
      }
      List<String> choices = null;
      String answer =
          q.path("answer").isNumber() ? q.path("answer").asString() : q.path("answer").asString("");
      if ("MULTIPLE_CHOICE".equals(type)) {
        choices = new ArrayList<>();
        for (JsonNode c : q.path("choices")) {
          choices.add(stripChoiceNumber(c.asString("")));
        }
        Integer n = AutoGrader.choiceNumber(answer);
        if (n == null) {
          // 정답을 보기 내용으로 준 경우
          int idx = choices.indexOf(stripChoiceNumber(answer));
          answer = idx >= 0 ? String.valueOf(idx + 1) : answer;
        }
      }
      String level = q.path("level").asString(fallbackLevel).strip().toUpperCase(Locale.ROOT);
      String explanation = q.path("explanation").asString("");
      try {
        out.add(
            WorksheetStore.validate(
                new WorksheetStore.QuestionInput(
                    type,
                    q.path("stem").asString(""),
                    choices,
                    answer,
                    explanation,
                    WorksheetStore.LEVELS.contains(level) ? level : fallbackLevel,
                    1),
                out.size()));
      } catch (BusinessException ex) {
        log.info("AI 문항을 버렸습니다: {}", ex.getMessage());
      }
    }
    if (out.isEmpty()) {
      throw new BusinessException(
          ErrorCode.EXTERNAL_SERVICE_ERROR, "AI 응답에서 쓸 수 있는 문항을 찾지 못했습니다. 다시 시도하세요.");
    }
    String title = root.path("title").asString("").strip();
    return new Generated(title.length() > 100 ? title.substring(0, 100) : title, out, null, null);
  }

  /** 코드 블록 표시나 앞뒤 설명이 붙어도 가장 바깥 JSON 객체를 찾는다 */
  static JsonNode extractJson(String text) {
    if (text == null) {
      throw invalid();
    }
    String t = text.strip();
    int start = t.indexOf('{');
    int end = t.lastIndexOf('}');
    if (start < 0 || end <= start) {
      throw invalid();
    }
    try {
      JsonNode node = WorksheetStore.JSON.readTree(t.substring(start, end + 1));
      if (!node.isObject()) {
        throw invalid();
      }
      return node;
    } catch (BusinessException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw invalid();
    }
  }

  private static BusinessException invalid() {
    return new BusinessException(
        ErrorCode.EXTERNAL_SERVICE_ERROR, "AI 응답을 해석하지 못했습니다(JSON 형식 아님). 다시 시도하세요.");
  }

  /** "① 3", "1) 3", "(1) 3" 같은 번호 머리를 뗀다 */
  static String stripChoiceNumber(String s) {
    return s.strip().replaceFirst("^(\\(?[1-9][).]|[①-⑨])\\s*", "").strip();
  }
}
