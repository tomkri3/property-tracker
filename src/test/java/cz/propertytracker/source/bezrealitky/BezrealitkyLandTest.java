package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Plots on bezrealitky: the land list, details with a plot kind, the inactive page. */
class BezrealitkyLandTest {

  static final String BASE = "https://www.bezrealitky.cz";
  static final String LIST = BASE + "/vypis/nabidka-prodej/pozemek/moravskoslezsky-kraj";
  static final String MEADOW_URL =
      BASE + "/nemovitosti-byty-domy/9000104-nabidka-prodej-pozemku-mesto-albrechtice";
  static final String GARDEN_URL =
      BASE + "/nemovitosti-byty-domy/9000114-nabidka-prodej-pozemku-orlova";

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create(BASE));

  static HttpResponse page(URI uri, int status, String body) {
    return new HttpResponse(
        status,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=utf-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  DetailResult fetch(String id, String url, String html) {
    FakeHttpSession http = new FakeHttpSession().on(url, uri -> page(uri, 200, html));
    return adapter.fetchDetail(
        new ListingRef(7, id, url, PropertyType.LAND), TestCrawlContext.of(http));
  }

  ListingDetail active(String id, String url, String html) {
    DetailResult r = fetch(id, url, html);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  @Test
  void landListPageCountsEveryCardButStoresOnlyOwnerPlots() {
    BezrealitkyListPage p =
        BezrealitkyListPage.parse(
            FixtureLoader.text("bezrealitky", "list_pozemek_msk_p1.html"),
            PropertyType.LAND,
            "MSK");
    assertThat(p.totalCount()).isEqualTo(82);
    assertThat(p.limit()).isEqualTo(15);
    assertThat(p.estateTypes()).containsExactly("POZEMEK");
    assertThat(p.cards()).hasSize(15);
    assertThat(p.parseErrors()).isZero();
    // 14 of the 15 plots are INVESTUJ_DO_POLE imports (excluded, as for flats and houses)
    assertThat(p.cards().stream().filter(BezrealitkyListPage.Card::excluded)).hasSize(14);
    ListingSummary s =
        p.cards().stream().filter(c -> !c.excluded()).findFirst().orElseThrow().summary();
    assertThat(s.externalId()).isEqualTo("9000104");
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.title()).isEqualTo("Prodej pozemku 5669 m²");
    assertThat(s.landAreaM2()).isEqualByComparingTo("5669");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.subtype()).isNull(); // the list says landType UNDEFINED
    assertThat(s.price()).isEqualTo(Price.of(310_000));
    assertThat(s.locality().city()).isEqualTo("Město Albrechtice");
    assertThat(s.url()).isEqualTo(MEADOW_URL);
  }

  @Test
  void theLandPartitionCrawlsItsOwnListAndCountsAllScanned() {
    FakeHttpSession http =
        new FakeHttpSession().on(LIST, "bezrealitky", "list_pozemek_msk_p1.html");
    CollectingSink sink = new CollectingSink();
    CrawlResult r =
        adapter.crawl(
            BezrealitkyAdapter.LANDS,
            CrawlMode.FULL,
            TestCrawlContext.of(http).withMaxPages(1),
            sink);
    assertThat(BezrealitkyAdapter.LANDS.key()).isEqualTo("SALE/LAND/MSK");
    assertThat(http.requested()).containsExactly(URI.create(LIST));
    assertThat(r.siteTotal()).isEqualTo(82);
    assertThat(r.itemsScanned()).isEqualTo(15);
    assertThat(r.parseErrors()).isZero();
    assertThat(sink.summaries()).hasSize(1);
    assertThat(BezrealitkyAdapter.lastPage(82, 15)).isEqualTo(6);
  }

  @Test
  void aMeadowDetailIsAnotherKind() {
    ListingDetail d =
        active("9000104", MEADOW_URL, FixtureLoader.text("bezrealitky", "detail_land_meadow.html"));
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.subtype()).isEqualTo(LandKinds.SUBTYPE_OTHER);
    assertThat(s.landAreaM2()).isEqualByComparingTo("5669");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(310_000));
    assertThat(s.location()).isNotNull();
    assertThat(s.locality().region()).isEqualTo("MSK");
    assertThat(d.floorNp()).isNull();
  }

  @Test
  void aGardenDetailIsAnotherKind() {
    ListingDetail d =
        active("9000114", GARDEN_URL, FixtureLoader.text("bezrealitky", "detail_land_garden.html"));
    assertThat(d.fields().subtype()).isEqualTo(LandKinds.SUBTYPE_OTHER);
    assertThat(d.fields().landAreaM2()).isEqualByComparingTo("431");
  }

  @Test
  void aBuildingPlotKindBecomesTheCanonicalSubtype() {
    String html =
        FixtureLoader.text("bezrealitky", "detail_land_meadow.html")
            .replace("\"landType\":\"LOUKA\"", "\"landType\":\"STAVEBNI_PARCELA\"");
    assertThat(active("9000104", MEADOW_URL, html).fields().subtype())
        .isEqualTo(LandKinds.SUBTYPE_BUILDING);
  }

  @Test
  void anUndefinedKindStaysNull() {
    String html =
        FixtureLoader.text("bezrealitky", "detail_land_meadow.html")
            .replace("\"landType\":\"LOUKA\"", "\"landType\":\"UNDEFINED\"");
    assertThat(active("9000104", MEADOW_URL, html).fields().subtype()).isNull();
  }

  /** The bug: a removed advert answers 200 with active=false; that was an Error, not a removal. */
  @Test
  void anInactiveAdvertIsRemovedWithItsDeactivationDay() {
    DetailResult r =
        fetch(
            "9000104", MEADOW_URL, FixtureLoader.text("bezrealitky", "detail_land_inactive.html"));
    assertThat(r).isInstanceOf(DetailResult.Inactive.class);
    DetailResult.Inactive i = (DetailResult.Inactive) r;
    assertThat(i.evidence()).isEqualTo(RemovalEvidence.BEZREALITKY_INACTIVE);
    assertThat(i.since()).isEqualTo(LocalDate.of(2026, 11, 30));
  }

  @Test
  void anArchivedAdvertWithoutADateIsInactiveWithoutSince() {
    String html =
        FixtureLoader.text("bezrealitky", "detail_land_meadow.html")
            .replace("\"archived\":false", "\"archived\":true");
    DetailResult r = fetch("9000104", MEADOW_URL, html);
    assertThat(r).isInstanceOf(DetailResult.Inactive.class);
    assertThat(((DetailResult.Inactive) r).since()).isNull();
    assertThat(((DetailResult.Inactive) r).evidence())
        .isEqualTo(RemovalEvidence.BEZREALITKY_INACTIVE);
  }

  @Test
  void recognizesAPlotSlug() {
    assertThat(adapter.recognize(URI.create(MEADOW_URL)))
        .contains(new UrlMatch("9000104", MEADOW_URL, PropertyType.LAND));
    String noCity = BASE + "/nemovitosti-byty-domy/9000106-nabidka-prodej-pozemku";
    assertThat(adapter.recognize(URI.create(noCity)))
        .contains(new UrlMatch("9000106", noCity, PropertyType.LAND));
  }
}
