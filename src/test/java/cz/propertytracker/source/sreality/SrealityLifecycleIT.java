package cz.propertytracker.source.sreality;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_ID;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_URL;
import static cz.propertytracker.source.sreality.SrealityFixtures.FLATS_PATH;
import static cz.propertytracker.source.sreality.SrealityFixtures.HOUSES_PATH;
import static cz.propertytracker.source.sreality.SrealityFixtures.detailPath;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.RunStatus;
import cz.propertytracker.crawl.http.PoliteHttpClient;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.support.FixtureLoader;
import cz.propertytracker.support.WireMockSupport;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * sreality through the real runner, client and lifecycle on PostGIS, with the source explicitly
 * enabled for this test ({@code tracker.sources.sreality.enabled=true}) and its base URL on
 * WireMock serving the 0F fixtures. No Seznam host is ever contacted.
 */
@CrawlIntegrationTest
@TestPropertySource(properties = "tracker.sources.sreality.enabled=true")
class SrealityLifecycleIT {

  static final String REMOVED_ID = "9000000001";

  static WireMockServer wm = WireMockSupport.start();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("tracker.sources.sreality.base-url", () -> WireMockSupport.baseUrl(wm));
  }

  @Autowired CrawlRunner runner;
  @Autowired ListingLifecycleService lifecycle;
  @Autowired PoliteHttpClient http;
  @Autowired SrealityAdapter adapter;
  @Autowired TestClock clock;
  @Autowired JdbcClient jdbc;

  @BeforeAll
  static void stubs() {
    WireMockSupport.stubAllowAllRobots(wm);
    WireMockSupport.stubFixture(wm, FLATS_PATH, "sreality", "flats_msk.json");
    WireMockSupport.stubFixture(wm, HOUSES_PATH, "sreality", "houses_msk.json");
    // every other listing is gone: the API's JSON 404
    wm.stubFor(
        get(urlPathMatching("/api/v1/estates/[0-9]+"))
            .atPriority(10)
            .willReturn(
                WireMockSupport.responseFor(FixtureLoader.load("sreality", "detail_404.json"))));
    wm.stubFor(
        get(urlPathMatching(detailPath(DETAIL_ID)))
            .atPriority(1)
            .willReturn(
                WireMockSupport.responseFor(
                    FixtureLoader.load("sreality", "detail_9000000006.json"))));
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
  }

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where source = 'sreality'").update();
    jdbc.sql("delete from crawl_run where source = 'sreality'").update();
  }

  CrawlRunner.SourceRunReport run() throws Exception {
    clock.advance(Duration.ofMinutes(30));
    return runner.start("sreality", CrawlMode.FULL, 0).completion().get(30, TimeUnit.SECONDS);
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql(
            "select *, ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon"
                + " from listing where source = 'sreality' and external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  long count(String sql, Object id) {
    return jdbc.sql(sql).param("id", id).query(Long.class).single();
  }

  DetailResult detail(String externalId) {
    Map<String, Object> l = row(externalId);
    ListingRef ref =
        new ListingRef(
            ((Number) l.get("id")).longValue(),
            externalId,
            (String) l.get("url"),
            PropertyType.valueOf((String) l.get("property_type")));
    TestCrawlContext ctx = TestCrawlContext.of(http.openSession("sreality", 20));
    DetailResult result = adapter.fetchDetail(ref, ctx);
    lifecycle.applyDetail(ref, result);
    return result;
  }

  @Test
  void aFullRunThenDetailsThenARunThatChangesNothing() throws Exception {
    CrawlRunner.SourceRunReport first = run();

    assertThat(first.partitions())
        .extracting(CrawlRunner.PartitionReport::partition)
        .containsExactly("SALE/FLAT/MSK", "SALE/HOUSE/MSK");
    assertThat(first.partitions())
        .allSatisfy(p -> {
          assertThat(p.status()).isEqualTo(RunStatus.COMPLETE);
          assertThat(p.siteTotal()).isEqualTo(40);
          assertThat(p.itemsScanned()).isEqualTo(40);
          assertThat(p.seen()).isEqualTo(40);
          assertThat(p.created()).isEqualTo(40);
          assertThat(p.requests()).isEqualTo(1);
          assertThat(p.incompleteReason()).isNull();
        });
    assertThat(first.detail()).isNull();
    assertThat(
            jdbc.sql("select count(*) from listing where source = 'sreality'")
                .query(Long.class)
                .single())
        .isEqualTo(80L);

    // a flat as the list shows it
    Map<String, Object> flat = row(DETAIL_ID);
    assertThat(flat.get("status")).isEqualTo("ACTIVE");
    assertThat(flat.get("property_type")).isEqualTo("FLAT");
    assertThat(flat.get("partition_key")).isEqualTo("SALE/FLAT/MSK");
    assertThat(flat.get("url")).isEqualTo(DETAIL_URL);
    assertThat(flat.get("disposition")).isEqualTo("3+kk");
    assertThat((BigDecimal) flat.get("usable_area_m2")).isEqualByComparingTo("82");
    assertThat(flat.get("price_czk")).isEqualTo(6_180_000L);
    assertThat(flat.get("price_on_request")).isEqualTo(false);
    assertThat(flat.get("city")).isEqualTo("Petřvald");
    assertThat(flat.get("district")).isEqualTo("Karviná");
    assertThat(flat.get("region")).isEqualTo("MSK");
    assertThat((Double) flat.get("lat")).isBetween(49.833, 49.8331);
    assertThat((Double) flat.get("lon")).isBetween(18.393, 18.3931);
    assertThat(flat.get("seller_kind")).isEqualTo("AGENCY");
    assertThat(flat.get("agency_name")).isNull();
    assertThat(flat.get("source_created_at")).isNull();

    // price 0: on request
    Map<String, Object> onRequest = row("9000000012");
    assertThat(onRequest.get("price_on_request")).isEqualTo(true);
    assertThat(onRequest.get("price_czk")).isNull();

    Map<String, Object> house = row("9000000041");
    assertThat(house.get("property_type")).isEqualTo("HOUSE");
    assertThat(house.get("property_subtype")).isEqualTo("Rodinný");
    assertThat((BigDecimal) house.get("land_area_m2")).isEqualByComparingTo("799");
    assertThat(row("9000000042").get("seller_kind")).isEqualTo("PRIVATE");

    // the detail of the flat: floor, date, agency; the payload without the broker
    assertThat(detail(DETAIL_ID)).isInstanceOf(DetailResult.Active.class);
    flat = row(DETAIL_ID);
    assertThat(flat.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat(flat.get("floor_np")).isEqualTo(1);
    assertThat(flat.get("floors_total")).isNull();
    assertThat(flat.get("top_floor")).isEqualTo("UNKNOWN");
    assertThat(flat.get("agency_name")).isEqualTo("Realitka Alfa s.r.o.");
    assertThat(((Timestamp) flat.get("source_created_at")).toInstant())
        .isEqualTo(Instant.parse("2026-06-16T22:00:00Z"));
    assertThat(count("select count(*) from listing_price where listing_id = :id", flat.get("id")))
        .isEqualTo(1L);
    Map<String, Object> stored =
        jdbc.sql(
                "select payload::text as payload, description_text from listing_detail"
                    + " where listing_id = :id")
            .param("id", flat.get("id"))
            .query()
            .singleRow();
    String payload = (String) stored.get("payload");
    assertThat(payload).contains("\"since\": \"2026-06-17\"");
    assertThat(payload).doesNotContain("user", "@", "+420", "Makléř");
    assertThat((String) stored.get("description_text")).contains("v přízemí");

    // a detail 404 (the API's JSON) removes the listing
    assertThat(detail(REMOVED_ID)).isInstanceOf(DetailResult.NotFound.class);
    Map<String, Object> removed = row(REMOVED_ID);
    assertThat(removed.get("status")).isEqualTo("REMOVED");
    assertThat(removed.get("removal_evidence")).isEqualTo("http_404");
    assertThat(removed.get("last_detail_status")).isEqualTo("NOT_FOUND");

    // the next run sees the same lists: complete again (the total is within ±20% of 40), and
    // nothing changes except the removed listing coming back (lifecycle rule 8)
    CrawlRunner.SourceRunReport second = run();
    assertThat(second.partitions())
        .allSatisfy(p -> {
          assertThat(p.status()).isEqualTo(RunStatus.COMPLETE);
          assertThat(p.created()).isZero();
        });
    assertThat(second.partitions().stream().map(CrawlRunner.PartitionReport::changed).toList())
        .isEqualTo(List.of(1, 0));
    assertThat(row(REMOVED_ID).get("status")).isEqualTo("ACTIVE");
    assertThat(row(REMOVED_ID).get("relist_count")).isEqualTo(1);
    Map<String, Object> after = row(DETAIL_ID);
    for (String column :
        List.of(
            "title",
            "url",
            "agency_name",
            "source_created_at",
            "floor_np",
            "price_czk",
            "locality_text",
            "seller_group_hash")) {
      assertThat(after.get(column)).as(column).isEqualTo(flat.get(column));
    }
  }
}
