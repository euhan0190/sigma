package com.sigma.ai;

/** 지원하는 AI 공급자. 기본 모델·주소와 첨부 파일 지원 여부. */
enum LlmProvider {
  CLAUDE("Claude(Anthropic)", "claude-opus-5-5", "https://api.anthropic.com", true, true),
  OPENAI("OpenAI", "gpt-4.1", "https://api.openai.com/v1", true, true),
  GEMINI(
      "Google Gemini",
      "gemini-2.5-flash",
      "https://generativelanguage.googleapis.com/v1beta",
      true,
      true),
  /** 이미지는 못 읽는다. PDF는 서버가 글자를 뽑아 보낸다 */
  DEEPSEEK("DeepSeek", "deepseek-chat", "https://api.deepseek.com", true, false);

  private final String label;
  private final String defaultModel;
  private final String defaultBaseUrl;
  private final boolean supportsFiles;
  private final boolean supportsImages;

  LlmProvider(
      String label,
      String defaultModel,
      String defaultBaseUrl,
      boolean supportsFiles,
      boolean supportsImages) {
    this.label = label;
    this.defaultModel = defaultModel;
    this.defaultBaseUrl = defaultBaseUrl;
    this.supportsFiles = supportsFiles;
    this.supportsImages = supportsImages;
  }

  String label() {
    return label;
  }

  String defaultModel() {
    return defaultModel;
  }

  String defaultBaseUrl() {
    return defaultBaseUrl;
  }

  boolean supportsFiles() {
    return supportsFiles;
  }

  boolean supportsImages() {
    return supportsImages;
  }

  static LlmProvider parse(String value) {
    try {
      return LlmProvider.valueOf(value);
    } catch (IllegalArgumentException | NullPointerException ex) {
      throw new com.sigma.shared.error.BusinessException(
          com.sigma.shared.error.ErrorCode.NOT_FOUND, "알 수 없는 AI 공급자입니다: " + value);
    }
  }
}
