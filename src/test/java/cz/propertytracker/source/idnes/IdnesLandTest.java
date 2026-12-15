package cz.propertytracker.source.idnes;

import static org.assertj.core.api.Assertions.assertThat;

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
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import org.junit.jupiter.api.Test;

/** Building plots on idnes: the building-plot list, the mixed land list and a plot detail. */
class IdnesLandTest {

  static final String BASE = "https://reality.idnes.cz";
  static final String LANDS = BASE + "/s/prodej/pozemky/stavebni-pozemek/moravskoslezsky-kraj/";
  static final String DETAIL_URL =
      BASE + "/detail/prodej/pozemek/ukazka-2/6b200581bbbb000000000002/";

  final IdnesAdapter adapter = new IdnesAdapter(URI.create(BASE));

  static IdnesListPage page(String name) {
    return IdnesListPage.parse(
        FixtureLoader.text("idnes", name), URI.create(LANDS), PropertyType.LAND, s -> "h-" + s);
  }

  static ListingSummary card(IdnesListPage p, String id) {
    return p.cards().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().summary();
  }

  @Test
  void theBuildingPlotListPath() {
    assertThat(IdnesAdapter.LANDS.key()).isEqualTo("SALE/LAND/MSK");
    FakeHttpSession http =
        new FakeHttpSession().on(LANDS, "idnes", "list_pozemky_stavebni_p0.html");
    CollectingSink sink = new CollectingSink();
    CrawlResult r =
        adapter.crawl(
            IdnesAdapter.LANDS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(http.requested()).containsExactly(URI.create(LANDS));
    assertThat(r.siteTotal()).isEqualTo(1008);
    assertThat(r.itemsScanned()).isEqualTo(25);
    assertThat(r.parseErrors()).isZero();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
    assertThat(sink.summaries()).hasSize(25);
  }

  @Test
  void buildingPlotCards() {
    IdnesListPage p = page("list_pozemky_stavebni_p0.html");
    assertThat(p.siteTotal()).isEqualTo(1008);
    assertThat(p.hasNext()).isTrue();
    assertThat(p.parseErrors()).isZero();
    assertThat(p.cards()).hasSize(25);
    ListingSummary s = card(p, "6b200581bbbb000000000002");
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING);
    assertThat(s.landAreaM2()).isEqualByComparingTo("1112");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(3_620_000));
    assertThat(s.locality().city()).isEqualTo("Vratimov");
    assertThat(s.locality().district()).isEqualTo("Ostrava-město");
    assertThat(s.url()).isEqualTo(DETAIL_URL);
    assertThat(p.cards()).allSatisfy(c -> assertThat(c.summary().landAreaM2()).isNotNull());
    assertThat(p.cards())
        .allSatisfy(c -> assertThat(c.summary().subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING));
  }

  @Test
  void aMixedLandListMarksTheOtherKinds() {
    IdnesListPage p = page("list_pozemky_p0.html");
    assertThat(p.siteTotal()).isEqualTo(2002);
    assertThat(p.cards()).hasSize(25);
    long building =
        p.cards().stream()
            .filter(c -> LandKinds.SUBTYPE_BUILDING.equals(c.summary().subtype()))
            .count();
    long other =
        p.cards().stream()
            .filter(c -> LandKinds.SUBTYPE_OTHER.equals(c.summary().subtype()))
            .count();
    // 14 "stavebního pozemku", 3 zahrady + 3 pole + 1 louky + 1 lesa; the 3 commercial plots are
    // not marked "other" (this list is never crawled: the building-plot path is)
    assertThat(other).isEqualTo(8);
    assertThat(building).isEqualTo(17);
  }

  @Test
  void aPlotDetail() {
    FakeHttpSession http = new FakeHttpSession().on(DETAIL_URL, "idnes", "detail_land.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "6b200581bbbb000000000002", DETAIL_URL, PropertyType.LAND),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING);
    assertThat(s.landAreaM2()).isEqualByComparingTo("1112");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(3_620_000));
    assertThat(s.location()).isNotNull();
    assertThat(s.agencyRef()).isNotNull();
    assertThat(d.floorNp()).isNull();
    assertThat(d.floorsTotal()).isNull();
    assertThat(s.locality().region()).isEqualTo("MSK");
  }

  @Test
  void aPlotDetailWithoutAnyRefTypeIsStillLand() {
    FakeHttpSession http = new FakeHttpSession().on(DETAIL_URL, "idnes", "detail_land.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "6b200581bbbb000000000002", DETAIL_URL, PropertyType.UNKNOWN),
            TestCrawlContext.of(http));
    assertThat(((DetailResult.Active) r).detail().fields().type()).isEqualTo(PropertyType.LAND);
  }

  @Test
  void aSlugLessPlotRefFetchesThePozemekPath() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                BASE + "/detail/prodej/pozemek/x/6b200581bbbb000000000002/",
                "idnes",
                "detail_land.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(
                7, "6b200581bbbb000000000002", "https://example.test/w", PropertyType.LAND),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    assertThat(http.requested().getFirst().getPath()).startsWith("/detail/prodej/pozemek/");
  }
}
