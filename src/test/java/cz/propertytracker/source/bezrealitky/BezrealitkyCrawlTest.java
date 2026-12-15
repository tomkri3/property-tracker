package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Paging of the bezrealitky lists (docs/PLAN.md §10.2) on the 0F fixtures, via a fake session. */
class BezrealitkyCrawlTest {

  static final String BASE = "https://www.bezrealitky.cz";
  static final String FLATS = BASE + "/vypis/nabidka-prodej/byt/moravskoslezsky-kraj";
  static final String HOUSES = BASE + "/vypis/nabidka-prodej/dum/moravskoslezsky-kraj";

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create(BASE));
  final CollectingSink sink = new CollectingSink();

  CrawlResult crawlFlats(FakeHttpSession http) {
    return adapter.crawl(BezrealitkyAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);
  }

  CrawlResult crawlHouses(FakeHttpSession http) {
    return adapter.crawl(
        BezrealitkyAdapter.HOUSES, CrawlMode.FULL, TestCrawlContext.of(http), sink);
  }

  static HttpResponse html(URI uri, String body) {
    return new HttpResponse(
        200,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=utf-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  /** A flats page with another totalCount (the list grew or shrank meanwhile). */
  static HttpResponse flatsWithTotal(URI uri, String fixture, int total) {
    String body =
        FixtureLoader.text("bezrealitky", fixture)
            .replace("\"totalCount\":54", "\"totalCount\":" + total);
    return html(uri, body);
  }

  List<String> ids() {
    return sink.summaries().stream().map(ListingSummary::externalId).toList();
  }

  @Test
  void housesBothPagesReachTheEndAndMatchTheTotal() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(HOUSES, "bezrealitky", "list_dum_msk_p1.html")
            .on(HOUSES + "?page=2", "bezrealitky", "list_dum_msk_p2.html");

    CrawlResult r = crawlHouses(http);

    assertThat(r.siteTotal()).isEqualTo(22);
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(r.itemsScanned()).isEqualTo(22);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.parseErrors()).isZero();
    assertThat(sink.summaries()).hasSize(22);
    assertThat(sink.duplicates()).isZero();
    assertThat(sink.summaries())
        .allSatisfy(s -> assertThat(s.type()).isEqualTo(PropertyType.HOUSE));
    assertThat(ids().getFirst()).isEqualTo("9000046");
    assertThat(ids().getLast()).isEqualTo("9000008");
    // page 1 as the site links it (no parameter), then ?page=2; ceil(22/15) = 2, so no page 3
    assertThat(http.requested())
        .containsExactly(URI.create(HOUSES), URI.create(HOUSES + "?page=2"));
  }

  @Test
  void flatsStopAtCeilOfTotalOver15() {
    // 54 flats = 4 pages; pages 2 and 3 are not in the fixtures, so page 1 stands in for them
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "bezrealitky", "list_byt_msk_p1.html")
            .on(FLATS + "?page=2", "bezrealitky", "list_byt_msk_p1.html")
            .on(FLATS + "?page=3", "bezrealitky", "list_byt_msk_p1.html")
            .on(FLATS + "?page=4", "bezrealitky", "list_byt_msk_p4.html");

    CrawlResult r = crawlFlats(http);

    assertThat(http.requested())
        .containsExactly(
            URI.create(FLATS),
            URI.create(FLATS + "?page=2"),
            URI.create(FLATS + "?page=3"),
            URI.create(FLATS + "?page=4"));
    assertThat(r.siteTotal()).isEqualTo(54);
    assertThat(r.pagesFetched()).isEqualTo(4);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    // distinct adverts: 15 + 9; the repeated pages are not sent twice
    assertThat(r.itemsScanned()).isEqualTo(24);
    assertThat(sink.summaries()).hasSize(24);
    assertThat(sink.duplicates()).isZero();
  }

  @Test
  void theLastPageIsTheEndOnItsOwn() {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS, uri -> flatsWithTotal(uri, "list_byt_msk_p4.html", 9));

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.siteTotal()).isEqualTo(9);
    assertThat(r.itemsScanned()).isEqualTo(9);
    assertThat(http.requested()).hasSize(1);
  }

  @Test
  void aRedirectPastTheEndIsFollowedOnceAndNotLooped() {
    // page 1 said 61 flats (5 pages); by the time page 5 is asked for, listings were removed: it
    // answers the recorded 307 to page 4, which now is the last page (54 flats)
    AtomicInteger page4 = new AtomicInteger();
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, uri -> flatsWithTotal(uri, "list_byt_msk_p1.html", 61))
            .on(FLATS + "?page=2", uri -> flatsWithTotal(uri, "list_byt_msk_p1.html", 61))
            .on(FLATS + "?page=3", uri -> flatsWithTotal(uri, "list_byt_msk_p1.html", 61))
            .on(
                FLATS + "?page=4",
                uri ->
                    page4.getAndIncrement() == 0
                        ? flatsWithTotal(uri, "list_byt_msk_p1.html", 61)
                        : FixtureLoader.load("bezrealitky", "list_byt_msk_p4.html", uri))
            .on(FLATS + "?page=5", "bezrealitky", "list_byt_msk_p5");

    CrawlResult r = crawlFlats(http);

    assertThat(http.requested())
        .containsExactly(
            URI.create(FLATS),
            URI.create(FLATS + "?page=2"),
            URI.create(FLATS + "?page=3"),
            URI.create(FLATS + "?page=4"),
            URI.create(FLATS + "?page=5"),
            URI.create(FLATS + "?page=4"));
    assertThat(r.pagesFetched()).isEqualTo(5);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.siteTotal()).isEqualTo(61);
    assertThat(r.itemsScanned()).isEqualTo(24);
    assertThat(sink.summaries()).hasSize(24);
  }

  @Test
  void theRecordedRedirectPointsAtTheLastPage() {
    HttpResponse r = FixtureLoader.load("bezrealitky", "list_byt_msk_p5");
    assertThat(r.status()).isEqualTo(307);
    URI location = URI.create(BASE).resolve(r.header("Location").orElseThrow());
    assertThat(
            BezrealitkyAdapter.pageNumber(
                location, "/vypis/nabidka-prodej/byt/moravskoslezsky-kraj"))
        .isEqualTo(4);
    assertThat(BezrealitkyAdapter.pageNumber(URI.create(FLATS), URI.create(FLATS).getPath()))
        .isEqualTo(1);
  }

  @Test
  void aRedirectToTheLastPageThatIsNotTheEndStopsIncomplete() {
    // page 2 redirects back to page 1, whose total still says 4 pages
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "bezrealitky", "list_byt_msk_p1.html")
            .on(
                FLATS + "?page=2",
                uri ->
                    new HttpResponse(
                        307,
                        uri,
                        uri,
                        List.of(),
                        Map.of(
                            "Location", List.of("/vypis/nabidka-prodej/byt/moravskoslezsky-kraj")),
                        new byte[0]));

    CrawlResult r = crawlFlats(http);

    assertThat(http.requested()).hasSize(3);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("redirected: ");
  }

  @Test
  void aRedirectElsewhereStopsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "bezrealitky", "list_byt_msk_p1.html")
            .on(
                FLATS + "?page=2",
                uri ->
                    new HttpResponse(
                        307, uri, uri, List.of(), Map.of("Location", List.of("/")), new byte[0]))
            .on(BASE + "/", uri -> html(uri, "<html><body>home</body></html>"));

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("unexpected-redirect: ");
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(sink.summaries()).hasSize(15);
  }

  @Test
  void maxPagesStopsTheCrawlIncomplete() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");

    CrawlResult r =
        adapter.crawl(
            BezrealitkyAdapter.FLATS,
            CrawlMode.FULL,
            TestCrawlContext.of(http).withMaxPages(1),
            sink);

    assertThat(http.requested()).containsExactly(URI.create(FLATS));
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
    assertThat(r.siteTotal()).isEqualTo(54);
    assertThat(sink.summaries()).hasSize(15);
  }

  @Test
  void maxPagesOnTheLastPageStillReachesTheEnd() {
    FakeHttpSession http = new FakeHttpSession().on(HOUSES, "bezrealitky", "list_dum_msk_p1.html");
    http.on(HOUSES + "?page=2", "bezrealitky", "list_dum_msk_p2.html");

    CrawlResult r =
        adapter.crawl(
            BezrealitkyAdapter.HOUSES,
            CrawlMode.FULL,
            TestCrawlContext.of(http).withMaxPages(2),
            sink);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
  }

  @Test
  void excludedImportTypesCountAsScannedButAreNotSent() {
    String p1 =
        FixtureLoader.text("bezrealitky", "list_dum_msk_p1.html")
            .replace("\"type\":\"BZR_COMFORT\"", "\"type\":\"OHNEMAKLER\"");
    FakeHttpSession http =
        new FakeHttpSession()
            .on(HOUSES, uri -> html(uri, p1))
            .on(HOUSES + "?page=2", "bezrealitky", "list_dum_msk_p2.html");

    CrawlResult r = crawlHouses(http);

    assertThat(r.itemsScanned()).isEqualTo(22);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(sink.summaries()).hasSize(21);
    assertThat(ids()).doesNotContain("9000046");
  }

  @Test
  void aFailedPageEndsTheCrawlWithAReasonAndKeepsWhatWasScanned() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "bezrealitky", "list_byt_msk_p1.html")
            .on(
                FLATS + "?page=2",
                uri -> {
                  throw new FetchFailedException(uri, 503, "503 three times", null);
                });

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("fetch-failed: " + FLATS + "?page=2");
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(sink.summaries()).hasSize(15);
  }

  @Test
  void anUnexpectedStatusEndsTheCrawlIncomplete() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_byt_msk_p1.html");

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("unexpected-status 404: " + FLATS + "?page=2");
  }

  @Test
  void anUnparseablePageIsAParseErrorAndIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS, uri -> html(uri, "<html><body>maintenance</body></html>"));

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.parseErrors()).isEqualTo(1);
    assertThat(r.siteTotal()).isNull();
    assertThat(r.incompleteReason()).startsWith("unparseable-page: ");
  }

  @Test
  void theHousesListServedForFlatsIsRejected() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "bezrealitky", "list_dum_msk_p1.html");

    CrawlResult r = crawlFlats(http);

    assertThat(r.incompleteReason()).startsWith("unexpected-list [DUM]");
    assertThat(sink.summaries()).isEmpty();
  }

  /** R1: the list guard checked the estate type only, not the offer and the region. */
  @Test
  void aRentalOrAnotherRegionsListIsRejected() {
    // the query arguments are a JSON key inside the JSON of the page: escaped quotes
    String rental =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("[\\\"PRODEJ\\\"]", "[\\\"PRONAJEM\\\"]");
    CrawlResult r = crawlFlats(new FakeHttpSession().on(FLATS, uri -> html(uri, rental)));
    assertThat(r.incompleteReason()).startsWith("unexpected-list [BYT] [PRONAJEM] region 497");
    assertThat(sink.summaries()).isEmpty();

    String praha =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("regionId\\\":\\\"497", "regionId\\\":\\\"440");
    CrawlResult p = crawlFlats(new FakeHttpSession().on(FLATS, uri -> html(uri, praha)));
    assertThat(p.incompleteReason()).startsWith("unexpected-list [BYT] [PRODEJ] region 440");
    assertThat(p.parseErrors()).isEqualTo(1);
    assertThat(sink.summaries()).isEmpty();
  }

  @Test
  void lastPageArithmetic() {
    assertThat(BezrealitkyAdapter.lastPage(54, 15)).isEqualTo(4);
    assertThat(BezrealitkyAdapter.lastPage(45, 15)).isEqualTo(3);
    assertThat(BezrealitkyAdapter.lastPage(22, null)).isEqualTo(2);
    assertThat(BezrealitkyAdapter.lastPage(0, 15)).isZero();
  }

  @Test
  void onlyFullModeAndItsOwnPartitions() {
    FakeHttpSession http = new FakeHttpSession();
    assertThat(adapter.modes()).containsExactly(CrawlMode.FULL);
    assertThat(adapter.partitions())
        .containsExactly(
            BezrealitkyAdapter.FLATS, BezrealitkyAdapter.HOUSES, BezrealitkyAdapter.LANDS);
    assertThat(adapter.code()).isEqualTo("bezrealitky");
    assertThat(adapter.hosts()).containsExactly("www.bezrealitky.cz");
    assertThatThrownBy(() ->
            adapter.crawl(
                BezrealitkyAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), sink))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(http.requested()).isEmpty();
  }
}
