package com.sigma.support;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** 통합 테스트용 HTTP 호출 도우미 (실제 보안 필터 체인 포함). */
public final class ApiClient {

  private static final JsonMapper JSON = JsonMapper.shared();
  private final MockMvc mvc;

  public ApiClient(WebApplicationContext context) {
    this.mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  public record Response(int status, String body, MockHttpServletResponse raw) {
    public <T> T json(String path) {
      return JsonPath.read(body, path);
    }

    public Cookie cookie(String name) {
      return raw.getCookie(name);
    }
  }

  public Response get(String path, String token) {
    return call(MockMvcRequestBuilders.get(path), token, null, null);
  }

  public Response get(String path, String token, Cookie cookie) {
    return call(MockMvcRequestBuilders.get(path), token, null, cookie);
  }

  /** POST는 화면처럼 매번 새 멱등 키를 붙인다 (Idempotency-Key 필수 API 대응). 키를 정하려면 {@link #send} */
  public Response post(String path, String token, Object body) {
    return post(path, token, body, null);
  }

  public Response post(String path, String token, Object body, Cookie cookie) {
    return call(
        MockMvcRequestBuilders.post(path).header("Idempotency-Key", UUID.randomUUID().toString()),
        token,
        body,
        cookie);
  }

  public Response put(String path, String token, Object body) {
    return call(MockMvcRequestBuilders.put(path), token, body, null);
  }

  public Response delete(String path, String token) {
    return call(MockMvcRequestBuilders.delete(path), token, null, null);
  }

  /** 헤더·접속 IP를 지정하는 요청 (공개 API의 IP별 요청 제한, 비밀번호·토큰 헤더 확인용) */
  public Response send(
      String method,
      String path,
      String token,
      Object body,
      Map<String, String> headers,
      String remoteAddr) {
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method), path);
    headers.forEach(request::header);
    if (remoteAddr != null) {
      request.with(
          r -> {
            r.setRemoteAddr(remoteAddr);
            return r;
          });
    }
    return call(request, token, body, null);
  }

  /** multipart/form-data 요청 (파라미터는 같은 이름을 여러 번 줄 수 있다) */
  public Response multipart(
      String path, String token, Map<String, List<String>> params, List<MockMultipartFile> files) {
    var request = MockMvcRequestBuilders.multipart(path);
    params.forEach((name, values) -> values.forEach(v -> request.param(name, v)));
    files.forEach(request::file);
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    try {
      MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
      response.setCharacterEncoding("UTF-8");
      return new Response(response.getStatus(), response.getContentAsString(), response);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  private Response call(
      MockHttpServletRequestBuilder request, String token, Object body, Cookie cookie) {
    try {
      if (token != null) {
        request.header("Authorization", "Bearer " + token);
      }
      if (body != null) {
        request
            .contentType(MediaType.APPLICATION_JSON)
            .content(body instanceof String s ? s : JSON.writeValueAsString(body));
      }
      if (cookie != null) {
        request.cookie(cookie);
      }
      MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
      response.setCharacterEncoding("UTF-8");
      return new Response(response.getStatus(), response.getContentAsString(), response);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  /** 로그인 → 학원 선택 → Access 토큰 */
  public String loginToTenant(String loginId, String password) {
    Response login =
        post("/api/v1/auth/login", null, Map.of("loginId", loginId, "password", password));
    if (login.status() != 200) {
      throw new IllegalStateException("로그인 실패: " + login.body());
    }
    List<String> tenants = login.json("$.tenants[*].tenantId");
    Response session =
        post(
            "/api/v1/auth/tenant-session",
            login.json("$.loginToken"),
            Map.of("tenantId", tenants.getFirst()));
    return session.json("$.accessToken");
  }

  /** 로그인 → 운영 콘솔 → Access 토큰 */
  public String loginToPlatform(String loginId, String password) {
    Response login =
        post("/api/v1/auth/login", null, Map.of("loginId", loginId, "password", password));
    Response session =
        post("/api/v1/auth/tenant-session", login.json("$.loginToken"), Map.of("platform", true));
    return session.json("$.accessToken");
  }
}
