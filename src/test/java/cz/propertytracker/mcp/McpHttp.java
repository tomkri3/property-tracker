package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A raw JSON-RPC client for {@code /mcp} (streamable HTTP, one request per POST), for protocol and
 * tool tests.
 */
final class McpHttp {

  static final String TOKEN = "test-mcp-token";
  static final String ACCEPT = "application/json, text/event-stream";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  private final int port;
  private final AtomicInteger ids = new AtomicInteger();

  McpHttp(int port) {
    this.port = port;
  }

  /** POSTs {@code body} to {@code /mcp} with the token and the usual headers. */
  HttpResponse<String> post(String body) throws IOException, InterruptedException {
    return post(body, TOKEN, Map.of());
  }

  HttpResponse<String> post(String body, String token, Map<String, String> headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .header("Content-Type", "application/json")
            .header("Accept", ACCEPT);
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    headers.forEach(b::header);
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  HttpResponse<String> send(String method, String token) throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .header("Accept", ACCEPT);
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  /** A JSON-RPC request body. */
  String request(String method, Object params) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("jsonrpc", "2.0");
    m.put("id", ids.incrementAndGet());
    m.put("method", method);
    if (params != null) {
      m.put("params", params);
    }
    return JSON.writeValueAsString(m);
  }

  /** Sends a request and returns the JSON-RPC response (HTTP 200 asserted). */
  JsonNode rpc(String method, Object params) throws IOException, InterruptedException {
    HttpResponse<String> r = post(request(method, params));
    assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    assertThat(r.headers().firstValue("Content-Type"))
        .hasValueSatisfying(ct -> assertThat(ct).startsWith("application/json"));
    return JSON.readTree(r.body());
  }

  /** A {@code tools/call}; returns the {@code result} (CallToolResult). */
  JsonNode call(String tool, Map<String, Object> arguments)
      throws IOException, InterruptedException {
    JsonNode response = rpc("tools/call", Map.of("name", tool, "arguments", arguments));
    assertThat(response.has("error")).as(response.toString()).isFalse();
    return response.get("result");
  }

  /** The JSON text of a CallToolResult, parsed. */
  static JsonNode text(JsonNode result) {
    JsonNode content = result.get("content");
    assertThat(content.size()).isEqualTo(1);
    assertThat(content.get(0).get("type").asString()).isEqualTo("text");
    return JSON.readTree(content.get(0).get("text").asString());
  }

  static boolean isError(JsonNode result) {
    return result.has("isError") && result.get("isError").asBoolean();
  }
}
