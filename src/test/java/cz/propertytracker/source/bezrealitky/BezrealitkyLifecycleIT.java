package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.listing.RunSink;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The bezrealitky adapter's output through the real lifecycle on PostGIS: crawled cards plus a
 * detail give the stored listing, its price row and the top floor (lifecycle rules 1, 7 and 11),
 * and a removed advert's 404 removes the listing.
 */
@CrawlIntegrationTest
class BezrealitkyLifecycleIT {

  static final String BASE = "https://www.bezrealitky.cz";
  static final String HOUSES = BASE + "/vypis/nabidka-prodej/dum/moravskoslezsky-kraj";
  static final String FLATS = BASE + "/vypis/nabidka-prodej/byt/moravskoslezsky-kraj";
  static final String FLAT_ID = "9000033";

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create(BASE));

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where source = 'bezrealitky'").update();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql(
            "select *, ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon"
                + " from listing where source = 'bezrealitky' and external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  ListingRef ref(String externalId) {
    Map<String, Object> card = row(externalId);
    return new ListingRef(
        ((Number) card.get("id")).longValue(),
        externalId,
        (String) card.get("url"),
        PropertyType.valueOf((String) card.get("property_type")));
  }

  RunSink crawlFlatsPage1(FakeHttpSession http, long runId) {
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope(
                "bezrealitky",
                BezrealitkyAdapter.FLATS,
                CrawlMode.FULL,
                runId,
                lifecycle.now(),
                true));
    CrawlResult r =
        adapter.crawl(
            BezrealitkyAdapter.FLATS,
            CrawlMode.FULL,
            TestCrawlContext.of(http).withMaxPages(1),
            sink);
    assertThat(r.siteTotal()).isEqualTo(54);
    assertThat(r.parseErrors()).isZero();
    return sink;
  }

  DetailResult detail(FakeHttpSession http, String externalId, String body) {
    ListingRef ref = ref(externalId);
    http.on(
        ref.url(),
        uri ->
            new HttpResponse(
                200,
                uri,
                uri,
                List.of(),
                Map.of("Content-Type", List.of("text/html; charset=utf-8")),
                body.getBytes(StandardCharsets.UTF_8)));
    DetailResult result = adapter.fetchDetail(ref, TestCrawlContext.of(http));
    lifecycle.applyDetail(ref, result);
    return result;
  }

  @Test
  void aLowerFloorIsNoAfterItsDetail() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");
    RunSink sink = crawlFlatsPage1(http, 1);
    assertThat(sink.created()).isEqualTo(15);

    DetailResult result =
        detail(http, FLAT_ID, FixtureLoader.text("bezrealitky", "detail_9000033.html"));
    assertThat(result).isInstanceOf(DetailResult.Active.class);

    Map<String, Object> l = row(FLAT_ID);
    assertThat(l.get("status")).isEqualTo("ACTIVE");
    assertThat(l.get("last_detail_status")).isEqualTo("ACTIVE");
    // etage 6 of totalFloors 8
    assertThat(l.get("floor_np")).isEqualTo(6);
    assertThat(l.get("floors_total")).isEqualTo(8);
    assertThat(l.get("top_floor")).isEqualTo("NO");
    assertThat(l.get("top_floor_evidence")).isEqualTo("fields");
    assertThat(l.get("disposition")).isEqualTo("3+1");
    assertThat(l.get("title")).isEqualTo("Prodej bytu 3+1 70 m²");
    assertThat(l.get("price_czk")).isEqualTo(4_520_000L);
    assertThat(l.get("seller_kind")).isEqualTo("PRIVATE");
    assertThat(l.get("agency_name")).isNull();
    assertThat(l.get("city")).isEqualTo("Ostrava");
    assertThat(l.get("district")).isEqualTo("Ostrava-město");
    assertThat(l.get("region")).isEqualTo("MSK");
    assertThat(l.get("postcode")).isEqualTo("70030");
    assertThat(l.get("source_created_at")).isNull();
    assertThat((Double) l.get("lat")).isBetween(49.8125, 49.8135);
    assertThat((Double) l.get("lon")).isBetween(18.2325, 18.2335);
    assertThat(l.get("partition_key")).isEqualTo("SALE/FLAT/MSK");
    // one price row: the detail repeats the card's price
    assertThat(
            jdbc.sql("select count(*) from listing_price where listing_id = :id")
                .param("id", l.get("id"))
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    Map<String, Object> stored =
        jdbc.sql(
                "select payload::text as payload, description_text from listing_detail"
                    + " where listing_id = :id")
            .param("id", l.get("id"))
            .query()
            .singleRow();
    assertThat((String) stored.get("payload")).contains("\"etage\": 6", "\"totalFloors\": 8");
    assertThat((String) stored.get("description_text")).contains("v 6. patře");
  }

  @Test
  void theTopFloorIsYes() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");
    crawlFlatsPage1(http, 2);
    String top =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("\"etage\":6,\"totalFloors\":8", "\"etage\":8,\"totalFloors\":8");

    detail(http, FLAT_ID, top);

    Map<String, Object> l = row(FLAT_ID);
    assertThat(l.get("floor_np")).isEqualTo(8);
    assertThat(l.get("top_floor")).isEqualTo("YES");
    assertThat(l.get("top_floor_evidence")).isEqualTo("fields");
  }

  @Test
  void aCrawlAfterTheDetailChangesNothing() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");
    crawlFlatsPage1(http, 3);
    detail(http, FLAT_ID, FixtureLoader.text("bezrealitky", "detail_9000033.html"));
    Map<String, Object> before = row(FLAT_ID);

    RunSink again = crawlFlatsPage1(http, 4);

    assertThat(again.changed()).isZero();
    assertThat(again.unchanged()).isEqualTo(15);
    Map<String, Object> after = row(FLAT_ID);
    for (String column :
        List.of("title", "locality_text", "city", "district", "postcode", "top_floor")) {
      assertThat(after.get(column)).as(column).isEqualTo(before.get(column));
    }
  }

  @Test
  void housesAreStoredWithLandAndAFullRunIsComplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(HOUSES, "bezrealitky", "list_dum_msk_p1.html")
            .on(HOUSES + "?page=2", "bezrealitky", "list_dum_msk_p2.html");
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope(
                "bezrealitky",
                BezrealitkyAdapter.HOUSES,
                CrawlMode.FULL,
                5,
                lifecycle.now(),
                true));
    CrawlResult r =
        adapter.crawl(BezrealitkyAdapter.HOUSES, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.itemsScanned()).isEqualTo(r.siteTotal());
    assertThat(sink.created()).isEqualTo(22);
    Map<String, Object> h = row("9000046");
    assertThat(h.get("property_type")).isEqualTo("HOUSE");
    assertThat(((Number) h.get("land_area_m2")).intValue()).isEqualTo(4147);
    assertThat(((Number) h.get("usable_area_m2")).intValue()).isEqualTo(204);
    assertThat(h.get("top_floor")).isNull();
  }

  @Test
  void aRemovedAdvertIsRemovedWithItsEvidence() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");
    crawlFlatsPage1(http, 6);
    ListingRef ref = ref(FLAT_ID);
    http.on(ref.url(), "bezrealitky", "detail_9000003.html");

    lifecycle.applyDetail(ref, adapter.fetchDetail(ref, TestCrawlContext.of(http)));

    Map<String, Object> l = row(FLAT_ID);
    assertThat(l.get("status")).isEqualTo("REMOVED");
    assertThat(l.get("removal_evidence")).isEqualTo("http_404");
    assertThat(l.get("last_detail_status")).isEqualTo("NOT_FOUND");
  }
}
