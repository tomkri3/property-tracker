package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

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

/**
 * The read-only tools over MCP: {@code search_listings} (interest view by default, every active
 * listing with {@code all_active}, each filter, the limit), {@code get_listing} and {@code
 * get_property}, the latter against P2-A's real {@code v_property} (a property seeded the P2-A way:
 * a {@code property} row and {@code listing.property_id}), and their error paths.
 */
@WatchlistIntegrationTest
class McpListingToolsIT {

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;

  McpHttp mcp;
  TestListings db;

  long a;
  long b;
  long c;
  long d;
  long g;

  @BeforeEach
  void seed() {
    mcp = new McpHttp(port);
    db = new TestListings(jdbc);
    db.truncate();
    // the listings are gone, so are their property_match rows; drop the orphaned properties too
    jdbc.sql("delete from property").update();
    db.profiles(7_000_000L, "{}", "{}", true, true);
    a =
        db.listing(
            "a",
            "price_czk",
            4_000_000L,
            "insulation",
            "YES",
            "insulation_evidence",
            "text",
            "reconstructed",
            "YES",
            "reconstruction_evidence",
            "text",
            "reconstruction_year",
            2019);
    heating(a, "DISTRICT");
    db.price(a, "2026-10-01T10:00:00Z", 4_300_000L);
    db.price(a, "2026-11-20T10:00:00Z", 4_000_000L);
    b =
        db.listing(
            "b",
            "price_czk",
            5_500_000L,
            "disposition",
            "3+kk",
            "city",
            "Frýdek-Místek",
            "district",
            "Frýdek-Místek",
            "top_floor",
            "UNKNOWN",
            "top_floor_evidence",
            null,
            "insulation",
            "NO",
            "insulation_evidence",
            "text");
    heating(b, "GAS");
    c =
        db.listing(
            "c",
            "property_type",
            "HOUSE",
            "partition_key",
            "SALE/HOUSE/MSK",
            "title",
            "Prodej domu 120 m²",
            "disposition",
            null,
            "usable_area_m2",
            120,
            "land_area_m2",
            800,
            "city",
            "Opava",
            "district",
            "Opava",
            "price_czk",
            6_500_000L,
            "top_floor",
            null,
            "top_floor_evidence",
            null,
            "floor_np",
            null,
            "floors_total",
            null,
            "reconstructed",
            "NO",
            "reconstruction_evidence",
            "text");
    heating(c, "SOLID_FUEL");
    d = db.listing("d", "price_czk", 9_000_000L);
    db.listing(
        "e", "price_czk", 3_000_000L, "status", "REMOVED", "removed_at", "2026-12-01T10:00:00Z");
    db.listing("f", "price_czk", 3_500_000L, "last_detail_status", "NOT_SALE");
    g =
        db.listing(
            "g", "price_czk", 4_500_000L, "top_floor", "NO", "floor_np", 2, "floors_total", 5);
  }

  void heating(long id, String value) {
    jdbc.sql(
            "update listing set heating = cast(:h as text[]), heating_evidence = 'text'"
                + " where id = :id")
        .param("h", "{" + value + "}")
        .param("id", id)
        .update();
  }

  JsonNode search(Map<String, Object> args) throws Exception {
    JsonNode result = mcp.call("search_listings", args);
    assertThat(McpHttp.isError(result)).as(result.toString()).isFalse();
    return McpHttp.text(result);
  }

  static List<Long> ids(JsonNode page) {
    return StreamSupport.stream(page.get("listings").spliterator(), false)
        .map(l -> l.get("listing_id").asLong())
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
  void searchReadsTheInterestListCheapestFirst() throws Exception {
    JsonNode page = search(Map.of());

    assertThat(page.get("view").asString()).isEqualTo("v_interest_listings");
    assertThat(page.get("total").asLong()).isEqualTo(3);
    assertThat(page.get("count").asInt()).isEqualTo(3);
    assertThat(ids(page)).containsExactly(a, b, c);
    JsonNode first = page.get("listings").get(0);
    assertThat(first.get("url").asString()).isEqualTo("https://example.test/a");
    assertThat(first.get("price_czk").asLong()).isEqualTo(4_000_000L);
    assertThat(first.get("first_price_czk").asLong()).isEqualTo(4_300_000L);
    assertThat(first.get("price_change_pct").asDouble()).isEqualTo(-7.0);
    assertThat(first.get("heating").get(0).asString()).isEqualTo("DISTRICT");
    assertThat(first.get("reconstruction_year").asInt()).isEqualTo(2019);
    assertThat(first.has("locality_text")).isFalse();
    assertThat(first.has("lat")).isFalse();
    assertThat(first.has("total_rows")).isFalse();
  }

  @Test
  void searchFilters() throws Exception {
    assertThat(ids(search(args("property_type", "HOUSE")))).containsExactly(c);
    assertThat(ids(search(args("max_price", 5_000_000)))).containsExactly(a);
    assertThat(ids(search(args("min_price", 5_000_000)))).containsExactly(b, c);
    assertThat(ids(search(args("min_price", 4_000_000, "max_price", 5_500_000))))
        .containsExactly(a, b);
    assertThat(ids(search(args("district_or_city", "frydek")))).containsExactly(b);
    assertThat(ids(search(args("district_or_city", "MÍSTEK")))).containsExactly(b);
    assertThat(ids(search(args("district_or_city", "Ostrava-mesto")))).containsExactly(a);
    assertThat(ids(search(args("district_or_city", "100%")))).isEmpty();
    assertThat(ids(search(args("disposition", "3+KK")))).containsExactly(b);
    assertThat(ids(search(args("disposition", "2+kk, 3+kk")))).containsExactly(a, b);
    assertThat(ids(search(args("top_floor", true)))).containsExactly(a);
    assertThat(ids(search(args("heating", "GAS")))).containsExactly(b);
    assertThat(ids(search(args("insulation", "NO")))).containsExactly(b);
    assertThat(ids(search(args("insulation", "UNKNOWN")))).containsExactly(c);
    assertThat(ids(search(args("reconstructed", "NO")))).containsExactly(c);
    assertThat(ids(search(args("reconstructed", "YES", "property_type", "FLAT"))))
        .containsExactly(a);
  }

  @Test
  void allActiveSearchesEveryActiveSaleListing() throws Exception {
    JsonNode page = search(args("all_active", true));

    assertThat(page.get("view").asString()).isEqualTo("v_rpt_listings");
    // not the REMOVED one, not the page that is no sale
    assertThat(ids(page)).containsExactly(a, g, b, c, d);
    assertThat(ids(search(args("all_active", true, "top_floor", false)))).containsExactly(g);
  }

  @Test
  void theLimitCapsTheRowsButNotTheTotal() throws Exception {
    JsonNode page = search(args("limit", 2));
    assertThat(page.get("count").asInt()).isEqualTo(2);
    assertThat(page.get("total").asLong()).isEqualTo(3);
    assertThat(ids(page)).containsExactly(a, b);
  }

  @Test
  void offsetPagesThroughTheResultsAndTheTotalStaysTheSame() throws Exception {
    JsonNode second = search(args("limit", 2, "offset", 2));
    assertThat(ids(second)).containsExactly(c);
    assertThat(second.get("total").asLong()).isEqualTo(3);
    assertThat(second.get("offset").asInt()).isEqualTo(2);
    assertThat(second.get("count").asInt()).isEqualTo(1);

    // past the end: no rows, but the total is still known
    JsonNode beyond = search(args("limit", 2, "offset", 40));
    assertThat(ids(beyond)).isEmpty();
    assertThat(beyond.get("total").asLong()).isEqualTo(3);

    // pages never overlap and together are the whole list
    assertThat(ids(search(args("limit", 1, "offset", 0)))).containsExactly(a);
    assertThat(ids(search(args("limit", 1, "offset", 1)))).containsExactly(b);
    assertThat(search(Map.of()).get("offset").asInt()).isZero();
    assertThat(ids(search(args("all_active", true, "limit", 2, "offset", 2))))
        .containsExactly(b, c);
  }

  @Test
  void theOffsetIsBoundedAndValidated() throws Exception {
    for (Object bad : new Object[] {-1, 5001, "abc", 1.5, true}) {
      JsonNode r = mcp.call("search_listings", args("offset", bad));
      assertThat(McpHttp.isError(r)).as(String.valueOf(bad)).isTrue();
      assertThat(McpHttp.text(r).get("error").asString()).isEqualTo("invalid_arguments");
    }
    assertThat(McpHttp.isError(mcp.call("search_listings", args("offset", 5000)))).isFalse();
    // the input schema says so too
    JsonNode tools = mcp.rpc("tools/list", null).get("result").get("tools");
    JsonNode offset = null;
    for (JsonNode tool : tools) {
      if (tool.get("name").asString().equals("search_listings")) {
        offset = tool.get("inputSchema").get("properties").get("offset");
      }
    }
    assertThat(offset).isNotNull();
    assertThat(offset.get("minimum").asInt()).isZero();
    assertThat(offset.get("maximum").asInt()).isEqualTo(5000);
  }

  @Test
  void everyRowCarriesItsPropertyIdSoDuplicatesCanBeDropped() throws Exception {
    long pid =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    jdbc.sql("update listing set property_id = :p where id in (:ids)")
        .param("p", pid)
        .param("ids", List.of(a, b))
        .update();

    JsonNode page = search(args());
    assertThat(page.get("listings").get(0).get("property_id").asLong()).isEqualTo(pid);
    assertThat(page.get("listings").get(1).get("property_id").asLong()).isEqualTo(pid);
    // an unmatched listing has no property_id (null columns are left out)
    assertThat(page.get("listings").get(2).has("property_id")).isFalse();
    JsonNode all = search(args("all_active", true));
    assertThat(all.get("listings").get(0).get("property_id").asLong()).isEqualTo(pid);
  }

  @Test
  void badSearchArgumentsAreToolErrors() throws Exception {
    JsonNode tooMany = mcp.call("search_listings", args("limit", 51));
    assertThat(McpHttp.isError(tooMany)).isTrue();
    assertThat(McpHttp.text(tooMany).get("message").asString())
        .isEqualTo("limit must be between 1 and 50");
    assertThat(McpHttp.isError(mcp.call("search_listings", args("limit", 0)))).isTrue();
    assertThat(McpHttp.isError(mcp.call("search_listings", args("property_type", "CASTLE"))))
        .isTrue();
    assertThat(McpHttp.isError(mcp.call("search_listings", args("heating", "COAL")))).isTrue();
    assertThat(McpHttp.isError(mcp.call("search_listings", args("top_floor", "yes")))).isTrue();
    assertThat(McpHttp.isError(mcp.call("search_listings", args("max_price", -1)))).isTrue();
    // enumerations are case-insensitive
    assertThat(ids(search(args("property_type", "house")))).containsExactly(c);
    JsonNode minAboveMax =
        mcp.call("search_listings", args("min_price", 6_000_000, "max_price", 5_000_000));
    assertThat(McpHttp.isError(minAboveMax)).isTrue();
    assertThat(McpHttp.text(minAboveMax).get("error").asString()).isEqualTo("invalid_arguments");
  }

  /** P2-INT: re-enabled against P2-A's real view; a listing not matched yet has no property. */
  @Test
  void getListingWithoutAPropertyGivesTheListingAndItsHistory() throws Exception {
    JsonNode result = mcp.call("get_listing", args("listing_id", a));

    assertThat(McpHttp.isError(result)).isFalse();
    JsonNode body = McpHttp.text(result);
    assertThat(body.get("listing_id").asLong()).isEqualTo(a);
    assertThat(body.has("property")).isFalse();
    assertThat(body.get("property_matching").asString()).isEqualTo("not_matched");
    JsonNode l = body.get("listings").get(0);
    assertThat(l.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(l.get("top_floor").asString()).isEqualTo("YES");
    assertThat(l.get("price_history").size()).isEqualTo(2);
    assertThat(l.get("price_history").get(0).get("price_czk").asLong()).isEqualTo(4_300_000L);
    assertThat(l.get("price_history").get(0).get("observed_at").asString())
        .isEqualTo("2026-10-01T10:00:00Z");
    assertThat(l.has("locality_text")).isFalse();

    JsonNode unknown = mcp.call("get_listing", args("listing_id", 999_999));
    assertThat(McpHttp.isError(unknown)).isTrue();
    assertThat(McpHttp.text(unknown).get("error").asString()).isEqualTo("not_found");

    JsonNode property = mcp.call("get_property", args("property_id", 424_242));
    assertThat(McpHttp.isError(property)).isTrue();
    assertThat(McpHttp.text(property).get("error").asString()).isEqualTo("not_found");
  }

  /** P2-INT: re-enabled against P2-A's real view, the property seeded the P2-A way. */
  @Test
  void getPropertyGivesEveryListingWithItsHistory() throws Exception {
    long other =
        db.listing("a-bazos", "source", "bazos", "price_czk", 3_900_000L, "top_floor", null);
    long old =
        db.listing(
            "a-old",
            "source",
            "idnes",
            "price_czk",
            4_500_000L,
            "status",
            "REMOVED",
            "removed_at",
            "2026-09-01T10:00:00Z",
            "first_seen_at",
            "2026-08-01T10:00:00Z",
            "last_seen_at",
            "2026-09-01T10:00:00Z");
    db.price(other, "2026-11-01T10:00:00Z", 3_900_000L);
    long pid =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    jdbc.sql("update listing set property_id = :p where id in (:ids)")
        .param("p", pid)
        .param("ids", List.of(a, other, old))
        .update();

    JsonNode result = mcp.call("get_property", args("property_id", pid));

    assertThat(McpHttp.isError(result)).as(result.toString()).isFalse();
    JsonNode body = McpHttp.text(result);
    JsonNode p = body.get("property");
    assertThat(p.get("property_id").asLong()).isEqualTo(pid);
    assertThat(p.get("listing_count").asInt()).isEqualTo(3);
    assertThat(p.get("active_listing_count").asInt()).isEqualTo(2);
    assertThat(p.get("sources").get(0).asString()).isEqualTo("bazos");
    assertThat(p.get("best_price_czk").asLong()).isEqualTo(3_900_000L);
    assertThat(p.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(p.has("lat")).isFalse();
    assertThat(p.has("lon")).isFalse();
    // active listings first, then the removed one
    List<Long> listings =
        StreamSupport.stream(body.get("listings").spliterator(), false)
            .map(l -> l.get("listing_id").asLong())
            .toList();
    assertThat(listings).containsExactlyInAnyOrder(a, other, old);
    assertThat(listings.getLast()).isEqualTo(old);
    JsonNode first = body.get("listings").get(0);
    assertThat(first.get("price_history").isArray()).isTrue();

    JsonNode viaListing = McpHttp.text(mcp.call("get_listing", args("listing_id", other)));
    assertThat(viaListing.get("listing_id").asLong()).isEqualTo(other);
    assertThat(viaListing.get("property").get("property_id").asLong()).isEqualTo(pid);
    assertThat(viaListing.get("listings").size()).isEqualTo(3);
    assertThat(viaListing.has("property_matching")).isFalse();

    JsonNode unmatched = McpHttp.text(mcp.call("get_listing", args("listing_id", b)));
    assertThat(unmatched.has("property")).isFalse();
    assertThat(unmatched.get("property_matching").asString()).isEqualTo("not_matched");
    assertThat(unmatched.get("listings").size()).isEqualTo(1);

    JsonNode unknown = mcp.call("get_property", args("property_id", 424_242));
    assertThat(McpHttp.isError(unknown)).isTrue();
    assertThat(McpHttp.text(unknown).get("error").asString()).isEqualTo("not_found");
  }

  @Test
  void theRealViewHasEveryFrozenColumnTheToolReads() {
    List<String> columns =
        jdbc.sql(
                """
                select column_name from information_schema.columns
                where table_schema = current_schema() and table_name = 'v_property'
                """)
            .query(String.class)
            .list();
    // the frozen interface of docs/PHASE2.md, checked against P2-A's real view
    assertThat(columns).containsAll(TrackerQueries.PROPERTY_COLUMNS).contains("lat", "lon");
  }
}
