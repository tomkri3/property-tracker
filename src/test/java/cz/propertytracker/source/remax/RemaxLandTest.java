package cz.propertytracker.source.remax;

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
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Plots on RE/MAX: the land list ("moravskoslezky-kraj" as the site spells it) and details. */
class RemaxLandTest {

  static final String BASE = "https://www.remax-czech.cz";
  static final String LIST = BASE + "/reality/pozemky/prodej/moravskoslezky-kraj/";
  static final String A_URL = BASE + "/reality/detail/900205/prodej-pozemku-920-m2-ostrava";
  static final String B_URL = BASE + "/reality/detail/900211/prodej-pozemku-3971-m2-ostravice";

  final RemaxAdapter adapter = new RemaxAdapter(URI.create(BASE));

  static HttpResponse page(URI uri, String body) {
    return new HttpResponse(
        200,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=utf-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  static RemaxListPage list(String html) {
    return RemaxListPage.parse(html, URI.create(LIST), PropertyType.LAND, "MSK");
  }

  ListingDetail active(String id, String url, String html) {
    FakeHttpSession http = new FakeHttpSession().on(url, uri -> page(uri, html));
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, id, url, PropertyType.LAND), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  @Test
  void landListCards() {
    RemaxListPage p = list(FixtureLoader.text("remax", "msk-land-p1.html"));
    assertThat(p.siteTotal()).isEqualTo(97);
    assertThat(p.cards()).hasSize(21);
    assertThat(p.parseErrors()).isZero();
    assertThat(p.hasNext()).isTrue();
    ListingSummary s = p.cards().getFirst().summary();
    assertThat(s.externalId()).isEqualTo("900201");
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.title()).isEqualTo("Prodej pozemku 2514 m², Dolní Lutyně");
    assertThat(s.landAreaM2()).isEqualByComparingTo("2514");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.subtype()).isNull(); // the card does not name the plot kind
    assertThat(s.price()).isEqualTo(Price.of(2_360_000));
    assertThat(s.locality().city()).isEqualTo("Dolní Lutyně");
    assertThat(s.location()).isNotNull();
    assertThat(p.cards()).allSatisfy(c -> assertThat(c.summary().landAreaM2()).isPositive());
  }

  @Test
  void theLandPartitionCrawlsItsOwnListAndStoresEveryCard() {
    // one card of the page names a forest: stored with subtype "ostatni", never dropped
    String html =
        FixtureLoader.text("remax", "msk-land-p1.html")
            .replace("Prodej pozemku 1541 m², Bohumín", "Prodej lesa 1541 m², Bohumín");
    FakeHttpSession http = new FakeHttpSession().on(LIST, uri -> page(uri, html));
    CollectingSink sink = new CollectingSink();
    CrawlResult r =
        adapter.crawl(
            RemaxAdapter.LANDS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(RemaxAdapter.LANDS.key()).isEqualTo("SALE/LAND/MSK");
    assertThat(http.requested()).containsExactly(URI.create(LIST));
    assertThat(r.siteTotal()).isEqualTo(97);
    assertThat(r.itemsScanned()).isEqualTo(21);
    assertThat(sink.summaries()).hasSize(21);
    assertThat(sink.summaries())
        .filteredOn(s -> s.externalId().equals("900202"))
        .extracting(ListingSummary::subtype)
        .containsExactly(LandKinds.SUBTYPE_OTHER);
  }

  @Test
  void aBuildingPlotDetail() {
    ListingDetail d = active("900211", B_URL, FixtureLoader.text("remax", "detail-land-b.html"));
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.LAND);
    assertThat(s.subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING); // "Druh pozemku: Pro bydlení"
    assertThat(s.landAreaM2()).isEqualByComparingTo("3971");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.disposition()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(4_170_000));
    assertThat(s.agencyRef()).isNotNull();
    assertThat(d.floorNp()).isNull();
  }

  @Test
  void aPlotWithAPriceOnRequest() {
    ListingDetail d = active("900205", A_URL, FixtureLoader.text("remax", "detail-land-a.html"));
    assertThat(d.fields().landAreaM2()).isEqualByComparingTo("920");
    assertThat(d.fields().subtype()).isEqualTo(LandKinds.SUBTYPE_BUILDING);
    assertThat(d.fields().price().onRequest()).isTrue();
  }

  @Test
  void anotherPlotKindOnTheDetail() {
    String html =
        FixtureLoader.text("remax", "detail-land-b.html")
            .replace("Pro bydlení", "Zemědělský pozemek");
    assertThat(active("900211", B_URL, html).fields().subtype()).isEqualTo(LandKinds.SUBTYPE_OTHER);
  }

  @Test
  void anUnnamedPlotKindStaysNull() {
    String html =
        FixtureLoader.text("remax", "detail-land-b.html").replace("Pro bydlení", "Komerční");
    assertThat(active("900211", B_URL, html).fields().subtype()).isNull();
  }

  @Test
  void theWordAfterProdejDecidesTheSlugHint() {
    for (String[] c :
        new String[][] {
          {"prodej-pozemku-pro-rodinny-dum-ostrava", "LAND"},
          {"prodej-pozemku-2514-m2-dolni-lutyne", "LAND"},
          {"prodej-bytu-v-rodinnem-dome-ostrava", "FLAT"},
          {"prodej-domu-s-pozemkem-4-kk", "HOUSE"},
          {"prodej-chaty-s-pozemkem-ostrava", "HOUSE"},
          {"prodej-ostrava", "UNKNOWN"},
        }) {
      assertThat(adapter.recognize(URI.create(BASE + "/reality/detail/900211/" + c[0])))
          .as(c[0])
          .map(UrlMatch::typeHint)
          .contains(PropertyType.valueOf(c[1]));
    }
  }

  @Test
  void recognizesAPlotSlug() {
    assertThat(adapter.recognize(URI.create(B_URL)))
        .contains(new UrlMatch("900211", B_URL, PropertyType.LAND));
  }
}
