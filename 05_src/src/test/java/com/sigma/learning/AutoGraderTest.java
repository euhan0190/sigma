package com.sigma.learning;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AutoGraderTest {

  @Test
  @DisplayName("객관식: 번호·원 숫자·'2번' 모두 같은 답")
  void multipleChoice() {
    assertThat(AutoGrader.grade("MULTIPLE_CHOICE", "2", "②")).isTrue();
    assertThat(AutoGrader.grade("MULTIPLE_CHOICE", "2", "2번")).isTrue();
    assertThat(AutoGrader.grade("MULTIPLE_CHOICE", "2", "3")).isFalse();
    assertThat(AutoGrader.grade("MULTIPLE_CHOICE", "2", "")).isFalse();
  }

  @Test
  @DisplayName("단답형: 공백·대소문자·전각 무시, 분수·소수·쉼표 숫자는 값으로 비교, | 로 여러 정답")
  void shortAnswer() {
    assertThat(AutoGrader.grade("SHORT_ANSWER", "0.5|1/2", "2/4")).isTrue();
    assertThat(AutoGrader.grade("SHORT_ANSWER", "1000", "1,000")).isTrue();
    assertThat(AutoGrader.grade("SHORT_ANSWER", "x=2", " X = 2 ")).isTrue();
    assertThat(AutoGrader.grade("SHORT_ANSWER", "12", "１２")).isTrue();
    assertThat(AutoGrader.grade("SHORT_ANSWER", "삼각형", "사각형")).isFalse();
    assertThat(AutoGrader.grade("ESSAY", "모범답안", "답")).isNull();
  }

  @Test
  @DisplayName("AI 응답: 코드 블록·앞뒤 설명을 걷어내고, 유형 밖·형식이 틀린 문항은 버린다")
  void parseAiResponse() {
    String text =
        """
        다음은 학습지입니다.
        ```json
        {"title":"t","questions":[
          {"type":"MULTIPLE_CHOICE","stem":"q1","choices":["1) 가","2) 나","3) 다"],"answer":"나"},
          {"type":"MULTIPLE_CHOICE","stem":"q2","choices":["가"],"answer":"1"},
          {"type":"ESSAY","stem":"q3","answer":"a"},
          {"type":"SHORT_ANSWER","stem":"q4","answer":"4"}
        ]}
        ```
        """;
    WorksheetAi.Generated g =
        WorksheetAi.parse(
            text,
            new WorksheetAi.Spec(
                "수학",
                "중1",
                List.of(),
                5,
                "MEDIUM",
                Set.of("MULTIPLE_CHOICE", "SHORT_ANSWER"),
                null,
                false));
    assertThat(g.questions())
        .extracting(WorksheetStore.QuestionInput::stem)
        .containsExactly("q1", "q4");
    assertThat(g.questions().getFirst().answer()).isEqualTo("2");
    assertThat(g.questions().getFirst().choices()).containsExactly("가", "나", "다");
  }
}
