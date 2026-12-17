package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class McpTokenCheckTest {

  static final String API = "api-token-value-0123456789";
  static final String MCP = "mcp-token-value-0123456789";

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  ", "change-me", "CHANGE-ME", "too-short"})
  void aBlankPlaceholderOrShortTokenStopsTheStart(String token) {
    assertThatThrownBy(() -> McpTokenCheck.check(token, API, 16))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("TRACKER_MCP_TOKEN");
  }

  @Test
  void theMcpTokenMustDifferFromTheApiToken() {
    assertThatThrownBy(() -> McpTokenCheck.check(API, API, 16))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("TRACKER_MCP_TOKEN")
        .hasMessageContaining("same as TRACKER_API_TOKEN")
        .hasMessageNotContaining(API);
    assertThatThrownBy(() -> McpTokenCheck.check(" " + API + " ", API, 16))
        .hasMessageContaining("same as");
  }

  @Test
  void aSeparateRealTokenPasses() {
    assertThatCode(() -> McpTokenCheck.check(MCP, API, 16)).doesNotThrowAnyException();
    // the test profile lowers the length rule
    assertThatCode(() -> McpTokenCheck.check("test-mcp-token", "test-api-token", 1))
        .doesNotThrowAnyException();
  }

  @Test
  void theCheckReadsTheEnvironmentAndNeverEchoesTheToken() {
    McpTokenCheck check = new McpTokenCheck();
    check.setEnvironment(
        new MockEnvironment()
            .withProperty("tracker.api.token", API)
            .withProperty("tracker.mcp.token", API));
    assertThatThrownBy(() -> check.postProcessBeanFactory(new DefaultListableBeanFactory()))
        .hasMessageNotContaining(API);
    McpTokenCheck missing = new McpTokenCheck();
    missing.setEnvironment(new MockEnvironment().withProperty("tracker.api.token", API));
    assertThatThrownBy(() -> missing.postProcessBeanFactory(new DefaultListableBeanFactory()))
        .hasMessageContaining("TRACKER_MCP_TOKEN");
  }
}
