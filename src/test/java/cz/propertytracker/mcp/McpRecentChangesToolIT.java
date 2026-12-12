package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** The read-only {@code recent_changes} tool over MCP: kinds, the interest toggle, bad input. */
@WatchlistIntegrationTest
class McpRecentChangesToolIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  McpHttp mcp;
  Seeded mine;
  Seeded dear;

  @BeforeEach
  void seed() {
    mcp = new McpHttp(port);
    TestListings db = new TestListings(jdbc);
    BargainFixtures fx = new BargainFixtures(jdbc, db);
    fx.reset();
    mine = fx.seed("mine", "price_czk", 4_000_000L);
    dear = fx.seed("dear", "price_czk", 9_000_000L);
    Instant now = Instant.now();
    db.price(mine.listingId(), now.minus(Duration.ofDays(3)).toString(), 4_500_000L);
    db.price(mine.listingId(), now.minus(Duration.ofDays(1)).toString(), 4_000_000L);
    jdbc.sql(
            "insert into listing_event (listing_id, occurred_at, kind) values (:id, now(), 'RESERVED')")
        .param("id", dear.listingId())
        .update();
  }

  JsonNode call(Map<String, Object> args) throws Exception {
    JsonNode result = mcp.call("recent_changes", args);
    assertThat(McpHttp.isError(result)).as(result.toString()).isFalse();
    return McpHttp.text(result);
  }

  @Test
  void theInterestListIsTheDefaultAndKindsAreLowerCase() throws Exception {
    JsonNode body = call(Map.of());

    assertThat(body.get("count").asInt()).isEqualTo(1);
    JsonNode row = body.get("changes").get(0);
    assertThat(row.get("kind").asString()).isEqualTo("price_drop");
    assertThat(row.get("property_id").asLong()).isEqualTo(mine.propertyId());
    assertThat(row.get("old_price_czk").asLong()).isEqualTo(4_500_000L);
    assertThat(row.get("new_price_czk").asLong()).isEqualTo(4_000_000L);
  }

  @Test
  void everyPropertyAndAKindFilter() throws Exception {
    assertThat(call(Map.of("interest_only", false)).get("count").asInt()).isEqualTo(2);
    JsonNode reserved = call(Map.of("interest_only", false, "kind", "reserved"));
    assertThat(reserved.get("count").asInt()).isEqualTo(1);
    assertThat(reserved.get("changes").get(0).get("property_id").asLong())
        .isEqualTo(dear.propertyId());
    assertThat(call(Map.of("days", 1, "interest_only", false)).get("count").asInt()).isEqualTo(1);
  }

  @Test
  void badArgumentsAreRefused() throws Exception {
    for (Map<String, Object> bad :
        java.util.List.<Map<String, Object>>of(
            Map.of("days", 0), Map.of("days", 91), Map.of("kind", "sold"))) {
      assertThat(McpHttp.isError(mcp.call("recent_changes", bad))).as(bad.toString()).isTrue();
    }
  }
}
