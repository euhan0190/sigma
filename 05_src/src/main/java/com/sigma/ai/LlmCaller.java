package com.sigma.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.Base64PdfSource;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.DocumentBlockParam;
import com.anthropic.models.messages.ImageBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 공급자별 API 호출. Claude는 공식 Java SDK, 나머지는 HTTP로 부른다.
 *
 * <p>첨부: PDF·이미지는 공급자가 직접 읽게 보내고(DeepSeek은 PDF 글자를 뽑아 보내고 이미지는 거절), 텍스트 파일은 프롬프트에 붙인다.
 */
@Component
class LlmCaller {

  private static final Logger log = LoggerFactory.getLogger(LlmCaller.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final Duration TIMEOUT = Duration.ofSeconds(180);
  private static final long MAX_TOKENS = 16000L;

  /** 노력 수준(effort)을 받는 Claude 모델 */
  private static final Pattern EFFORT_MODELS =
      Pattern.compile("^claude-(opus|sonnet|haiku|fable|mythos)-[5-9].*");

  /** 서버 측 거절 대체(fallbacks: "default")를 받는 Claude 모델 */
  private static final Set<String> FALLBACK_MODELS =
      Set.of("claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5");

  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  /** 호출 설정 (복호화된 키 포함 — 로그에 남기지 않는다) */
  record Config(LlmProvider provider, String model, String baseUrl, String apiKey) {

    String base() {
      String b = baseUrl == null || baseUrl.isBlank() ? provider.defaultBaseUrl() : baseUrl;
      return b.strip().replaceAll("/+$", "");
    }
  }

  record Output(String text, long inputTokens, long outputTokens) {}

  /** 공급자 오류. 메시지는 화면에 그대로 보여준다 */
  static final class CallException extends RuntimeException {
    CallException(String message) {
      super(message);
    }
  }

  Output call(Config c, LlmGateway.LlmRequest r) {
    return switch (c.provider()) {
      case CLAUDE -> claude(c, r);
      case OPENAI -> openAiCompatible(c, r, true);
      case DEEPSEEK -> openAiCompatible(c, r, false);
      case GEMINI -> gemini(c, r);
    };
  }

  // ---------------------------------------------------------------------
  // Claude (공식 SDK)
  // ---------------------------------------------------------------------
  private Output claude(Config c, LlmGateway.LlmRequest r) {
    AnthropicOkHttpClient.Builder builder =
        AnthropicOkHttpClient.builder().apiKey(c.apiKey()).timeout(TIMEOUT).maxRetries(2);
    if (c.baseUrl() != null && !c.baseUrl().isBlank()) {
      builder.baseUrl(c.base());
    }
    AnthropicClient client = builder.build();
    try {
      List<ContentBlockParam> blocks = new ArrayList<>();
      StringBuilder extraText = new StringBuilder();
      for (LlmGateway.Attachment a : r.attachments()) {
        if (isPdf(a)) {
          blocks.add(
              ContentBlockParam.ofDocument(
                  DocumentBlockParam.builder()
                      .source(Base64PdfSource.builder().data(base64(a.data())).build())
                      .title(a.fileName())
                      .build()));
        } else if (isImage(a)) {
          blocks.add(
              ContentBlockParam.ofImage(
                  ImageBlockParam.builder()
                      .source(
                          Base64ImageSource.builder()
                              .data(base64(a.data()))
                              .mediaType(Base64ImageSource.MediaType.of(imageType(a)))
                              .build())
                      .build()));
        } else {
          extraText.append(textAttachment(a));
        }
      }
      blocks.add(
          ContentBlockParam.ofText(TextBlockParam.builder().text(extraText + r.prompt()).build()));
      MessageCreateParams.Builder params =
          MessageCreateParams.builder()
              .model(c.model())
              .maxTokens(MAX_TOKENS)
              .system(r.system())
              .addUserMessageOfBlockParams(blocks);
      if (EFFORT_MODELS.matcher(c.model()).matches()) {
        params.outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build());
      }
      if (FALLBACK_MODELS.contains(c.model())) {
        // 안전 분류기가 거절하면 서버가 다른 모델로 대신 답하게 한다
        params.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01");
        params.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
      }
      Message message = client.messages().create(params.build());
      if (message.stopReason().map(StopReason.REFUSAL::equals).orElse(false)) {
        throw new CallException("AI가 이 요청을 처리하지 않았습니다(안전 정책). 자료나 추가 요청 내용을 바꿔 다시 시도하세요.");
      }
      if (message.stopReason().map(StopReason.MAX_TOKENS::equals).orElse(false)) {
        throw new CallException("AI 응답이 너무 길어 잘렸습니다. 문항 수를 줄여 다시 시도하세요.");
      }
      StringBuilder text = new StringBuilder();
      message.content().forEach(b -> b.text().ifPresent(t -> text.append(t.text())));
      return new Output(
          text.toString(), message.usage().inputTokens(), message.usage().outputTokens());
    } catch (UnauthorizedException | PermissionDeniedException ex) {
      throw new CallException("Claude API 키가 올바르지 않거나 권한이 없습니다.");
    } catch (RateLimitException ex) {
      throw new CallException("Claude API 요청 한도를 넘었습니다. 잠시 후 다시 시도하세요.");
    } catch (AnthropicServiceException ex) {
      throw new CallException(
          "Claude API 오류 (HTTP " + ex.statusCode() + "): " + shorten(ex.getMessage()));
    } catch (AnthropicIoException ex) {
      throw new CallException("Claude API에 연결하지 못했습니다: " + shorten(ex.getMessage()));
    } finally {
      client.close();
    }
  }

  // ---------------------------------------------------------------------
  // OpenAI · DeepSeek (chat completions)
  // ---------------------------------------------------------------------
  private Output openAiCompatible(Config c, LlmGateway.LlmRequest r, boolean multimodal) {
    ObjectNode body = JSON.createObjectNode();
    body.put("model", c.model());
    ArrayNode messages = body.putArray("messages");
    ObjectNode system = messages.addObject();
    system.put("role", "system");
    system.put("content", r.system());
    ObjectNode user = messages.addObject();
    user.put("role", "user");
    StringBuilder extraText = new StringBuilder();
    if (multimodal) {
      ArrayNode parts = user.putArray("content");
      for (LlmGateway.Attachment a : r.attachments()) {
        if (isImage(a)) {
          ObjectNode p = parts.addObject();
          p.put("type", "image_url");
          p.putObject("image_url").put("url", dataUrl(imageType(a), a.data()));
        } else if (isPdf(a)) {
          ObjectNode p = parts.addObject();
          p.put("type", "file");
          ObjectNode f = p.putObject("file");
          f.put("filename", a.fileName());
          f.put("file_data", dataUrl("application/pdf", a.data()));
        } else {
          extraText.append(textAttachment(a));
        }
      }
      ObjectNode text = parts.addObject();
      text.put("type", "text");
      text.put("text", extraText + r.prompt());
    } else {
      for (LlmGateway.Attachment a : r.attachments()) {
        if (isImage(a)) {
          throw new CallException(
              c.provider().label() + "는 이미지를 읽지 못합니다. PDF나 텍스트 파일을 쓰거나 다른 AI를 선택하세요.");
        }
        extraText.append(isPdf(a) ? pdfText(a) : textAttachment(a));
      }
      user.put("content", extraText + r.prompt());
    }
    if (r.json()) {
      body.putObject("response_format").put("type", "json_object");
    }
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(c.base() + "/chat/completions"))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + c.apiKey())
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
            .build();
    JsonNode root = send(c, request);
    JsonNode choice = root.path("choices").path(0);
    String finish = choice.path("finish_reason").asString("");
    if ("length".equals(finish)) {
      throw new CallException("AI 응답이 너무 길어 잘렸습니다. 문항 수를 줄여 다시 시도하세요.");
    }
    if ("content_filter".equals(finish)) {
      throw new CallException("AI가 이 요청을 처리하지 않았습니다(안전 정책). 내용을 바꿔 다시 시도하세요.");
    }
    JsonNode usage = root.path("usage");
    return new Output(
        choice.path("message").path("content").asString(""),
        usage.path("prompt_tokens").asLong(0),
        usage.path("completion_tokens").asLong(0));
  }

  // ---------------------------------------------------------------------
  // Gemini (generateContent)
  // ---------------------------------------------------------------------
  private Output gemini(Config c, LlmGateway.LlmRequest r) {
    ObjectNode body = JSON.createObjectNode();
    body.putObject("systemInstruction").putArray("parts").addObject().put("text", r.system());
    ObjectNode content = body.putArray("contents").addObject();
    content.put("role", "user");
    ArrayNode parts = content.putArray("parts");
    StringBuilder extraText = new StringBuilder();
    for (LlmGateway.Attachment a : r.attachments()) {
      if (isImage(a) || isPdf(a)) {
        ObjectNode inline = parts.addObject().putObject("inline_data");
        inline.put("mime_type", isPdf(a) ? "application/pdf" : imageType(a));
        inline.put("data", base64(a.data()));
      } else {
        extraText.append(textAttachment(a));
      }
    }
    parts.addObject().put("text", extraText + r.prompt());
    if (r.json()) {
      body.putObject("generationConfig").put("responseMimeType", "application/json");
    }
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create(
                    c.base()
                        + "/models/"
                        + URLEncoder.encode(c.model(), StandardCharsets.UTF_8)
                        + ":generateContent"))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", c.apiKey())
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
            .build();
    JsonNode root = send(c, request);
    JsonNode candidate = root.path("candidates").path(0);
    String finish = candidate.path("finishReason").asString("");
    if ("SAFETY".equals(finish) || root.path("promptFeedback").has("blockReason")) {
      throw new CallException("AI가 이 요청을 처리하지 않았습니다(안전 정책). 내용을 바꿔 다시 시도하세요.");
    }
    if ("MAX_TOKENS".equals(finish)) {
      throw new CallException("AI 응답이 너무 길어 잘렸습니다. 문항 수를 줄여 다시 시도하세요.");
    }
    StringBuilder text = new StringBuilder();
    for (JsonNode p : candidate.path("content").path("parts")) {
      text.append(p.path("text").asString(""));
    }
    JsonNode usage = root.path("usageMetadata");
    return new Output(
        text.toString(),
        usage.path("promptTokenCount").asLong(0),
        usage.path("candidatesTokenCount").asLong(0));
  }

  // ---------------------------------------------------------------------
  // 공통
  // ---------------------------------------------------------------------
  private JsonNode send(Config c, HttpRequest request) {
    HttpResponse<String> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException ex) {
      throw new CallException(
          c.provider().label() + " API에 연결하지 못했습니다: " + shorten(ex.getMessage()));
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new CallException("AI 호출이 중단되었습니다.");
    }
    JsonNode root;
    try {
      root = JSON.readTree(response.body());
    } catch (Exception ex) {
      root = JSON.createObjectNode();
    }
    int status = response.statusCode();
    if (status == 401 || status == 403) {
      throw new CallException(c.provider().label() + " API 키가 올바르지 않거나 권한이 없습니다.");
    }
    if (status == 429) {
      throw new CallException(c.provider().label() + " API 요청 한도를 넘었습니다. 잠시 후 다시 시도하세요.");
    }
    if (status >= 300) {
      JsonNode error = root.path("error");
      String detail =
          error.isObject() ? error.path("message").asString("") : error.asString(response.body());
      log.warn("{} API 오류 HTTP {}: {}", c.provider(), status, shorten(detail));
      throw new CallException(
          c.provider().label() + " API 오류 (HTTP " + status + "): " + shorten(detail));
    }
    return root;
  }

  static boolean isPdf(LlmGateway.Attachment a) {
    return "application/pdf".equals(a.contentType()) || a.fileName().toLowerCase().endsWith(".pdf");
  }

  static boolean isImage(LlmGateway.Attachment a) {
    return a.contentType() != null && a.contentType().startsWith("image/");
  }

  private static String imageType(LlmGateway.Attachment a) {
    return "image/jpg".equals(a.contentType()) ? "image/jpeg" : a.contentType();
  }

  private static String textAttachment(LlmGateway.Attachment a) {
    return "[첨부 파일: "
        + a.fileName()
        + "]\n"
        + new String(a.data(), StandardCharsets.UTF_8)
        + "\n[첨부 끝]\n\n";
  }

  private static String pdfText(LlmGateway.Attachment a) {
    try (PDDocument doc = Loader.loadPDF(a.data())) {
      String text = new PDFTextStripper().getText(doc);
      if (text.isBlank()) {
        throw new CallException("PDF에서 글자를 찾지 못했습니다(스캔 이미지 PDF). 이미지를 읽는 다른 AI를 선택하세요.");
      }
      return "[첨부 PDF: " + a.fileName() + "]\n" + text + "\n[첨부 끝]\n\n";
    } catch (IOException ex) {
      throw new CallException("PDF 파일을 읽지 못했습니다: " + shorten(ex.getMessage()));
    }
  }

  private static String base64(byte[] data) {
    return Base64.getEncoder().encodeToString(data);
  }

  private static String dataUrl(String type, byte[] data) {
    return "data:" + type + ";base64," + base64(data);
  }

  static String shorten(String s) {
    if (s == null) {
      return "";
    }
    return s.length() > 300 ? s.substring(0, 300) + "…" : s;
  }
}
