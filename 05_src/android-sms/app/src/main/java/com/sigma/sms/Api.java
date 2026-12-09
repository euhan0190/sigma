package com.sigma.sms;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/** 학원 서버의 휴대폰 문자 API (/api/v1/sms-device). 메인 스레드에서 부르지 않는다. */
final class Api {

  static final String TOKEN_HEADER = "X-Device-Token";

  /** 서버가 거절한 요청 (status, code, message) */
  static final class ApiException extends IOException {
    final int status;
    final String code;

    ApiException(int status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }

    boolean revoked() {
      return status == 401;
    }
  }

  private Api() {}

  /** 서버 주소 정리: 끝의 / 제거, 스킴이 없으면 http:// */
  static String normalizeServer(String server) {
    String s = server.trim().replaceAll("/+$", "");
    if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
    return s;
  }

  static JSONObject post(String server, String path, String token, JSONObject body)
      throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(server + path).openConnection();
    try {
      c.setConnectTimeout(15000);
      c.setReadTimeout(30000);
      c.setRequestMethod("POST");
      c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
      c.setRequestProperty("Accept", "application/json");
      if (token != null && !token.isEmpty()) c.setRequestProperty(TOKEN_HEADER, token);
      byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
      try (OutputStream os = c.getOutputStream()) {
        os.write(out);
      }
      int status = c.getResponseCode();
      String text = read(status >= 400 ? c.getErrorStream() : c.getInputStream());
      JSONObject json;
      try {
        json = text.isEmpty() ? new JSONObject() : new JSONObject(text);
      } catch (JSONException e) {
        throw new ApiException(status, "BAD_RESPONSE", "서버 응답을 읽지 못했습니다 (HTTP " + status + ")");
      }
      if (status >= 400) {
        String message = json.optString("message", json.optString("detail", ""));
        throw new ApiException(
            status,
            json.optString("code", "HTTP_" + status),
            message.isEmpty() ? "서버 오류 (HTTP " + status + ")" : message);
      }
      return json;
    } finally {
      c.disconnect();
    }
  }

  private static String read(InputStream in) throws IOException {
    if (in == null) return "";
    try (InputStream is = in) {
      ByteArrayOutputStream buf = new ByteArrayOutputStream();
      byte[] b = new byte[8192];
      int n;
      while ((n = is.read(b)) > 0) buf.write(b, 0, n);
      return buf.toString("UTF-8");
    }
  }
}
