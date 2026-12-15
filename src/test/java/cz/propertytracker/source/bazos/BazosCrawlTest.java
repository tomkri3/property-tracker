package cz.propertytracker.source.bazos;

import static cz.propertytracker.source.bazos.BazosPages.flats;
import static cz.propertytracker.source.bazos.BazosPages.html;
import static cz.propertytracker.source.bazos.BazosPages.page;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UpsertOutcome;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import org.junit.jupiter.api.Test;

/**
 * Paging of the nationwide bazos lists (docs/PLAN.md §10.4) through a fake session: the stop rules
 * (0 cards, 404, offset past the total), FULL completeness counted nationally and the NEWEST stop.
 */
class BazosCrawlTest {

  final BazosAdapter adapter = new BazosAdapter(URI.create(BazosPages.BASE));
  final CollectingSink sink = new CollectingSink();

  /** A sink that answers {@code outcome} for every summary and keeps them. */
  static final class StubSink implements ListingSink {
    final List<ListingSummary> accepted = new ArrayList<>();
    final Function<ListingSummary, UpsertOutcome> outcome;

    StubSink(Function<ListingSummary, UpsertOutcome> outcome) {
      this.outcome = outcome;
    }

    @Override
    public UpsertOutcome accept(ListingSummary s) {
      accepted.add(s);
      return outcome.apply(s);
    }
  }

  CrawlResult crawl(CrawlMode mode, FakeHttpSession http, ListingSink sink) {
    return adapter.crawl(BazosAdapter.FLATS, mode, TestCrawlContext.of(http), sink);
  }

  /** A three-page "country" of 105 ads: 40 TOP + 40 + 25; 8 + 5 + 1 of them in MSK. */
  static FakeHttpSession threePages() {
    return new FakeHttpSession()
        .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 105, 0)))
        .on(flats(40), uri -> html(uri, page("list_byt_o4560.html", 41, 80, 105, 0)))
        .on(flats(80), uri -> html(uri, page("list_byt_o9120.html", 81, 105, 105, 0)));
  }

  // --- FULL
  // ---------------------------------------------------------------------------------------

  @Test
  void fullCountsEveryCardNationallyAndEmitsOnlyMsk() {
    FakeHttpSession http = threePages();

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.siteTotal()).isEqualTo(105);
    assertThat(r.itemsScanned()).isEqualTo(105);
    assertThat(r.pagesFetched()).isEqualTo(3);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.parseErrors()).isZero();
    assertThat(sink.summaries()).hasSize(14);
    assertThat(sink.summaries())
        .allSatisfy(s -> assertThat(s.locality().region()).isEqualTo("MSK"));
    // offset 80 + 40 >= 105: no fourth request
    assertThat(http.requested())
        .containsExactly(URI.create(flats(0)), URI.create(flats(40)), URI.create(flats(80)));
  }

  @Test
  void theRealPagesUseTheOffsetPaths() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), "bazos", "list_byt_o0.html")
            .on(flats(40), "bazos", "list_byt_o9600.html");
    CrawlResult r = crawl(CrawlMode.FULL, http, sink);
    assertThat(http.requested())
        .containsExactly(
            URI.create("https://reality.bazos.cz/prodam/byt/"),
            URI.create("https://reality.bazos.cz/prodam/byt/40/"));
    // the national total of the first page
    assertThat(r.siteTotal()).isEqualTo(9144);
  }

  @Test
  void a404PastTheEndIsTheEnd() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 41, 0)))
            .on(flats(40), "bazos", "list_byt_o9600.html");

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(r.siteTotal()).isEqualTo(41);
    assertThat(sink.summaries()).hasSize(8);
  }

  @Test
  void anEmptyPageIsTheEnd() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)))
            .on(flats(40), uri -> html(uri, FixtureLoader.text("bazos", "list_byt_o9600.html")));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(r.itemsScanned()).isEqualTo(40);
  }

  @Test
  void anUnexpectedStatusStopsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)))
            .on(flats(40), uri -> BazosPages.response(410, uri, ""));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("unexpected-status 410: " + flats(40));
  }

  @Test
  void aFailedPageStopsIncompleteAndKeepsWhatWasScanned() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)))
            .on(
                flats(40),
                uri -> {
                  throw new FetchFailedException(uri, 503, "503 three times", null);
                });

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("fetch-failed: " + flats(40));
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(sink.summaries()).hasSize(8);
  }

  @Test
  void aPageShowingAnotherRangeStopsIncomplete() {
    // e.g. the site ignoring the offset and serving the first page again
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)))
            .on(flats(40), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("unexpected-page: " + flats(40));
    assertThat(r.itemsScanned()).isEqualTo(40);
  }

  @Test
  void aRedirectedPageStopsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 100, 0)))
            .on(
                flats(40),
                uri ->
                    new HttpResponse(
                        301, uri, uri, List.of(), Map.of("Location", List.of("/")), new byte[0]))
            .on(BazosPages.BASE + "/", uri -> html(uri, "<html><body>home</body></html>"));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).startsWith("unexpected-redirect: ");
  }

  @Test
  void maxPagesStopsIncomplete() {
    FakeHttpSession http = threePages();

    CrawlResult r =
        adapter.crawl(
            BazosAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(2), sink);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
    assertThat(r.pagesFetched()).isEqualTo(2);
    assertThat(http.requested()).hasSize(2);
  }

  @Test
  void aCardRepeatedOnTheNextPageIsScannedAndSentOnce() {
    // page 2 repeats page 1 (ads shifted down by 40 new ones while we paged)
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o4560.html", 1, 40, 80, 0)))
            .on(flats(40), uri -> html(uri, page("list_byt_o4560.html", 41, 80, 80, 0)));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(sink.summaries()).hasSize(5);
    assertThat(sink.duplicates()).isZero();
  }

  @Test
  void housesTooAndAMissingTotalIsAParseError() {
    String noHeader =
        FixtureLoader.text("bazos", "list_dum_o8160.html").replace("Zobrazeno", "Ukázáno");
    FakeHttpSession http =
        new FakeHttpSession()
            .on(BazosPages.HOUSES, uri -> html(uri, noHeader))
            .on(BazosPages.HOUSES + "40/", "bazos", "list_byt_o9600.html");

    CrawlResult r =
        adapter.crawl(BazosAdapter.HOUSES, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(r.siteTotal()).isNull();
    assertThat(r.parseErrors()).isEqualTo(1);
    assertThat(sink.summaries()).hasSize(4);
    assertThat(sink.summaries())
        .allSatisfy(s -> assertThat(s.type()).isEqualTo(PropertyType.HOUSE));
  }

  // --- unreadable locations (FIX-B) --------------------------------------------------------------

  /** Every location cell of {@code html} replaced by {@code cell} (the "Lokalita" header kept). */
  static String locations(String html, String cell) {
    return html.replaceAll(
        "<div class=\"inzeratylok\">[^<]+<br>[0-9]{3} [0-9]{2}</div>",
        Matcher.quoteReplacement("<div class=\"inzeratylok\">" + cell + "</div>"));
  }

  /** R1: a markup change that hides the PSČ gave a COMPLETE run without a single MSK card. */
  @Test
  void unreadableLocationsAreParseErrorsAndMakeTheCrawlIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                flats(0),
                uri -> html(uri, locations(page("list_byt_o0.html", 1, 40, 80, 0), "neuvedeno")))
            .on(
                flats(40),
                uri ->
                    html(uri, locations(page("list_byt_o4560.html", 41, 80, 80, 1), "neuvedeno")));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.itemsScanned()).isEqualTo(80);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.parseErrors()).isEqualTo(80);
    assertThat(r.incompleteReason()).isEqualTo("unreadable-locations: 80 of 80 cards");
    assertThat(sink.summaries()).isEmpty();
  }

  @Test
  void aPostcodeOutsideItsOwnLineIsStillRead() {
    // the <br> gone ("Ostrava 702 00") and a "PSČ" prefix: both still give the PSČ
    String noBreak =
        page("list_byt_o0.html", 1, 40, 80, 0)
            .replaceAll("(<div class=\"inzeratylok\">[^<]+)<br>", "$1 ");
    String prefixed =
        page("list_byt_o4560.html", 41, 80, 80, 1)
            .replaceAll("(<div class=\"inzeratylok\">[^<]+<br>)([0-9]{3} [0-9]{2})", "$1PSČ $2");
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, noBreak))
            .on(flats(40), uri -> html(uri, prefixed));

    CrawlResult r = crawl(CrawlMode.FULL, http, sink);

    assertThat(r.parseErrors()).isZero();
    assertThat(r.incompleteReason()).isNull();
    assertThat(sink.summaries()).hasSize(13); // 8 + 5 MSK cards, as with the intact markup
    assertThat(sink.summaries())
        .allSatisfy(s -> assertThat(s.locality().postcode()).matches("[0-9]{5}"));
  }

  @Test
  void aFewUnreadableLocationsAreParseErrorsBelowOnePercent() {
    assertThat(BazosAdapter.tooManyUnreadable(0, 0)).isFalse();
    assertThat(BazosAdapter.tooManyUnreadable(90, 9144)).isFalse(); // 0.98%
    assertThat(BazosAdapter.tooManyUnreadable(92, 9144)).isTrue(); // 1.01%
    assertThat(BazosAdapter.tooManyUnreadable(1, 80)).isTrue();
  }

  // --- NEWEST
  // -------------------------------------------------------------------------------------

  /** Two TOP pages, then date-ordered pages (IDs shifted per page) of a big country. */
  static FakeHttpSession bigCountry() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(flats(0), uri -> html(uri, page("list_byt_o0.html", 1, 40, 9144, 0)))
            .on(flats(40), uri -> html(uri, page("list_byt_o0.html", 41, 80, 9144, 1)));
    for (int i = 2; i < 12; i++) {
      int offset = i * 40;
      int shift = i;
      http.on(
          flats(offset),
          uri -> html(uri, page("list_byt_o4560.html", offset + 1, offset + 40, 9144, shift)));
    }
    return http;
  }

  @Test
  void newestStopsOnePageAfterTheFirstKnownPageBehindTheTopBlock() {
    FakeHttpSession http = bigCountry();
    StubSink unchanged = new StubSink(s -> UpsertOutcome.UNCHANGED);

    CrawlResult r = crawl(CrawlMode.NEWEST, http, unchanged);

    // TOP, TOP (all UNCHANGED, but TOP pages never stop it), known page at 80, one more at 120
    assertThat(http.requested())
        .containsExactly(
            URI.create(flats(0)),
            URI.create(flats(40)),
            URI.create(flats(80)),
            URI.create(flats(120)));
    assertThat(r.pagesFetched()).isEqualTo(4);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("newest-stop: offset 80 was known");
    assertThat(r.itemsScanned()).isEqualTo(160);
    assertThat(unchanged.accepted).hasSize(8 + 8 + 5 + 5);
  }

  @Test
  void newestGoesOnWhileMskCardsAreNew() {
    FakeHttpSession http = bigCountry();
    // NEW on offsets 80 and 120, UNCHANGED from offset 160 on
    Set<String> fresh = new HashSet<>();
    for (int shift : List.of(2, 3)) {
      for (String id : List.of("900000077", "900000105", "900000106", "900000107", "900000116")) {
        fresh.add(String.valueOf(Long.parseLong(id) + shift * 1_000_000_000L));
      }
    }
    StubSink sink =
        new StubSink(
            s -> fresh.contains(s.externalId()) ? UpsertOutcome.NEW : UpsertOutcome.UNCHANGED);

    CrawlResult r = crawl(CrawlMode.NEWEST, http, sink);

    assertThat(http.requested()).hasSize(6);
    assertThat(http.requested().getLast()).isEqualTo(URI.create(flats(200)));
    assertThat(r.incompleteReason()).isEqualTo("newest-stop: offset 160 was known");
  }

  @Test
  void oneNewMskCardMakesAPageUnknown() {
    FakeHttpSession http = bigCountry();
    String oneNew = String.valueOf(900000116L + 2 * 1_000_000_000L); // offset 80's last MSK card
    StubSink sink =
        new StubSink(
            s -> s.externalId().equals(oneNew) ? UpsertOutcome.CHANGED : UpsertOutcome.UNCHANGED);

    CrawlResult r = crawl(CrawlMode.NEWEST, http, sink);

    assertThat(http.requested()).hasSize(5);
    assertThat(r.incompleteReason()).isEqualTo("newest-stop: offset 120 was known");
  }

  @Test
  void aPageWithoutMskCardsCountsAsKnownAndDuplicatesAreKnown() {
    // every card outside MSK on offset 80: known although the sink answers NEW for everything
    String noMsk =
        page("list_byt_o4560.html", 81, 120, 9144, 2)
            .replaceAll("<br>7\\d\\d \\d\\d</div>", "<br>190 00</div>");
    FakeHttpSession http = bigCountry().on(flats(80), uri -> html(uri, noMsk));

    CrawlResult r = crawl(CrawlMode.NEWEST, http, sink);

    assertThat(http.requested()).hasSize(4);
    assertThat(r.incompleteReason()).isEqualTo("newest-stop: offset 80 was known");
    // emitted: the two TOP pages and offset 120
    assertThat(sink.summaries()).hasSize(8 + 8 + 5);
  }

  @Test
  void newestIsCappedAndNeverComplete() {
    BazosAdapter capped =
        new BazosAdapter(URI.create(BazosPages.BASE), PostcodeRegistry.shared(), 3);
    FakeHttpSession http = bigCountry();

    CrawlResult r =
        capped.crawl(BazosAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), sink);

    assertThat(http.requested()).hasSize(3);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("newest-max-pages");

    // a small country: NEWEST reaches the end, but still reports reachedEnd = false
    CollectingSink all = new CollectingSink();
    CrawlResult end = crawl(CrawlMode.NEWEST, threePages(), all);
    assertThat(end.reachedEnd()).isFalse();
    assertThat(end.incompleteReason()).isEqualTo("newest: reached the end of the list");
    assertThat(end.itemsScanned()).isEqualTo(105);
    assertThat(all.summaries()).hasSize(14);
  }

  // --- contract
  // -----------------------------------------------------------------------------------

  @Test
  void modesPartitionsAndHosts() {
    FakeHttpSession http = new FakeHttpSession();
    assertThat(adapter.code()).isEqualTo("bazos");
    assertThat(adapter.hosts()).containsExactly("reality.bazos.cz");
    assertThat(adapter.modes()).containsExactlyInAnyOrder(CrawlMode.FULL, CrawlMode.NEWEST);
    assertThat(adapter.partitions())
        .containsExactly(BazosAdapter.FLATS, BazosAdapter.HOUSES, BazosAdapter.LANDS);
    assertThat(BazosAdapter.FLATS.key()).isEqualTo("SALE/FLAT/MSK");
    assertThat(BazosAdapter.HOUSES.key()).isEqualTo("SALE/HOUSE/MSK");
    assertThatThrownBy(() -> crawl(CrawlMode.RECONCILE, http, sink))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(http.requested()).isEmpty();
  }
}
