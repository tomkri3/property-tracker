package cz.propertytracker.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.support.WireMockSupport;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.TestSrealityAdapter;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import cz.propertytracker.watchlist.WatchlistWireMock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * The watchlist tools over MCP: {@code add_to_watchlist} with every status (the idnes detail fetch
 * on WireMock, sreality stored with zero requests), {@code list_watchlist} with price change and
 * features, {@code remove_from_watchlist}, and their error paths.
 */
@WatchlistIntegrationTest
class McpWatchlistToolsIT {

  static final String IDNES_ID = "6b183270aaaa000000000001";
  static final String IDNES_PATH = "/detail/prodej/byt/ukazka-01/" + IDNES_ID + "/";
  static final String IDNES_URL = "https://reality.idnes.cz" + IDNES_PATH;
  static final String SREALITY_URL =
      "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-zabreh-zahradni/9000000006";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired SourceRegistry registry;

  McpHttp mcp;
  TestListings db;
  WireMockServer wm;

  @BeforeEach
  void setUp() {
    mcp = new McpHttp(port);
    db = new TestListings(jdbc);
    db.truncate();
    wm = WatchlistWireMock.server();
    wm.resetAll();
    WireMockSupport.stubAllowAllRobots(wm);
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      s.reset();
    }
  }

  List<String> detailRequests() {
    return WireMockSupport.requests(wm).stream()
        .map(LoggedRequest::getUrl)
        .filter(u -> !u.equals("/robots.txt"))
        .toList();
  }

  int count(String sql) {
    return jdbc.sql(sql).query(Integer.class).single();
  }

  JsonNode add(String url, String note) throws Exception {
    return note == null
        ? mcp.call("add_to_watchlist", Map.of("url", url))
        : mcp.call("add_to_watchlist", Map.of("url", url, "note", note));
  }

  @Test
  void addFetchesTheDetailOnceAndAnswersCreated() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");

    JsonNode result = add(IDNES_URL + "?utm_source=x", "  od Claude  ");

    assertThat(McpHttp.isError(result)).isFalse();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("status").asString()).isEqualTo("created");
    assertThat(b.get("detail_fetch").asString()).isEqualTo("fetched");
    JsonNode l = b.get("listing");
    assertThat(l.get("source").asString()).isEqualTo("idnes");
    assertThat(l.get("url").asString()).isEqualTo(IDNES_URL);
    assertThat(l.get("property_type").asString()).isEqualTo("FLAT");
    assertThat(l.get("disposition").asString()).isEqualTo("3+1");
    assertThat(l.get("price_czk").asLong()).isEqualTo(6_240_000L);
    assertThat(l.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(l.get("last_detail_status").asString()).isEqualTo("ACTIVE");
    assertThat(l.get("top_floor").asString()).isEqualTo("NO");
    // the note is stored (redacted) but never sent over MCP: free text goes to the LLM otherwise
    assertThat(l.has("note")).isFalse();
    assertThat(jdbc.sql("select note from watchlist").query(String.class).single())
        .isEqualTo("od Claude");
    assertThat(l.get("added_via").asString()).isEqualTo("claude-session");
    assertThat(l.get("usable_area_m2").isIntegralNumber()).isTrue();
    // no personal or location data
    assertThat(l.has("locality_text")).isFalse();
    assertThat(l.has("lat")).isFalse();
    assertThat(l.has("agency_name")).isFalse();

    assertThat(detailRequests()).containsExactly(IDNES_PATH);
    assertThat(count("select count(*) from watchlist where added_via = 'claude-session'"))
        .isEqualTo(1);
  }

  @Test
  void addingAWatchedListingAgainAnswersAlreadyWatchedWithoutARequest() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");
    long id = McpHttp.text(add(IDNES_URL, null)).get("listing").get("listing_id").asLong();
    wm.resetRequests();

    JsonNode again = add(IDNES_URL, "again");

    assertThat(McpHttp.isError(again)).isFalse();
    JsonNode b = McpHttp.text(again);
    assertThat(b.get("status").asString()).isEqualTo("already_watched");
    assertThat(b.get("listing").get("listing_id").asLong()).isEqualTo(id);
    assertThat(b.has("detail_fetch")).isFalse();
    assertThat(detailRequests()).isEmpty();
    assertThat(count("select count(*) from watchlist")).isEqualTo(1);
  }

  @Test
  void aDisabledSourceIsStoredNotRefreshedWithZeroRequests() throws Exception {
    JsonNode result = add(SREALITY_URL, null);

    assertThat(McpHttp.isError(result)).isFalse();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("status").asString()).isEqualTo("stored_not_refreshed");
    assertThat(b.get("detail_fetch").asString()).startsWith("skipped:");
    assertThat(b.get("listing").get("source").asString()).isEqualTo("sreality");
    assertThat(b.get("listing").has("price_czk")).isFalse();
    assertThat(WireMockSupport.requests(wm)).isEmpty();
    assertThat(count("select count(*) from crawl_run")).isZero();
  }

  @Test
  void theNoteIsRedactedBeforeItIsStored() throws Exception {
    WireMockSupport.stubFixture(wm, IDNES_PATH, "idnes", "detail_flat.html");

    add(IDNES_URL, "volat 603 123 456 nebo pan@example.invalid");

    String stored = jdbc.sql("select note from watchlist").query(String.class).single();
    assertThat(stored)
        .contains("[telefon]")
        .contains("[e-mail]")
        .doesNotContain("603")
        .doesNotContain("example.com");
  }

  @Test
  void pastTheDailyBudgetTheEntryIsStoredWithoutAFetch() throws Exception {
    db.exhaustFetchBudget();

    JsonNode result = add(IDNES_URL, null);

    assertThat(McpHttp.isError(result)).isFalse();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("status").asString()).isEqualTo("stored_not_refreshed");
    assertThat(b.get("detail_fetch").asString()).isEqualTo("stored_not_refreshed: daily budget");
    assertThat(b.get("listing").get("listing_id").asLong()).isPositive();
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(1);
    assertThat(detailRequests()).isEmpty();
  }

  @Test
  void aFullWatchlistRefusesTheAddAndStoresNothing() throws Exception {
    db.fillWatchlist(200);

    JsonNode result = add(IDNES_URL, null);

    assertThat(McpHttp.isError(result)).isTrue();
    assertThat(McpHttp.text(result).get("status").asString()).isEqualTo("watchlist_full");
    assertThat(count("select count(*) from watchlist where active")).isEqualTo(200);
    assertThat(count("select count(*) from listing where external_id = '" + IDNES_ID + "'"))
        .isZero();
    assertThat(detailRequests()).isEmpty();
  }

  @Test
  void aRentalIsNotASaleListingAndNothingIsStored() throws Exception {
    JsonNode result =
        add("https://reality.idnes.cz/detail/pronajem/byt/ostrava-poruba/" + IDNES_ID + "/", null);

    assertThat(McpHttp.isError(result)).isTrue();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("status").asString()).isEqualTo("not_a_sale_listing");
    assertThat(b.get("message").asString()).contains("sale");
    assertThat(count("select count(*) from listing")).isZero();
    assertThat(WireMockSupport.requests(wm)).isEmpty();
  }

  @Test
  void anUnknownSiteIsRefused() throws Exception {
    JsonNode result = add("https://www.example.com/byt/123", null);

    assertThat(McpHttp.isError(result)).isTrue();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("status").asString()).isEqualTo("unknown_site");
    assertThat(count("select count(*) from listing")).isZero();
  }

  @Test
  void badArgumentsAreToolErrors() throws Exception {
    JsonNode missing = mcp.call("add_to_watchlist", Map.of());
    assertThat(McpHttp.isError(missing)).isTrue();
    assertThat(McpHttp.text(missing).get("error").asString()).isEqualTo("invalid_arguments");
    assertThat(McpHttp.text(missing).get("message").asString()).isEqualTo("url is required");
    assertThat(McpHttp.isError(mcp.call("add_to_watchlist", Map.of("url", 42)))).isTrue();
    assertThat(
            McpHttp.isError(
                mcp.call(
                    "add_to_watchlist", Map.of("url", SREALITY_URL, "note", "x".repeat(2001)))))
        .isTrue();
    assertThat(McpHttp.isError(mcp.call("add_to_watchlist", Map.of("url", "not a url")))).isTrue();
    assertThat(count("select count(*) from listing")).isZero();
  }

  @Test
  void listWatchlistShowsPriceChangeStatusAndFeatures() throws Exception {
    long watched =
        db.listing(
            "w1",
            "price_czk",
            5_000_000L,
            "insulation",
            "YES",
            "insulation_evidence",
            "text",
            "energy_class",
            "C",
            "energy_class_evidence",
            "field");
    jdbc.sql("update listing set heating = '{GAS}', heating_evidence = 'field' where id = :id")
        .param("id", watched)
        .update();
    db.price(watched, "2026-10-01T10:00:00Z", 5_500_000L);
    db.price(watched, "2026-11-15T10:00:00Z", 5_000_000L);
    db.watch(watched, true, "balkon");
    long unwatched = db.listing("w2");
    db.watch(unwatched, false, null);

    JsonNode result = mcp.call("list_watchlist", Map.of());

    assertThat(McpHttp.isError(result)).isFalse();
    JsonNode b = McpHttp.text(result);
    assertThat(b.get("count").asInt()).isEqualTo(1);
    JsonNode l = b.get("listings").get(0);
    assertThat(l.get("listing_id").asLong()).isEqualTo(watched);
    assertThat(l.get("price_czk").asLong()).isEqualTo(5_000_000L);
    assertThat(l.get("first_price_czk").asLong()).isEqualTo(5_500_000L);
    assertThat(l.get("price_change_pct").asDouble()).isEqualTo(-9.1);
    assertThat(l.get("price_points").asInt()).isEqualTo(2);
    assertThat(l.get("status").asString()).isEqualTo("ACTIVE");
    assertThat(l.has("note")).isFalse();
    assertThat(l.get("heating").get(0).asString()).isEqualTo("GAS");
    assertThat(l.get("insulation").asString()).isEqualTo("YES");
    assertThat(l.get("energy_class").asString()).isEqualTo("C");
    assertThat(l.get("top_floor").asString()).isEqualTo("YES");
    assertThat(l.get("added_at").asString()).isEqualTo("2026-12-05T09:00:00Z");
    assertThat(l.get("flags").isArray()).isTrue();
    assertThat(l.has("locality_text")).isFalse();
    assertThat(l.has("lat")).isFalse();
    assertThat(l.has("removed_at")).isFalse(); // null columns are left out
  }

  @Test
  void removeStopsWatchingAndANotWatchedListingIsAnError() throws Exception {
    long id = db.listing("r1");
    db.watch(id, true, null);

    JsonNode removed = mcp.call("remove_from_watchlist", Map.of("listing_id", id));
    assertThat(McpHttp.isError(removed)).isFalse();
    assertThat(McpHttp.text(removed).get("status").asString()).isEqualTo("removed");
    assertThat(count("select count(*) from watchlist where active")).isZero();

    JsonNode again = mcp.call("remove_from_watchlist", Map.of("listing_id", id));
    assertThat(McpHttp.isError(again)).isTrue();
    assertThat(McpHttp.text(again).get("error").asString()).isEqualTo("not_watched");

    assertThat(McpHttp.isError(mcp.call("remove_from_watchlist", Map.of("listing_id", 0))))
        .isTrue();
    assertThat(McpHttp.isError(mcp.call("remove_from_watchlist", Map.of("listing_id", "abc"))))
        .isTrue();
    assertThat(McpHttp.isError(mcp.call("remove_from_watchlist", Map.of()))).isTrue();
    assertThat(McpHttp.text(mcp.call("list_watchlist", Map.of())).get("count").asInt()).isZero();
  }
}
