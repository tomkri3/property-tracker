package cz.propertytracker.source.bazos;

import static cz.propertytracker.source.bazos.BazosPages.flats;
import static cz.propertytracker.source.bazos.BazosPages.html;
import static cz.propertytracker.source.bazos.BazosPages.page;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.listing.RunSink;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The bazos adapter's output through the real lifecycle on PostGIS: a FULL crawl of the nationwide
 * lists stores only the MSK ads, a detail adds GPS, expiry and the description, a NEWEST run
 * afterwards sees only UNCHANGED listings and stops, and a removal at or after {@code
 * unavailable_after} is recorded as {@code expired} (lifecycle rules 1, 3, 7).
 */
@CrawlIntegrationTest
class BazosLifecycleIT {

  static final String FLAT = "900000025";
  static final String EXPIRED_FLAT = "900000001";

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;
  @Autowired BazosAdapter springAdapter;

  final BazosAdapter adapter = new BazosAdapter(URI.create(BazosPages.BASE));
  long runId = 4000;

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where source = 'bazos'").update();
    clock.set(Instant.parse("2026-12-10T08:00:00Z"));
  }

  /** Three list pages of a country of 9 144 ads, then 404: 105 cards, 14 in MSK. */
  static FakeHttpSession lists() {
    return new FakeHttpSession()
        .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 9144, 0)))
        .on(flats(40), uri -> html(uri, page("list_byt_o4560.html", 41, 80, 9144, 0)))
        .on(flats(80), uri -> html(uri, page("list_byt_o9120.html", 81, 120, 9144, 0)))
        .on(flats(120), "bazos", "list_byt_o9600.html");
  }

  RunSink sink(CrawlMode mode) {
    return lifecycle.openSink(
        new CrawlScope("bazos", BazosAdapter.FLATS, mode, runId++, lifecycle.now(), true));
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql(
            "select *, ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon"
                + " from listing where source = 'bazos' and external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  ListingRef ref(String externalId) {
    Map<String, Object> r = row(externalId);
    return new ListingRef(
        ((Number) r.get("id")).longValue(), externalId, (String) r.get("url"), PropertyType.FLAT);
  }

  DetailResult detail(String externalId, String fixture) {
    ListingRef ref = ref(externalId);
    FakeHttpSession http = new FakeHttpSession().on(ref.url(), "bazos", fixture);
    DetailResult result = adapter.fetchDetail(ref, TestCrawlContext.of(http));
    lifecycle.applyDetail(ref, result);
    return result;
  }

  CrawlResult fullCrawl() {
    RunSink sink = sink(CrawlMode.FULL);
    CrawlResult r =
        adapter.crawl(BazosAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(lists()), sink);
    assertThat(sink.created()).isEqualTo(14);
    return r;
  }

  @Test
  void theSpringBeanIsConfigured() {
    assertThat(springAdapter.code()).isEqualTo("bazos");
    assertThat(springAdapter.modes()).contains(CrawlMode.NEWEST);
  }

  @Test
  void aFullCrawlStoresOnlyTheMskAds() {
    CrawlResult r = fullCrawl();

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.siteTotal()).isEqualTo(9144);
    assertThat(r.itemsScanned()).isEqualTo(105);
    assertThat(
            jdbc.sql("select count(*) from listing where source = 'bazos'")
                .query(Long.class)
                .single())
        .isEqualTo(14L);
    assertThat(
            jdbc.sql(
                    "select count(*) from listing where source = 'bazos'"
                        + " and (region <> 'MSK' or district is null or postcode is null)")
                .query(Long.class)
                .single())
        .isZero();
    Map<String, Object> l = row(FLAT);
    assertThat(l.get("status")).isEqualTo("ACTIVE");
    assertThat(l.get("partition_key")).isEqualTo("SALE/FLAT/MSK");
    assertThat(l.get("district")).isEqualTo("Frýdek-Místek");
    assertThat(l.get("postcode")).isEqualTo("73961");
    assertThat(l.get("price_czk")).isEqualTo(4_020_000L);
    assertThat(l.get("disposition")).isEqualTo("3+1");
    assertThat(l.get("seller_kind")).isEqualTo("UNKNOWN");
    assertThat((String) l.get("seller_group_hash")).matches("[0-9a-f]{64}");
    assertThat(l.get("source_created_at")).isNull();
    assertThat(l.get("expires_at")).isNull();
    // a text price
    Map<String, Object> dohodou = row("900000077");
    assertThat(dohodou.get("price_czk")).isNull();
    assertThat(dohodou.get("price_on_request")).isEqualTo(true);
    assertThat(dohodou.get("price_note")).isEqualTo("Dohodou");
  }

  @Test
  void theDetailAddsGpsExpiryAndDescriptionAndANewestRunAfterItChangesNothing() {
    fullCrawl();
    assertThat(detail(FLAT, "detail_900000025.html")).isInstanceOf(DetailResult.Active.class);

    Map<String, Object> l = row(FLAT);
    assertThat(l.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat((Double) l.get("lat")).isBetween(49.682, 49.684);
    assertThat((Double) l.get("lon")).isBetween(18.652, 18.654);
    assertThat(((Timestamp) l.get("expires_at")).toInstant())
        .isEqualTo(Instant.parse("2027-02-05T05:11:45Z"));
    assertThat(l.get("seller_kind")).isEqualTo("PRIVATE");
    Map<String, Object> d =
        jdbc.sql(
                "select payload::text as payload, description_text from listing_detail"
                    + " where listing_id = :id")
            .param("id", l.get("id"))
            .query()
            .singleRow();
    assertThat((String) d.get("payload")).contains("\"lastModified\": \"2026-12-07T05:15:07Z\"");
    assertThat((String) d.get("description_text")).contains("Přímý majitel");

    // NEWEST: the TOP page, then a page of known ads, then one more page
    FakeHttpSession http = lists();
    RunSink newest = sink(CrawlMode.NEWEST);
    CrawlResult r =
        adapter.crawl(BazosAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), newest);

    assertThat(newest.created()).isZero();
    assertThat(newest.changed()).isZero();
    assertThat(newest.unchanged()).isEqualTo(14);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("newest-stop: offset 40 was known");
    assertThat(http.requested()).hasSize(3);
    Map<String, Object> after = row(FLAT);
    assertThat(after.get("seller_kind")).isEqualTo("PRIVATE");
    assertThat(after.get("expires_at")).isEqualTo(l.get("expires_at"));
    assertThat(after.get("lat")).isEqualTo(l.get("lat"));
  }

  @Test
  void aRemovalAfterUnavailableAfterIsExpiredNotAProbableSale() {
    fullCrawl();
    // expires 2026-12-09T00:51:42Z, before the clock's 2026-12-10
    detail(EXPIRED_FLAT, "detail_900000001.html");
    // expires 2027-02-05
    detail(FLAT, "detail_900000025.html");

    assertThat(detail(EXPIRED_FLAT, "detail_410.html"))
        .isEqualTo(new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
    assertThat(detail(FLAT, "detail_301"))
        .isEqualTo(new DetailResult.NotFound(301, RemovalEvidence.BAZOS_REDIRECT_GONE));

    Map<String, Object> expired = row(EXPIRED_FLAT);
    assertThat(expired.get("status")).isEqualTo("REMOVED");
    assertThat(expired.get("last_detail_status")).isEqualTo("NOT_FOUND");
    assertThat(expired.get("removal_evidence")).isEqualTo(RemovalEvidence.EXPIRED);
    Map<String, Object> gone = row(FLAT);
    assertThat(gone.get("status")).isEqualTo("REMOVED");
    assertThat(gone.get("removal_evidence")).isEqualTo(RemovalEvidence.BAZOS_REDIRECT_GONE);
  }

  @Test
  void aWrongSlugKeepsTheListingActiveAndStoresTheSlugFreeUrl() {
    fullCrawl();
    jdbc.sql("update listing set url = :u where source = 'bazos' and external_id = :e")
        .param("u", BazosPages.BASE + "/inzerat/" + FLAT + "/stary-slug.php")
        .param("e", FLAT)
        .update();

    assertThat(detail(FLAT, "detail_900000025_wrongslug.html"))
        .isInstanceOf(DetailResult.Active.class);

    Map<String, Object> l = row(FLAT);
    assertThat(l.get("status")).isEqualTo("ACTIVE");
    assertThat(l.get("url")).isEqualTo("https://reality.bazos.cz/inzerat/900000025/x.php");
  }
}
