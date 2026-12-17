package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * The MCP endpoint at the protocol level: the bearer token (401), the initialize handshake and
 * version negotiation, {@code notifications/initialized} (202), {@code ping}, {@code tools/list}
 * with every schema, JSON-RPC errors, the transport rules (GET 405, Origin 403, Accept 400), and
 * the official MCP Java SDK client against the server.
 */
@WatchlistIntegrationTest
class McpProtocolIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  McpHttp mcp;

  @BeforeEach
  void setUp() {
    mcp = new McpHttp(port);
    new TestListings(jdbc).truncate();
  }

  static Map<String, Object> initializeParams(String version) {
    return Map.of(
        "protocolVersion",
        version,
        "capabilities",
        Map.of(),
        "clientInfo",
        Map.of("name", "test-client", "version", "1.0"));
  }

  @Test
  void withoutTheTokenEveryRequestIs401() throws Exception {
    String init = mcp.request("initialize", initializeParams("2025-06-18"));
    for (String token : new String[] {null, "wrong", ""}) {
      HttpResponse<String> r = mcp.post(init, token, Map.of());
      assertThat(r.statusCode()).isEqualTo(401);
      assertThat(r.headers().firstValue("WWW-Authenticate")).contains("Bearer");
      assertThat(r.body()).doesNotContain("protocolVersion");
    }
    String call =
        mcp.request(
            "tools/call",
            Map.of(
                "name",
                "add_to_watchlist",
                "arguments",
                Map.of("url", "https://www.sreality.cz/detail/prodej/byt/3+1/x/9000000006")));
    assertThat(mcp.post(call, null, Map.of()).statusCode()).isEqualTo(401);
    assertThat(mcp.send("GET", null).statusCode()).isEqualTo(401);
    assertThat(mcp.send("DELETE", null).statusCode()).isEqualTo(401);
    assertThat(jdbc.sql("select count(*) from watchlist").query(Integer.class).single()).isZero();
  }

  @Test
  void theInitializeHandshake() throws Exception {
    JsonNode init = mcp.rpc("initialize", initializeParams("2025-06-18"));
    assertThat(init.get("jsonrpc").asString()).isEqualTo("2.0");
    JsonNode result = init.get("result");
    assertThat(result.get("protocolVersion").asString()).isEqualTo("2025-06-18");
    assertThat(result.get("serverInfo").get("name").asString()).isEqualTo("property-tracker");
    assertThat(result.get("capabilities").has("tools")).isTrue();
    assertThat(result.get("capabilities").has("resources")).isFalse();
    assertThat(result.get("instructions").asString()).contains("CZK");

    HttpResponse<String> initialized =
        mcp.post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
    assertThat(initialized.statusCode()).isEqualTo(202);
    assertThat(initialized.body()).isEmpty();

    JsonNode ping = mcp.rpc("ping", null);
    assertThat(ping.get("result").isObject()).isTrue();
    assertThat(ping.get("result").size()).isZero();
    assertThat(ping.has("error")).isFalse();
  }

  @Test
  void theServerAnswersWithItsNewestVersionWhenItDoesNotKnowTheClients() throws Exception {
    assertThat(
            mcp.rpc("initialize", initializeParams("2025-11-25"))
                .get("result")
                .get("protocolVersion")
                .asString())
        .isEqualTo("2025-11-25");
    assertThat(
            mcp.rpc("initialize", initializeParams("2025-03-26"))
                .get("result")
                .get("protocolVersion")
                .asString())
        .isEqualTo("2025-03-26");
    assertThat(
            mcp.rpc("initialize", initializeParams("2099-01-01"))
                .get("result")
                .get("protocolVersion")
                .asString())
        .isEqualTo("2025-11-25");
  }

  @Test
  void toolsListGivesEveryToolWithItsSchema() throws Exception {
    JsonNode tools = mcp.rpc("tools/list", Map.of()).get("result").get("tools");
    Map<String, JsonNode> byName =
        StreamSupport.stream(tools.spliterator(), false)
            .collect(java.util.stream.Collectors.toMap(t -> t.get("name").asString(), t -> t));
    assertThat(byName)
        .containsOnlyKeys(
            "add_to_watchlist",
            "list_watchlist",
            "remove_from_watchlist",
            "search_listings",
            "get_property",
            "get_listing",
            "find_bargains",
            "recent_changes");
    byName
        .values()
        .forEach(t -> {
          assertThat(t.get("inputSchema").get("type").asString()).isEqualTo("object");
          assertThat(t.get("inputSchema").get("properties").isObject()).isTrue();
          assertThat(t.get("description").asString()).isNotBlank();
        });

    JsonNode add = byName.get("add_to_watchlist").get("inputSchema");
    assertThat(names(add.get("required"))).containsExactly("url");
    assertThat(add.get("properties").get("url").get("type").asString()).isEqualTo("string");
    assertThat(add.get("properties").get("note").get("maxLength").asInt()).isEqualTo(2000);
    assertThat(byName.get("add_to_watchlist").get("annotations").get("openWorldHint").asBoolean())
        .isTrue();

    assertThat(byName.get("list_watchlist").get("inputSchema").get("properties").size()).isZero();
    assertThat(byName.get("list_watchlist").get("annotations").get("readOnlyHint").asBoolean())
        .isTrue();

    JsonNode remove = byName.get("remove_from_watchlist").get("inputSchema");
    assertThat(names(remove.get("required"))).containsExactly("listing_id");
    assertThat(remove.get("properties").get("listing_id").get("type").asString())
        .isEqualTo("integer");
    assertThat(
            byName
                .get("remove_from_watchlist")
                .get("annotations")
                .get("destructiveHint")
                .asBoolean())
        .isTrue();

    JsonNode search = byName.get("search_listings").get("inputSchema");
    assertThat(search.has("required")).isFalse();
    assertThat(keys(search.get("properties")))
        .containsExactly(
            "property_type",
            "min_price",
            "max_price",
            "district_or_city",
            "disposition",
            "top_floor",
            "heating",
            "insulation",
            "reconstructed",
            "all_active",
            "limit",
            "offset");
    JsonNode limit = search.get("properties").get("limit");
    assertThat(limit.get("type").asString()).isEqualTo("integer");
    assertThat(limit.get("minimum").asInt()).isEqualTo(1);
    assertThat(limit.get("maximum").asInt()).isEqualTo(50);
    assertThat(limit.get("default").asInt()).isEqualTo(20);
    JsonNode offset = search.get("properties").get("offset");
    assertThat(offset.get("type").asString()).isEqualTo("integer");
    assertThat(offset.get("minimum").asInt()).isZero();
    assertThat(offset.get("maximum").asInt()).isEqualTo(5000);
    assertThat(offset.get("default").asInt()).isZero();
    assertThat(names(search.get("properties").get("property_type").get("enum")))
        .containsExactly("FLAT", "HOUSE", "LAND");
    assertThat(names(search.get("properties").get("heating").get("enum")))
        .contains("GAS", "HEAT_PUMP", "SOLID_FUEL", "DISTRICT", "CENTRAL");
    assertThat(names(search.get("properties").get("insulation").get("enum")))
        .containsExactly("NO", "UNKNOWN", "YES");
    assertThat(search.get("properties").get("top_floor").get("type").asString())
        .isEqualTo("boolean");

    assertThat(names(byName.get("get_property").get("inputSchema").get("required")))
        .containsExactly("property_id");
    assertThat(names(byName.get("get_listing").get("inputSchema").get("required")))
        .containsExactly("listing_id");
  }

  static List<String> names(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asString).toList();
  }

  static List<String> keys(JsonNode object) {
    return object.properties().stream().map(Map.Entry::getKey).toList();
  }

  @Test
  void unknownMethodsAndToolsAreJsonRpcErrors() throws Exception {
    JsonNode unknownMethod = mcp.rpc("resources/list", Map.of());
    assertThat(unknownMethod.get("error").get("code").asInt()).isEqualTo(-32601);
    assertThat(unknownMethod.has("result")).isFalse();

    JsonNode unknownTool =
        mcp.rpc("tools/call", Map.of("name", "drop_database", "arguments", Map.of()));
    assertThat(unknownTool.get("error").get("code").asInt()).isEqualTo(-32602);

    HttpResponse<String> notJson = mcp.post("{nope");
    assertThat(notJson.statusCode()).isEqualTo(400);
  }

  @Test
  void transportRules() throws Exception {
    // no server-to-client stream: GET is not allowed
    assertThat(mcp.send("GET", McpHttp.TOKEN).statusCode()).isEqualTo(405);
    // DNS-rebinding guard: a browser origin that is not configured is refused
    String ping = mcp.request("ping", null);
    assertThat(mcp.post(ping, McpHttp.TOKEN, Map.of("Origin", "http://evil.example")).statusCode())
        .isEqualTo(403);
    // the client must accept both JSON and an event stream
    HttpResponse<String> jsonOnly =
        McpHttp.HTTP.send(
            HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/mcp"))
                .POST(HttpRequest.BodyPublishers.ofString(ping))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + McpHttp.TOKEN)
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(jsonOnly.statusCode()).isEqualTo(400);
    // a ping with every header right still works
    assertThat(mcp.post(ping).statusCode()).isEqualTo(200);
  }

  @Test
  void theApiTokenDoesNotOpenMcp() throws Exception {
    String ping = mcp.request("ping", null);
    assertThat(mcp.post(ping, "test-api-token", Map.of()).statusCode()).isEqualTo(401);
    assertThat(mcp.send("GET", "test-api-token").statusCode()).isEqualTo(401);
    assertThat(mcp.post(ping).statusCode()).isEqualTo(200);
  }

  /** No exception object, stack trace, class name or file path in any transport error. */
  static void assertNoLeak(HttpResponse<String> r) {
    assertThat(r.body())
        .doesNotContain("stackTrace")
        .doesNotContain("StackTrace")
        .doesNotContain("Exception")
        .doesNotContain("cz.propertytracker")
        .doesNotContain("io.modelcontextprotocol")
        .doesNotContain("java.lang")
        .doesNotContain("	at ")
        .doesNotContain("cause")
        .doesNotContain("suppressed")
        .doesNotContain("localizedMessage");
    assertThat(r.body().length()).isLessThan(500);
  }

  /** A JSON-RPC error whose message is the fixed text of its code (whatever code the SDK picks). */
  static void assertFixedJsonRpcError(HttpResponse<String> r) {
    assertNoLeak(r);
    JsonNode json = McpHttp.JSON.readTree(r.body());
    assertThat(json.get("jsonrpc").asString()).isEqualTo("2.0");
    assertThat(json.get("id").isNull()).isTrue();
    int code = json.get("error").get("code").asInt();
    assertThat(code).isIn(-32700, -32600, -32601, -32602, -32603);
    assertThat(json.get("error").get("message").asString())
        .isEqualTo(SafeErrorJsonMapper.message(code));
    assertThat(json.get("error").size()).isEqualTo(2);
  }

  @Test
  void malformedJsonIsAFixedParseErrorWithoutAStackTrace() throws Exception {
    HttpResponse<String> r = mcp.post("{\"jsonrpc\": \"2.0\", nope");
    assertThat(r.statusCode()).isEqualTo(400);
    assertFixedJsonRpcError(r);
    HttpResponse<String> empty = mcp.post("");
    assertThat(empty.statusCode()).isBetween(400, 499);
    assertNoLeak(empty);
  }

  @Test
  void aWrongAcceptHeaderIsAFixedErrorWithoutAStackTrace() throws Exception {
    String ping = mcp.request("ping", null);
    for (String accept : new String[] {"application/json", "text/html", "*/*;q=0"}) {
      HttpResponse<String> r =
          McpHttp.HTTP.send(
              HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/mcp"))
                  .POST(HttpRequest.BodyPublishers.ofString(ping))
                  .header("Content-Type", "application/json")
                  .header("Accept", accept)
                  .header("Authorization", "Bearer " + McpHttp.TOKEN)
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(r.statusCode()).as(accept).isEqualTo(400);
      assertFixedJsonRpcError(r);
    }
  }

  @Test
  void aWrongContentTypeIsAFixedErrorWithoutAStackTrace() throws Exception {
    HttpResponse<String> r =
        McpHttp.HTTP.send(
            HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/mcp"))
                .POST(HttpRequest.BodyPublishers.ofString(mcp.request("ping", null)))
                .header("Content-Type", "text/plain")
                .header("Accept", McpHttp.ACCEPT)
                .header("Authorization", "Bearer " + McpHttp.TOKEN)
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(r.statusCode()).isBetween(400, 499);
    assertNoLeak(r);
  }

  @Test
  void argumentsThatAreNotAnObjectAreAnErrorWithoutAStackTrace() throws Exception {
    for (Object arguments : new Object[] {"a string", List.of(1, 2), 42, true}) {
      Map<String, Object> params = new java.util.LinkedHashMap<>();
      params.put("name", "search_listings");
      params.put("arguments", arguments);
      HttpResponse<String> r = mcp.post(mcp.request("tools/call", params));
      assertThat(r.statusCode()).as(String.valueOf(arguments)).isBetween(200, 599);
      assertNoLeak(r);
      if (r.statusCode() == 200) {
        // a JSON-RPC error answer (or a tool error result), still no exception text
        JsonNode json = McpHttp.JSON.readTree(r.body());
        assertThat(json.has("error") || json.get("result").get("isError").asBoolean()).isTrue();
      }
    }
    // the same for a params that is no object at all
    HttpResponse<String> r = mcp.post(mcp.request("tools/call", "not an object"));
    assertNoLeak(r);
  }

  @Test
  void theToolDescriptionsSayThatSellerTextIsUntrusted() throws Exception {
    JsonNode tools = mcp.rpc("tools/list", null).get("result").get("tools");
    for (JsonNode tool : tools) {
      String name = tool.get("name").asString();
      if (name.equals("remove_from_watchlist")) {
        continue;
      }
      assertThat(tool.get("description").asString()).as(name).containsIgnoringCase("untrusted");
    }
    assertThat(mcp.rpc("initialize", initializeParams("2025-06-18")).toString())
        .containsIgnoringCase("untrusted");
  }

  @Test
  void theOfficialSdkClientTalksToTheServer() {
    HttpClientStreamableHttpTransport transport =
        HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
            .endpoint("/mcp")
            .requestBuilder(
                HttpRequest.newBuilder().header("Authorization", "Bearer " + McpHttp.TOKEN))
            .build();
    try (McpSyncClient client =
        McpClient.sync(transport)
            .requestTimeout(Duration.ofSeconds(20))
            .clientInfo(McpSchema.Implementation.builder("sdk-test", "1.0").build())
            .build()) {
      McpSchema.InitializeResult init = client.initialize();
      assertThat(init.serverInfo().name()).isEqualTo("property-tracker");
      assertThat(init.capabilities().tools()).isNotNull();

      client.ping();
      List<String> tools =
          client.listTools().tools().stream().map(McpSchema.Tool::name).sorted().toList();
      assertThat(tools)
          .containsExactly(
              "add_to_watchlist",
              "find_bargains",
              "get_listing",
              "get_property",
              "list_watchlist",
              "recent_changes",
              "remove_from_watchlist",
              "search_listings");

      McpSchema.CallToolResult list =
          client.callTool(
              McpSchema.CallToolRequest.builder("list_watchlist").arguments(Map.of()).build());
      assertThat(list.isError()).isFalse();
      assertThat(((McpSchema.TextContent) list.content().getFirst()).text())
          .isEqualTo("{\"count\":0,\"listings\":[]}");
    }
  }
}
