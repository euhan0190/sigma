package com.sigma.support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** 알림톡 대행사 흉내 서버. 받은 요청(경로·헤더·본문)을 기록하고 지정한 응답을 돌려준다. 실제 대행사 키 없이도 요청 형식(공식 문서 기준)을 검증할 수 있다. */
public final class FakeVendorServer implements AutoCloseable {

  public record Received(
      String method, String path, Map<String, List<String>> headers, String body) {
    public String header(String name) {
      return headers.entrySet().stream()
          .filter(e -> e.getKey().equalsIgnoreCase(name))
          .map(e -> e.getValue().getFirst())
          .findFirst()
          .orElse(null);
    }
  }

  private final HttpServer server;
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private volatile Function<Received, String> responder = r -> "{}";
  private volatile int status = 200;

  public FakeVendorServer() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext(
        "/",
        exchange -> {
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          Received r =
              new Received(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().getRawPath(),
                  Map.copyOf(exchange.getRequestHeaders()),
                  body);
          received.add(r);
          byte[] out = responder.apply(r).getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, out.length);
          exchange.getResponseBody().write(out);
          exchange.close();
        });
    server.start();
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public void respond(int status, Function<Received, String> responder) {
    this.status = status;
    this.responder = responder;
  }

  public List<Received> received() {
    return received;
  }

  public void clear() {
    received.clear();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
