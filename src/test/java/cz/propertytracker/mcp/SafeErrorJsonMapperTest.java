package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpError;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SafeErrorJsonMapperTest {

  final SafeErrorJsonMapper mapper = new SafeErrorJsonMapper(McpJsonDefaults.getMapper());

  @Test
  void anExceptionBecomesAJsonRpcErrorWithAFixedMessage() throws IOException {
    McpError e =
        McpError.builder(SafeErrorJsonMapper.PARSE_ERROR)
            .message("Unexpected character at /home/app line 7")
            .build();
    String out = mapper.writeValueAsString(e);
    JsonNode json = JsonMapper.shared().readTree(out);
    assertThat(json.get("jsonrpc").asString()).isEqualTo("2.0");
    assertThat(json.get("id").isNull()).isTrue();
    assertThat(json.get("error").get("code").asInt()).isEqualTo(-32700);
    assertThat(json.get("error").get("message").asString()).isEqualTo("Parse error");
    assertThat(out)
        .doesNotContain("stackTrace")
        .doesNotContain("Unexpected")
        .doesNotContain("/home/app")
        .doesNotContain("cause")
        .doesNotContain("suppressed")
        .doesNotContain("localizedMessage");
  }

  @Test
  void anyOtherThrowableIsAnInternalError() throws IOException {
    String out = mapper.writeValueAsString(new IllegalStateException("secret detail"));
    assertThat(out).contains("-32603").contains("Internal error").doesNotContain("secret");
    assertThat(new String(mapper.writeValueAsBytes(new RuntimeException("x"))))
        .doesNotContain("x\"");
  }

  @Test
  void otherValuesAreWrittenAsTheDelegateDoes() throws IOException {
    assertThat(mapper.writeValueAsString(java.util.Map.of("a", 1))).isEqualTo("{\"a\":1}");
  }
}
