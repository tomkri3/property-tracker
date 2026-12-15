package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Plots on bazos: the national {@code /prodam/pozemek/} list filtered to MSK, and details. */
class BazosLandTest {

  static final String BASE = BazosPages.BASE;
  static final String LANDS = BASE + "/prodam/pozemek/";
  static final String BUILDING_ID = "900001040";
  static final String INVEST_ID = "900001022";
  static final String BUILDING_URL = BASE + "/inzerat/" + BUILDING_ID + "/ukazka.php";
  static final String INVEST_URL = BASE + "/inzerat/" + INVEST_ID + "/ukazka.php";

  final BazosAdapter adapter = new BazosAdapter(URI.create(BASE));
  final TestCrawlContext ctx = TestCrawlContext.of(new FakeHttpSession());

  BazosListPage list(String html) {
    return BazosListPage.parse(
        html, URI.create(LANDS), PropertyType.LAND, PostcodeRegistry.shared(), ctx::pseudonymize);
  }

  static ListingSummary summary(BazosListPage lp, String id) {
    return lp.cards().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().summary();
  }

  @Test
  void theNationalLandListHasTwoMskCards() {
    BazosListPage lp = list(FixtureLoader.text("bazos", "list_pozemek_o0.html"));
    assertThat(lp.siteTotal()).isEqualTo(13_629);
    assertThat(lp.rangeStart()).isEqualTo(1);
    assertThat(lp.cards()).hasSize(40);
    assertThat(lp.parseErrors()).isZero();
    assertThat(lp.cards().stream().filter(BazosListPage.Card::msk)).hasSize(2);
    assertThat(lp.cards().stream().map(BazosListPage.Card::id)).doesNotHaveDuplicates();

    ListingSummary building = summary(lp, BUILDING_ID);
    assertThat(building.type()).isEqualTo(PropertyType.LAND);
    assertThat(building.subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING);
    assertThat(building.landAreaM2()).isEqualByComparingTo("1022");
    assertThat(building.usableAreaM2()).isNull();
    assertThat(building.disposition()).isNull();
    assertThat(building.price()).isEqualTo(Price.of(1_930_000));
    assertThat(building.locality().region()).isEqualTo("MSK");
    assertThat(building.url()).isEqualTo(BUILDING_URL.replace("ukazka", "x"));

    ListingSummary invest = summary(lp, INVEST_ID);
    assertThat(invest.subtype()).isNull(); // "Investiční pozemek": the kind is ambiguous
    assertThat(invest.landAreaM2()).isEqualByComparingTo("31806");
    assertThat(invest.price()).isEqualTo(Price.of(4_700_000));
  }

  @Test
  void theLandPartitionCountsTheNationalCardsAndEmitsOnlyMsk() {
    FakeHttpSession http = new FakeHttpSession().on(LANDS, "bazos", "list_pozemek_o0.html");
    CollectingSink sink = new CollectingSink();
    CrawlResult r =
        adapter.crawl(
            BazosAdapter.LANDS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(BazosAdapter.LANDS.key()).isEqualTo("SALE/LAND/MSK");
    assertThat(http.requested()).containsExactly(URI.create(LANDS));
    assertThat(r.siteTotal()).isEqualTo(13_629);
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(sink.summaries())
        .extracting(ListingSummary::externalId)
        .containsExactlyInAnyOrder(BUILDING_ID, INVEST_ID);
  }

  @Test
  void aCardOfAnotherKindIsStoredAsOstatni() {
    String html =
        FixtureLoader.text("bazos", "list_pozemek_o0.html")
            .replace("Investiční pozemek 31 806 m² – Třinec", "Prodej louky 31 806 m² – Třinec");
    FakeHttpSession http =
        new FakeHttpSession().on(LANDS, uri -> BazosPages.response(200, uri, html));
    CollectingSink sink = new CollectingSink();
    CrawlResult r =
        adapter.crawl(
            BazosAdapter.LANDS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(r.itemsScanned()).isEqualTo(40);
    // never dropped: a plot must not go MISSING because its text was classified another way
    assertThat(sink.summaries())
        .extracting(ListingSummary::externalId)
        .containsExactlyInAnyOrder(BUILDING_ID, INVEST_ID);
    assertThat(sink.summaries())
        .filteredOn(s -> s.externalId().equals(INVEST_ID))
        .extracting(ListingSummary::subtype)
        .containsExactly(LandKinds.SUBTYPE_OTHER);
  }

  @Test
  void plotAreaFromTheTextHasNoUpperLimit() {
    assertThat(BazosText.plotArea("Prodej pozemku 31 806 m²", null)).isEqualByComparingTo("31806");
    assertThat(BazosText.plotArea("Stavební pozemek", "pozemek o výměře 1 200 m2, cena dohodou"))
        .isEqualByComparingTo("1200");
    assertThat(BazosText.plotArea("Stavební pozemek", "cena dohodou")).isNull();
  }

  @Test
  void aBuildingPlotDetail() {
    FakeHttpSession http =
        new FakeHttpSession().on(BUILDING_URL, "bazos", "detail_land_stavebni.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, BUILDING_ID, BUILDING_URL, PropertyType.LAND),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING);
    assertThat(s.landAreaM2()).isEqualByComparingTo("1022");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(1_930_000));
    assertThat(s.location()).isNotNull();
    assertThat(d.floorNp()).isNull();
  }

  @Test
  void anAmbiguousPlotDetailKeepsASubtypeOfNull() {
    FakeHttpSession http =
        new FakeHttpSession().on(INVEST_URL, "bazos", "detail_land_investicni.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, INVEST_ID, INVEST_URL, PropertyType.UNKNOWN),
            TestCrawlContext.of(http));
    ListingDetail d = ((DetailResult.Active) r).detail();
    assertThat(d.fields().type()).isEqualTo(PropertyType.LAND); // from the breadcrumb
    assertThat(d.fields().subtype()).isNull();
    assertThat(d.fields().landAreaM2()).isEqualByComparingTo("31806");
  }

  @Test
  void recognizesAPlotByItsSlug() {
    String url = BASE + "/inzerat/900001040/prodej-stavebniho-pozemku-terlicko.php";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("900001040", BASE + "/inzerat/900001040/x.php", PropertyType.LAND));
    // a house or flat word wins over a plot word; a plot only when alone
    for (String slug :
        List.of(
            "prodej-rodinneho-domu-a-pozemku-ostrava",
            "prodej-domu-s-pozemky-karvina",
            "dum-a-pozemek")) {
      assertThat(adapter.recognize(URI.create(BASE + "/inzerat/900001041/" + slug + ".php")))
          .map(UrlMatch::typeHint)
          .as(slug)
          .contains(PropertyType.HOUSE);
    }
    assertThat(
            adapter.recognize(
                URI.create(BASE + "/inzerat/900001041/prodej-bytu-s-pozemkem-ostrava.php")))
        .map(UrlMatch::typeHint)
        .contains(PropertyType.FLAT);
    assertThat(
            adapter.recognize(
                URI.create(BASE + "/inzerat/900001041/prodej-pozemku-pro-rodinny-dum-ostrava.php")))
        .map(UrlMatch::typeHint)
        .contains(PropertyType.HOUSE); // house word present: the bazos slug is free text
    assertThat(BazosFields.typeFromSlug("stavebni-pozemek-ostrava")).isEqualTo(PropertyType.LAND);
    assertThat(BazosFields.typeFromSlug("byt-a-dum-a-pozemek")).isEqualTo(PropertyType.UNKNOWN);
    assertThat(List.of(BazosFields.typeFromCategory(BASE + "/prodam/pozemek/")))
        .containsExactly(PropertyType.LAND);
  }
}
