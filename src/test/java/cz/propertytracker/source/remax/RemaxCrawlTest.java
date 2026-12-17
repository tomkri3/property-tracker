package cz.propertytracker.source.remax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Paging of the RE/MAX lists (docs/PLAN.md §10.3) on the 0F fixtures, through a fake session. */
class RemaxCrawlTest {

  static final String BASE = "https://www.remax-czech.cz";
  static final String FLATS = BASE + "/reality/byty/prodej/moravskoslezky-kraj/";
  static final String HOUSES = BASE + "/reality/domy-a-vily/prodej/moravskoslezky-kraj/";

  final RemaxAdapter adapter = new RemaxAdapter(URI.create(BASE));
  final CollectingSink sink = new CollectingSink();

  CrawlResult crawl(String list, CrawlMode mode, FakeHttpSession http) {
    return adapter.crawl(
        list.equals(HOUSES) ? RemaxAdapter.HOUSES : RemaxAdapter.FLATS,
        mode,
        TestCrawlContext.of(http),
        sink);
  }

  static HttpResponse html(URI uri, String body) {
    return new HttpResponse(
        200,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=UTF-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  /** A fixture with its header total replaced. */
  static String withTotal(String fixture, int total) {
    String html = FixtureLoader.text("remax", fixture);
    String replaced =
        html.replaceFirst("z celkem <span>\\d+</span>", "z celkem <span>" + total + "</span>");
    assertThat(replaced).isNotEqualTo(html);
    return replaced;
  }

  List<String> ids() {
    return sink.summaries().stream().map(ListingSummary::externalId).toList();
  }

  @Test
  void pagesUntilTheLastPageAndFlagsAUniqueCountBelowTheTotal() {
    // pages 1, 2 and 3 serve the fixtures of pages 1, 5 and 7 (the last): 60 of 144 listings
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "remax", "msk-flats-p1.html")
            .on(FLATS + "?stranka=2", "remax", "msk-flats-p5.html")
            .on(FLATS + "?stranka=3", "remax", "msk-flats-p7.html");

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(http.requested())
        .containsExactly(
            URI.create(FLATS), URI.create(FLATS + "?stranka=2"), URI.create(FLATS + "?stranka=3"));
    assertThat(r.siteTotal()).isEqualTo(144);
    assertThat(r.pagesFetched()).isEqualTo(3);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.parseErrors()).isZero();
    assertThat(r.itemsScanned()).isEqualTo(60);
    assertThat(r.incompleteReason()).isEqualTo("unique-count: scanned 60 of 144");
    assertThat(sink.summaries()).hasSize(60);
    assertThat(sink.duplicates()).isZero();
    assertThat(ids().getFirst()).isEqualTo("900124");
    assertThat(ids().getLast()).isEqualTo("900007");
    // sold listings are part of FULL: 2 on page 5, all 18 of page 7
    assertThat(sink.summaries().stream().filter(s -> s.state() == ListingState.SOLD)).hasSize(20);
    assertThat(sink.summaries())
        .filteredOn(s -> s.state() == ListingState.SOLD)
        .allSatisfy(s -> assertThat(s.price()).isNull());
  }

  @Test
  void aUniqueCountEqualToTheTotalIsComplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, uri -> html(uri, withTotal("msk-flats-p1.html", 39)))
            .on(FLATS + "?stranka=2", uri -> html(uri, withTotal("msk-flats-p7.html", 39)));

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.siteTotal()).isEqualTo(39);
    assertThat(r.itemsScanned()).isEqualTo(39);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
  }

  /** R1: one card that failed to parse kept the partition PARTIAL for good. */
  @Test
  void aCardThatFailsToParseIsScannedAndCountedAsAParseError() {
    String title = "Prodej bytu 4+1 v družstevním vlastnictví 81 m², Bruntál";
    String broken =
        withTotal("msk-flats-p1.html", 39)
            .replace("data-title=\"" + title + "\"", "data-title=\"\"")
            .replace("<strong>" + title + "</strong>", "<strong></strong>");
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, uri -> html(uri, broken))
            .on(FLATS + "?stranka=2", uri -> html(uri, withTotal("msk-flats-p7.html", 39)));
    CollectingSink sink = new CollectingSink();

    CrawlResult r =
        adapter.crawl(RemaxAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(r.itemsScanned()).isEqualTo(39);
    assertThat(r.parseErrors()).isEqualTo(1);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(sink.summaries()).hasSize(38);
  }

  @Test
  void swappedItemsAreDedupedAndTheMissedOneMakesTheRunIncomplete() {
    // between the two requests 900124 (page 1) and 900032 (page 2) swapped places: 900124 is seen
    // twice, 900032 never
    String page2 =
        withTotal("msk-flats-p7.html", 39)
            .replace("/reality/detail/900032/", "/reality/detail/900124/");
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, uri -> html(uri, withTotal("msk-flats-p1.html", 39)))
            .on(FLATS + "?stranka=2", uri -> html(uri, page2));

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.itemsScanned()).isEqualTo(38);
    assertThat(sink.summaries()).hasSize(38);
    assertThat(sink.duplicates()).isZero();
    assertThat(ids()).doesNotHaveDuplicates().doesNotContain("900032");
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isEqualTo("unique-count: scanned 38 of 39");
  }

  @Test
  void theLastPageIsTheOnlyRequestWhenItIsFirst() {
    FakeHttpSession http = new FakeHttpSession().on(HOUSES, "remax", "msk-houses-p5.html");

    CrawlResult r = crawl(HOUSES, CrawlMode.FULL, http);

    assertThat(http.requested()).containsExactly(URI.create(HOUSES));
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.siteTotal()).isEqualTo(100);
    assertThat(r.itemsScanned()).isEqualTo(16);
    assertThat(sink.summaries())
        .allSatisfy(s -> assertThat(s.type()).isEqualTo(PropertyType.HOUSE));
    assertThat(sink.summaries().stream().filter(s -> s.state() == ListingState.SOLD)).hasSize(13);
  }

  @Test
  void reconcileCrawlsTheListsThatHideReservedListings() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS + "?reserved=1", "remax", "msk-flats-noreserved-p5.html")
            .on(FLATS + "?reserved=1&stranka=2", "remax", "msk-flats-p7.html");

    CrawlResult r = crawl(FLATS, CrawlMode.RECONCILE, http);

    assertThat(http.requested())
        .containsExactly(
            URI.create(FLATS + "?reserved=1"), URI.create(FLATS + "?reserved=1&stranka=2"));
    assertThat(r.siteTotal()).isEqualTo(131);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.itemsScanned()).isEqualTo(39);
    assertThat(r.incompleteReason()).isEqualTo("unique-count: scanned 39 of 131");
    // none of the 13 reserved flats is on the RECONCILE list
    assertThat(ids()).doesNotContainAnyElementsOf(RemaxListPageTest.RESERVED);
    assertThat(ids()).contains("900011", "900042");
    // sold cards are still sold
    assertThat(sink.summaries().stream().filter(s -> s.state() == ListingState.SOLD)).hasSize(33);
  }

  @Test
  void aReconcileRedirectThatDropsTheReservedParameterIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                FLATS + "?reserved=1",
                uri ->
                    new HttpResponse(
                        301,
                        uri,
                        uri,
                        List.of(),
                        Map.of("Location", List.of("/reality/byty/prodej/moravskoslezky-kraj/")),
                        new byte[0]))
            .on(FLATS, "remax", "msk-flats-p1.html");

    CrawlResult r = crawl(FLATS, CrawlMode.RECONCILE, http);

    assertThat(r.incompleteReason()).startsWith("unexpected-redirect: ");
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.pagesFetched()).isZero();
    assertThat(sink.summaries()).isEmpty();
  }

  @Test
  void aRedirectPastTheEndIsParsedOnceAndNeverLooped() {
    // page 2 vanished (listings removed): the site redirects it to page 1, which is now the last
    AtomicInteger page1 = new AtomicInteger();
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                FLATS,
                uri ->
                    FixtureLoader.load(
                        "remax",
                        page1.getAndIncrement() == 0 ? "msk-flats-p1.html" : "msk-flats-p7.html",
                        uri))
            .on(
                FLATS + "?stranka=2",
                uri ->
                    new HttpResponse(
                        302,
                        uri,
                        uri,
                        List.of(),
                        Map.of("Location", List.of("/reality/byty/prodej/moravskoslezky-kraj/")),
                        new byte[0]));

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(http.requested())
        .containsExactly(URI.create(FLATS), URI.create(FLATS + "?stranka=2"), URI.create(FLATS));
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.itemsScanned()).isEqualTo(39);
    assertThat(r.incompleteReason()).isEqualTo("unique-count: scanned 39 of 144");
  }

  @Test
  void aNextLinkWithoutNewCardsStopsInsteadOfLooping() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "remax", "msk-flats-p1.html")
            .on(FLATS + "?stranka=2", "remax", "msk-flats-p1.html");

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(http.requested()).hasSize(2);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("no-new-cards: " + FLATS + "?stranka=2");
    assertThat(sink.summaries()).hasSize(21);
  }

  @Test
  void anEmptyPageWithANextLinkStops() {
    String empty =
        FixtureLoader.text("remax", "msk-flats-p1.html")
            .replace("class=\"pl-items__item\"", "class=\"pl-items__gone\"");
    FakeHttpSession http = new FakeHttpSession().on(FLATS, uri -> html(uri, empty));

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("empty-page: " + FLATS);
  }

  @Test
  void aRedirectElsewhereStopsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "remax", "msk-flats-p1.html")
            .on(
                FLATS + "?stranka=2",
                uri ->
                    new HttpResponse(
                        301, uri, uri, List.of(), Map.of("Location", List.of("/")), new byte[0]))
            .on(BASE + "/", uri -> html(uri, "<html><body>home</body></html>"));

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("unexpected-redirect: ");
    assertThat(r.pagesFetched()).isEqualTo(1);
  }

  @Test
  void maxPagesStopsTheCrawlIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "remax", "msk-flats-p1.html")
            .on(FLATS + "?stranka=2", "remax", "msk-flats-p5.html");

    CrawlResult r =
        adapter.crawl(
            RemaxAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);

    assertThat(http.requested()).containsExactly(URI.create(FLATS));
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
    assertThat(r.siteTotal()).isEqualTo(144);
    assertThat(sink.summaries()).hasSize(21);
  }

  @Test
  void aFailedPageEndsTheCrawlWithAReasonAndKeepsWhatWasScanned() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "remax", "msk-flats-p1.html")
            .on(
                FLATS + "?stranka=2",
                uri -> {
                  throw new FetchFailedException(uri, 503, "503 three times", null);
                });

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("fetch-failed: " + FLATS + "?stranka=2");
    assertThat(sink.summaries()).hasSize(21);
  }

  @Test
  void anUnexpectedStatusEndsTheCrawlIncomplete() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "remax", "msk-flats-p1.html");

    CrawlResult r = crawl(FLATS, CrawlMode.FULL, http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("unexpected-status 404: " + FLATS + "?stranka=2");
  }

  @Test
  void pageNumbersOfListUris() {
    String path = "/reality/byty/prodej/moravskoslezky-kraj/";
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS), path, false)).isEqualTo(1);
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS + "?stranka=7"), path, false)).isEqualTo(7);
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS + "?reserved=1&stranka=3"), path, true))
        .isEqualTo(3);
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS + "?reserved=1"), path, true)).isEqualTo(1);
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS + "?stranka=3"), path, true)).isNull();
    assertThat(RemaxAdapter.pageNumber(URI.create(FLATS + "?reserved=1"), path, false)).isNull();
    assertThat(RemaxAdapter.pageNumber(URI.create(HOUSES), path, false)).isNull();
  }

  @Test
  void fullAndReconcileOnItsOwnPartitions() {
    FakeHttpSession http = new FakeHttpSession();
    assertThat(adapter.modes()).containsExactlyInAnyOrder(CrawlMode.FULL, CrawlMode.RECONCILE);
    assertThat(adapter.partitions())
        .containsExactly(RemaxAdapter.FLATS, RemaxAdapter.HOUSES, RemaxAdapter.LANDS);
    assertThat(adapter.code()).isEqualTo("remax");
    assertThat(adapter.hosts()).containsExactly("www.remax-czech.cz");
    assertThatThrownBy(() ->
            adapter.crawl(RemaxAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), sink))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(http.requested()).isEmpty();
  }
}
