package com.sigma.learning;

import java.math.BigDecimal;
import java.math.MathContext;
import java.text.Normalizer;
import java.util.Locale;

/**
 * 객관식·단답형 자동 채점.
 *
 * <ul>
 *   <li>객관식: 정답 보기 번호(1부터)와 비교. ①②… 같은 원 숫자도 받는다
 *   <li>단답형: 정답을 "|"로 나눈 여러 답 중 하나와 같으면 정답. 공백·대소문자·전각 문자를 무시하고, 숫자(분수 3/4, 소수, 쉼표 포함)는 값으로 비교
 *   <li>서술형: 자동 채점하지 않는다(null)
 * </ul>
 */
final class AutoGrader {

  private AutoGrader() {}

  /** 맞으면 true, 틀리면 false, 자동 채점 대상이 아니면 null */
  static Boolean grade(String type, String answerKey, String response) {
    if (response == null || response.isBlank()) {
      return "ESSAY".equals(type) ? null : Boolean.FALSE;
    }
    return switch (type) {
      case "MULTIPLE_CHOICE" -> {
        Integer key = choiceNumber(answerKey);
        Integer given = choiceNumber(response);
        yield key != null && key.equals(given);
      }
      case "SHORT_ANSWER" -> shortAnswer(answerKey, response);
      default -> null;
    };
  }

  static Integer choiceNumber(String s) {
    if (s == null) {
      return null;
    }
    String t = normalize(s).replaceAll("[번.)]", "");
    if (t.length() == 1 && t.charAt(0) >= '①' && t.charAt(0) <= '⑨') {
      return t.charAt(0) - '①' + 1;
    }
    try {
      return Integer.parseInt(t);
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private static boolean shortAnswer(String key, String response) {
    if (key == null) {
      return false;
    }
    String given = normalize(response);
    BigDecimal givenNumber = number(given);
    for (String candidate : key.split("\\|")) {
      String c = normalize(candidate);
      if (c.isEmpty()) {
        continue;
      }
      if (c.equals(given)) {
        return true;
      }
      BigDecimal n = number(c);
      if (n != null && givenNumber != null && n.compareTo(givenNumber) == 0) {
        return true;
      }
    }
    return false;
  }

  /** 전각→반각, 공백 제거, 소문자 */
  static String normalize(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFKC)
        .replaceAll("\\s+", "")
        .toLowerCase(Locale.ROOT);
  }

  /** 숫자로 읽을 수 있으면 값 (3/4, -1.5, 1,000). 끝의 단위·마침표는 무시하지 않는다 */
  static BigDecimal number(String s) {
    String t = s.replace(",", "");
    try {
      int slash = t.indexOf('/');
      if (slash > 0 && slash == t.lastIndexOf('/')) {
        BigDecimal num = new BigDecimal(t.substring(0, slash));
        BigDecimal den = new BigDecimal(t.substring(slash + 1));
        if (den.signum() == 0) {
          return null;
        }
        return num.divide(den, MathContext.DECIMAL64).stripTrailingZeros();
      }
      return new BigDecimal(t).round(MathContext.DECIMAL64).stripTrailingZeros();
    } catch (NumberFormatException | ArithmeticException ex) {
      return null;
    }
  }
}
