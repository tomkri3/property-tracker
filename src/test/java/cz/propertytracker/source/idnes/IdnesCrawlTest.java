package cz.propertytracker.source.idnes;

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
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Paging of the idnes lists (docs/PLAN.md §10.1) on the 0F fixtures, through a fake session. */
class IdnesCrawlTest {

  static final String BASE = "https://reality.idnes.cz";
  static final String FLATS = BASE + "/s/prodej/byty/moravskoslezsky-kraj/";
  static final String HOUSES = BASE + "/s/prodej/domy/moravskoslezsky-kraj/";

  /**
   * Tip regionu cards of the fixtures (position 0); none repeats a regular card of the fixtures.
   */
  static final String TIP_P0 = "6ae88741aaaa000000000055";

  static final String TIP_P70 = "6a831027aaaa000000000080";

  final IdnesAdapter adapter = new IdnesAdapter(URI.create(BASE));
  final CollectingSink sink = new CollectingSink();

  CrawlResult crawlFlats(FakeHttpSession http) {
    return adapter.crawl(IdnesAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);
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

  List<String> ids() {
    return sink.summaries().stream().map(ListingSummary::externalId).toList();
  }

  @Test
  void firstPageThenLastPageReachesTheEnd() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "idnes", "list_byty_p0.html")
            .on(FLATS + "?page=1", "idnes", "list_byty_p70.html");

    CrawlResult r = crawlFlats(http);

    assertThat(r.siteTotal()).isEqualTo(1697);
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.parseErrors()).isZero();
    // 24 + 16 regular cards, plus the two tip listings (their regular cards are on other pages)
    assertThat(r.itemsScanned()).isEqualTo(42);
    assertThat(sink.summaries()).hasSize(42);
    assertThat(sink.duplicates()).isZero();
    assertThat(ids().getFirst()).isEqualTo("6a449d8faaaa000000000056");
    assertThat(ids().get(23)).isEqualTo("6a9e5d11aaaa000000000079");
    assertThat(ids().get(24)).isEqualTo("68baf874aaaa000000000081");
    assertThat(ids().get(39)).isEqualTo("6544cc8daaaa000000000094");
    // tip-only listings come last, so a regular card always wins
    assertThat(ids().subList(40, 42)).containsExactly(TIP_P0, TIP_P70);
    assertThat(http.requested()).containsExactly(URI.create(FLATS), URI.create(FLATS + "?page=1"));
  }

  @Test
  void aTipCardRepeatingARegularCardIsNotSentTwice() {
    // page 1's tip repeats page 0's first regular card; page 0's tip is a regular card on page 1
    String p70 =
        FixtureLoader.text("idnes", "list_byty_p70.html")
            .replace(TIP_P70, "6a449d8faaaa000000000056")
            .replace("68baf874aaaa000000000081", TIP_P0);
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "idnes", "list_byty_p0.html")
            .on(FLATS + "?page=1", uri -> html(uri, p70));

    CrawlResult r = crawlFlats(http);

    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(sink.summaries()).hasSize(40);
    assertThat(sink.duplicates()).isZero();
    assertThat(ids()).doesNotHaveDuplicates().contains(TIP_P0, "6a449d8faaaa000000000056");
    // the repeated tip listing was sent from its regular card on page 1
    assertThat(ids().indexOf(TIP_P0)).isEqualTo(24);
  }

  @Test
  void thePageWithoutNextLinkIsTheEnd() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p70.html");

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.siteTotal()).isEqualTo(1697);
    assertThat(r.itemsScanned()).isEqualTo(17);
    assertThat(http.requested()).hasSize(1);
  }

  @Test
  void aRedirectPastTheEndIsFollowedOnceAndNotLooped() {
    // pages 0-69 (p0's cards) and page 70 still had a "next" link when fetched; then listings were
    // removed, so page 71 no longer exists: 302 to page 70, which is now the last page
    AtomicInteger page70 = new AtomicInteger();
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p0.html");
    for (int page = 1; page < 70; page++) {
      http.on(FLATS + "?page=" + page, "idnes", "list_byty_p0.html");
    }
    http.on(
            FLATS + "?page=70",
            uri ->
                FixtureLoader.load(
                    "idnes",
                    page70.getAndIncrement() == 0 ? "list_byty_p0.html" : "list_byty_p70.html",
                    uri))
        .on(FLATS + "?page=71", "idnes", "list_byty_p71");

    CrawlResult r = crawlFlats(http);

    assertThat(http.requested()).hasSize(73);
    assertThat(http.requested().subList(70, 73))
        .containsExactly(
            URI.create(FLATS + "?page=70"),
            URI.create(FLATS + "?page=71"),
            URI.create(FLATS + "?page=70"));
    assertThat(r.pagesFetched()).isEqualTo(72);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.itemsScanned()).isEqualTo(42);
    assertThat(sink.summaries()).hasSize(42);
  }

  @Test
  void theRecordedRedirectPointsAtTheLastPage() {
    HttpResponse r = FixtureLoader.load("idnes", "list_byty_p71");
    assertThat(r.status()).isEqualTo(302);
    URI location = URI.create(r.header("Location").orElseThrow());
    assertThat(IdnesAdapter.pageNumber(location, "/s/prodej/byty/moravskoslezsky-kraj/"))
        .isEqualTo(70);
  }

  @Test
  void aRedirectToALaterPageOrElsewhereStopsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "idnes", "list_byty_p0.html")
            .on(
                FLATS + "?page=1",
                uri ->
                    new HttpResponse(
                        302, uri, uri, List.of(), Map.of("Location", List.of("/")), new byte[0]))
            .on(BASE + "/", uri -> html(uri, "<html><body>home</body></html>"));

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("unexpected-redirect: ");
    assertThat(r.pagesFetched()).isEqualTo(1);
  }

  @Test
  void maxPagesStopsTheCrawlIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "idnes", "list_byty_p0.html")
            .on(FLATS + "?page=1", "idnes", "list_byty_p70.html");

    CrawlResult r =
        adapter.crawl(
            IdnesAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);

    assertThat(http.requested()).containsExactly(URI.create(FLATS));
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
    assertThat(r.siteTotal()).isEqualTo(1697);
    assertThat(sink.summaries()).hasSize(25);
  }

  @Test
  void maxPagesOnTheLastPageStillReachesTheEnd() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p70.html");

    CrawlResult r =
        adapter.crawl(
            IdnesAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
  }

  @Test
  void aFailedPageEndsTheCrawlWithAReasonAndKeepsWhatWasScanned() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "idnes", "list_byty_p0.html")
            .on(
                FLATS + "?page=1",
                uri -> {
                  throw new FetchFailedException(uri, 503, "503 three times", null);
                });

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("fetch-failed: " + FLATS + "?page=1");
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(sink.summaries()).hasSize(25);
  }

  @Test
  void anUnexpectedStatusEndsTheCrawlIncomplete() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "idnes", "list_byty_p0.html");

    CrawlResult r = crawlFlats(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("unexpected-status 404: " + FLATS + "?page=1");
  }

  @Test
  void housesFirstAndLastPage() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(HOUSES, "idnes", "list_domy_p0.html")
            .on(HOUSES + "?page=1", "idnes", "list_domy_p57.html");

    CrawlResult r =
        adapter.crawl(IdnesAdapter.HOUSES, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(r.siteTotal()).isEqualTo(1377);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.parseErrors()).isZero();
    // 24 + 8 regular, plus two tip listings
    assertThat(r.itemsScanned()).isEqualTo(34);
    assertThat(sink.summaries()).hasSize(34);
    assertThat(sink.summaries())
        .allSatisfy(
            s -> assertThat(s.type()).isEqualTo(cz.propertytracker.source.PropertyType.HOUSE));
    assertThat(ids().getFirst()).isEqualTo("6a4e387daaaa000000000038");
    assertThat(ids().get(31)).isEqualTo("60cdcd24aaaa000000000126");
  }

  @Test
  void onlyFullModeAndItsOwnPartitions() {
    FakeHttpSession http = new FakeHttpSession();
    assertThat(adapter.modes()).containsExactly(CrawlMode.FULL);
    assertThat(adapter.partitions())
        .containsExactly(IdnesAdapter.FLATS, IdnesAdapter.HOUSES, IdnesAdapter.LANDS);
    assertThat(adapter.code()).isEqualTo("idnes");
    assertThat(adapter.hosts()).containsExactly("reality.idnes.cz");
    assertThatThrownBy(() ->
            adapter.crawl(IdnesAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), sink))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(http.requested()).isEmpty();
  }
}
