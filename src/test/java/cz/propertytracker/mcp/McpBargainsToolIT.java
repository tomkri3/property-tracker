package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.bargain.BargainFixtures;
import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.bargain.BargainProfileSeeder;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** The read-only {@code find_bargains} tool over MCP: filters, paging, errors, no personal data. */
@WatchlistIntegrationTest
class McpBargainsToolIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired BargainProfileSeeder seeder;

  McpHttp mcp;
  Seeded cheapFlat;
  Seeded cutFlat;
  Seeded cheapHouse;
  Seeded expensiveFlat;

  @BeforeEach
  void seed() {
    mcp = new McpHttp(port);
    seeder.seed();
    TestListings db = new TestListings(jdbc);
    BargainFixtures fx = new BargainFixtures(jdbc, db);
    fx.reset();
    fx.flats(
        "Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    cheapFlat = fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_500_000);
    cutFlat = fx.flat("Ostrava", "Ostrava-město", "2+kk", 4_500_000);
    db.price(cutFlat.listingId(), "2026-10-01T10:00:00Z", 5_000_000L);
    db.price(cutFlat.listingId(), "2026-11-15T10:00:00Z", 4_500_000L);
    for (int i = 0; i < 5; i++) {
      fx.house("Opava", "Opava", 8_000_000);
    }
    cheapHouse = fx.house("Opava", "Opava", 5_000_000);
    fx.flats(
        "Havířov", "Karviná", "5+1", 12_000_000, 12_000_000, 12_000_000, 12_000_000, 12_000_000);
    expensiveFlat = fx.flat("Havířov", "Karviná", "5+1", 9_000_000);
  }

  JsonNode find(Map<String, Object> args) throws Exception {
    JsonNode result = mcp.call("find_bargains", args);
    assertThat(McpHttp.isError(result)).as(result.toString()).isFalse();
    return McpHttp.text(result);
  }

  static List<Long> ids(JsonNode page) {
    return StreamSupport.stream(page.get("bargains").spliterator(), false)
        .map(l -> l.get("property_id").asLong())
        .toList();
  }

  static Map<String, Object> args(Object... pairs) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], pairs[i + 1]);
    }
    return m;
  }

  @Test
  void theDefaultIsTheInterestSetBiggestDiscountFirst() throws Exception {
    JsonNode page = find(Map.of());

    assertThat(page.get("view").asString()).isEqualTo("v_bargain");
    assertThat(ids(page))
        .containsExactly(cheapHouse.propertyId(), cheapFlat.propertyId(), cutFlat.propertyId());
    assertThat(page.get("total").asLong()).isEqualTo(3);
    JsonNode house = page.get("bargains").get(0);
    assertThat(house.get("property_type").asString()).isEqualTo("HOUSE");
    assertThat(house.get("discount_pct").asDouble()).isEqualTo(37.5);
    assertThat(house.get("comparable_count").asInt()).isEqualTo(5);
    assertThat(house.get("comparable_scope").asString()).isEqualTo("town");
    assertThat(house.get("bargain_kind").asString()).isEqualTo("below_median");
    JsonNode cut = page.get("bargains").get(2);
    assertThat(cut.get("bargain_kind").asString()).isEqualTo("price_drop");
    assertThat(cut.get("drop_pct").asDouble()).isEqualTo(10.0);
    assertThat(cut.get("peak_price_czk").asLong()).isEqualTo(5_000_000L);
    assertThat(cut.get("drop_since").asString()).isEqualTo("2026-11-15T10:00:00Z");
    // no location, seller or text leaves
    assertThat(house.has("lat")).isFalse();
    assertThat(house.has("title")).isFalse();
    assertThat(house.has("url")).isFalse();
    assertThat(house.has("total_rows")).isFalse();
  }

  @Test
  void filtersAndAllActive() throws Exception {
    assertThat(ids(find(args("property_type", "HOUSE")))).containsExactly(cheapHouse.propertyId());
    assertThat(ids(find(args("kind", "price_drop")))).containsExactly(cutFlat.propertyId());
    assertThat(ids(find(args("kind", "below_median", "property_type", "FLAT"))))
        .containsExactly(cheapFlat.propertyId());
    assertThat(ids(find(args("district_or_city", "ostrava"))))
        .containsExactly(cheapFlat.propertyId(), cutFlat.propertyId());
    assertThat(ids(find(args("disposition", "2+KK", "max_price", 4_000_000))))
        .containsExactly(cheapFlat.propertyId());
    // over the interest limit: only with all_active
    assertThat(ids(find(args("district_or_city", "havirov")))).isEmpty();
    assertThat(ids(find(args("district_or_city", "havirov", "all_active", true))))
        .containsExactly(expensiveFlat.propertyId());
    assertThat(find(args("all_active", true)).get("total").asLong()).isEqualTo(4);
  }

  @Test
  void flaggedPropertiesAreLeftOutUnlessIncluded() throws Exception {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, now(), '{}'::jsonb, 'Prodej podílu 1/2 bytu, dům k rekonstrukci.')
            """)
        .param("id", cheapFlat.listingId())
        .update();

    assertThat(ids(find(Map.of()))).doesNotContain(cheapFlat.propertyId());
    assertThat(find(Map.of()).get("total").asLong()).isEqualTo(2);
    JsonNode all = find(args("include_flagged", true));
    assertThat(ids(all)).contains(cheapFlat.propertyId());
    JsonNode flat =
        StreamSupport.stream(all.get("bargains").spliterator(), false)
            .filter(b -> b.get("property_id").asLong() == cheapFlat.propertyId())
            .findFirst()
            .orElseThrow();
    assertThat(flat.get("flags").get(0).asString()).isEqualTo("SHARE");
    assertThat(flat.get("renovation").asString()).isEqualTo("NEEDS");
    assertThat(flat.get("comparable_class").asString()).isEqualTo("FLAT");
    assertThat(flat.has("title")).isFalse();
    // an unflagged row has an empty list and no renovation
    JsonNode other = all.get("bargains").get(all.get("bargains").size() - 1);
    assertThat(other.get("flags").size()).isZero();
  }

  @Test
  void pagingKeepsTheTotal() throws Exception {
    JsonNode first = find(args("limit", 2));
    assertThat(first.get("count").asInt()).isEqualTo(2);
    assertThat(first.get("total").asLong()).isEqualTo(3);
    JsonNode second = find(args("limit", 2, "offset", 2));
    assertThat(ids(second)).containsExactly(cutFlat.propertyId());
    JsonNode beyond = find(args("limit", 2, "offset", 40));
    assertThat(ids(beyond)).isEmpty();
    assertThat(beyond.get("total").asLong()).isEqualTo(3);
  }

  @Test
  void badArgumentsAreSafeToolErrors() throws Exception {
    for (Map<String, Object> bad :
        List.of(
            args("limit", 51),
            args("limit", 0),
            args("offset", -1),
            args("kind", "cheap"),
            args("property_type", "CASTLE"),
            args("max_price", -1),
            args("all_active", "yes"))) {
      JsonNode r = mcp.call("find_bargains", bad);
      assertThat(McpHttp.isError(r)).as(bad.toString()).isTrue();
      assertThat(McpHttp.text(r).get("error").asString()).isEqualTo("invalid_arguments");
    }
  }

  @Test
  void theToolIsListedAsReadOnly() throws Exception {
    JsonNode tools = mcp.rpc("tools/list", null).get("result").get("tools");
    JsonNode tool = null;
    for (JsonNode t : tools) {
      if (t.get("name").asString().equals("find_bargains")) {
        tool = t;
      }
    }
    assertThat(tool).isNotNull();
    assertThat(tool.get("annotations").get("readOnlyHint").asBoolean()).isTrue();
    assertThat(tool.get("inputSchema").get("properties").has("kind")).isTrue();
  }

  @Test
  void theToolNeedsTheMcpToken() throws Exception {
    var r =
        mcp.post(
            mcp.request("tools/call", Map.of("name", "find_bargains", "arguments", Map.of())),
            null,
            Map.of());
    assertThat(r.statusCode()).isEqualTo(401);
  }
}
