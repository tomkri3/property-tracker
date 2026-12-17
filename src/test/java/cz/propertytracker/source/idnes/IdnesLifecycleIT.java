package cz.propertytracker.source.idnes;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The idnes adapter's output through the real lifecycle on PostGIS: a crawled card plus its detail
 * give the stored listing, its price row and the top floor (lifecycle rules 1, 7 and 11).
 */
@CrawlIntegrationTest
class IdnesLifecycleIT {

  static final String BASE = "https://reality.idnes.cz";
  static final String FLATS = BASE + "/s/prodej/byty/moravskoslezsky-kraj/";

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;

  final IdnesAdapter adapter = new IdnesAdapter(URI.create(BASE));

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where source = 'idnes'").update();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql(
            "select *, ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon"
                + " from listing where source = 'idnes' and external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  DetailResult crawlThenDetail(String externalId, String detailFixture) {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p70.html");
    TestCrawlContext ctx = TestCrawlContext.of(http);
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope("idnes", IdnesAdapter.FLATS, CrawlMode.FULL, 1, lifecycle.now(), true));
    CrawlResult r = adapter.crawl(IdnesAdapter.FLATS, CrawlMode.FULL, ctx, sink);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(sink.created()).isEqualTo(17);

    Map<String, Object> card = row(externalId);
    String url = (String) card.get("url");
    http.on(url, "idnes", detailFixture);
    ListingRef ref =
        new ListingRef(((Number) card.get("id")).longValue(), externalId, url, PropertyType.FLAT);
    DetailResult result = adapter.fetchDetail(ref, ctx);
    lifecycle.applyDetail(ref, result);
    return result;
  }

  @Test
  void aTopFloorFlatIsYesAfterItsDetail() {
    String id = "677be443aaaa000000000029";
    DetailResult result = crawlThenDetail(id, "detail_flat_reserved.html");
    assertThat(result).isInstanceOf(DetailResult.Active.class);

    Map<String, Object> l = row(id);
    assertThat(l.get("status")).isEqualTo("ACTIVE");
    assertThat(l.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat(l.get("floor_np")).isEqualTo(3);
    assertThat(l.get("floors_total")).isEqualTo(3);
    assertThat(l.get("top_floor")).isEqualTo("YES");
    assertThat(l.get("top_floor_evidence")).isEqualTo("fields");
    assertThat(l.get("reserved")).isEqualTo(true);
    assertThat(l.get("disposition")).isEqualTo("2+kk");
    assertThat(l.get("price_czk")).isEqualTo(5_180_000L);
    assertThat(l.get("agency_ref")).isEqualTo("TST-0003");
    assertThat(l.get("agency_name")).isEqualTo("Realitka Omikron s.r.o.");
    assertThat(l.get("district")).isEqualTo("Ostrava-město");
    assertThat(l.get("region")).isEqualTo("MSK");
    assertThat((Double) l.get("lat")).isBetween(49.862, 49.864);
    assertThat((Double) l.get("lon")).isBetween(18.102, 18.104);
    assertThat(l.get("partition_key")).isEqualTo("SALE/FLAT/MSK");
    // one price row: the detail repeats the card's price
    assertThat(
            jdbc.sql("select count(*) from listing_price where listing_id = :id")
                .param("id", l.get("id"))
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    Map<String, Object> detail =
        jdbc.sql(
                "select payload::text as payload, description_text from listing_detail"
                    + " where listing_id = :id")
            .param("id", l.get("id"))
            .query()
            .singleRow();
    assertThat((String) detail.get("payload")).contains("\"Podlaží\": \"2. patro (3. NP)\"");
    assertThat((String) detail.get("description_text")).isNotBlank();
  }

  @Test
  void aCrawlAfterTheDetailChangesNothing() {
    String id = "677be443aaaa000000000029";
    crawlThenDetail(id, "detail_flat_reserved.html");
    Map<String, Object> before = row(id);

    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p70.html");
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope("idnes", IdnesAdapter.FLATS, CrawlMode.FULL, 2, lifecycle.now(), true));
    adapter.crawl(IdnesAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(sink.changed()).isZero();
    assertThat(sink.unchanged()).isEqualTo(17);
    Map<String, Object> after = row(id);
    assertThat(after.get("title")).isEqualTo(before.get("title"));
    assertThat(after.get("locality_text")).isEqualTo(before.get("locality_text"));
    assertThat(after.get("top_floor")).isEqualTo("YES");
  }

  @Test
  void aLowerFloorIsNo() {
    // the discounted flat ("1. patro (2. NP)" of 6) is on the first list page
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p0.html");
    TestCrawlContext ctx = TestCrawlContext.of(http).withMaxPages(1);
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope("idnes", IdnesAdapter.FLATS, CrawlMode.FULL, 3, lifecycle.now(), true));
    adapter.crawl(IdnesAdapter.FLATS, CrawlMode.FULL, ctx, sink);
    String id = "6ac4ab75aaaa000000000024";
    Map<String, Object> card = row(id);
    http.on((String) card.get("url"), "idnes", "detail_flat_discount.html");
    ListingRef ref =
        new ListingRef(
            ((Number) card.get("id")).longValue(), id, (String) card.get("url"), PropertyType.FLAT);
    lifecycle.applyDetail(ref, adapter.fetchDetail(ref, ctx));

    assertThat(row(id).get("top_floor")).isEqualTo("NO");
    assertThat(row(id).get("top_floor_evidence")).isEqualTo("fields");
  }
}
