package com.sigma.shared.security;

import com.sigma.shared.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** 보안 필터 단계(컨트롤러 밖)의 401·403도 RFC 9457 형식으로 응답한다. 필드가 고정이라 직접 직렬화한다. */
final class ProblemResponses {

  private ProblemResponses() {}

  static void write(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String detail)
      throws IOException {
    response.setStatus(code.status().value());
    response.setContentType("application/problem+json");
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    String body =
        "{\"type\":"
            + quote(code.typeUri())
            + ",\"title\":"
            + quote(code.title())
            + ",\"status\":"
            + code.status().value()
            + ",\"code\":"
            + quote(code.name())
            + ",\"detail\":"
            + quote(detail == null ? code.title() : detail)
            + ",\"instance\":"
            + quote(request.getRequestURI())
            + "}";
    response.getWriter().write(body);
  }

  private static String quote(String s) {
    StringBuilder sb = new StringBuilder("\"");
    for (char c : s.toCharArray()) {
      if (c == '"' || c == '\\') {
        sb.append('\\').append(c);
      } else if (c < 0x20) {
        sb.append(String.format("\\u%04x", (int) c));
      } else {
        sb.append(c);
      }
    }
    return sb.append('"').toString();
  }
}
