package com.sigma.messaging;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 알림톡 템플릿의 치환 변수 #{이름} 처리. 카카오 심사를 받은 템플릿 본문과 같은 형식이다. */
public final class TemplateText {

  private static final Pattern VARIABLE = Pattern.compile("#\\{([^{}]{1,30})}");

  private TemplateText() {}

  public static Set<String> variables(String content) {
    Set<String> names = new LinkedHashSet<>();
    Matcher m = VARIABLE.matcher(content == null ? "" : content);
    while (m.find()) {
      names.add(m.group(1));
    }
    return names;
  }

  public static String render(String content, Map<String, String> values) {
    Matcher m = VARIABLE.matcher(content == null ? "" : content);
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      m.appendReplacement(sb, Matcher.quoteReplacement(values.getOrDefault(m.group(1), "")));
    }
    m.appendTail(sb);
    return sb.toString();
  }
}
