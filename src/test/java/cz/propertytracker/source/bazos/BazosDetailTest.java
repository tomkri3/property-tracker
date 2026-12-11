package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Detail pages on the 0F fixtures; expected values from fixtures/bazos/MANIFEST.md. */
class BazosDetailTest {

  static final String BASE = BazosPages.BASE;
  static final String FLAT_URL =
      BASE + "/inzerat/900000025/prodam-byt-3-1-v-trinci-testovaci-inzerat.php";

  /** What is stored: the slug is the seller's title, so it is always x.php. */
  static final String FLAT_STORED = BASE + "/inzerat/900000025/x.php";

  static final String WRONG_SLUG_URL = BASE + "/inzerat/900000025/prodam-byt-v-trinci.php";
  static final String HOUSE_URL =
      BASE + "/inzerat/900000014/prodej-domu-5-1-v-kuncicich-pod-ondrejnikem.php";
  static final String EXPIRED_URL =
      BASE + "/inzerat/900000001/prodej-bytu-v-os-vl-2-1-63-m2-s-balkonem-modelova-ul.php";
  static final String GONE_URL = BASE + "/inzerat/99999999/x.php";
  static final String OLD_URL = BASE + "/inzerat/200000000/stary-inzerat.php";

  final BazosAdapter adapter = new BazosAdapter(URI.create(BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(FLAT_URL, "bazos", "detail_900000025.html")
          .on(WRONG_SLUG_URL, "bazos", "detail_900000025_wrongslug.html")
          .on(HOUSE_URL, "bazos", "detail_900000014.html")
          .on(EXPIRED_URL, "bazos", "detail_900000001.html")
          .on(GONE_URL, "bazos", "detail_410.html")
          .on(OLD_URL, "bazos", "detail_301");

  DetailResult fetch(String url, String id, PropertyType type) {
    return adapter.fetchDetail(new ListingRef(7, id, url, type), TestCrawlContext.of(http));
  }

  ListingDetail active(String url, String id, PropertyType type) {
    DetailResult r = fetch(url, id, type);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  static JsonNode payload(ListingDetail d) {
    return JsonMapper.shared().readTree(d.payloadJson());
  }

  /** R1: a slug-less watched URL does not tell the offer; the breadcrumb and the title do. */
  @Test
  void aRentalAdIsNotASale() {
    String section =
        FixtureLoader.text("bazos", "detail_900000025.html")
            .replace("reality.bazos.cz/prodam/", "reality.bazos.cz/pronajmu/");
    String bare = BASE + "/inzerat/900000025/";
    http.on(bare, uri -> BazosPages.html(uri, section));
    DetailResult r = fetch(bare, "900000025", PropertyType.UNKNOWN);
    assertThat(SaleOffer.isNotASale(r)).isTrue();
    assertThat(((DetailResult.Error) r).message()).contains("/pronajmu/");

    String title =
        FixtureLoader.text("bazos", "detail_900000025.html")
            .replaceFirst("(<H1 class=nadpisdetail>)[^<]*", "$1Pronajmu byt 3+1 v Třinci");
    http.on(bare, uri -> BazosPages.html(uri, title));
    assertThat(SaleOffer.isNotASale(fetch(bare, "900000025", PropertyType.UNKNOWN))).isTrue();

    assertThat(fetch(FLAT_URL, "900000025", PropertyType.FLAT))
        .isInstanceOf(DetailResult.Active.class);
  }

  /**
   * Re-review (FIX-D): live sales "Prodej bytu …" had a {@code pronajem-bytu-…} slug and were
   * refused by the watchlist. The slug never decides; the page (breadcrumb, title) does.
   */
  @Test
  void aSaleUnderARentalSlugIsActive() {
    String rentalSlug = BASE + "/inzerat/900000025/pronajem-bytu-21-44-m-ul-habrova-trinec.php";
    http.on(rentalSlug, "bazos", "detail_900000025.html");
    ListingDetail d = active(rentalSlug, "900000025", PropertyType.FLAT);
    assertThat(d.fields().title()).startsWith("Prodám byt");

    String rental =
        FixtureLoader.text("bazos", "detail_900000025.html")
            .replace("reality.bazos.cz/prodam/", "reality.bazos.cz/pronajmu/");
    String saleSlug = BASE + "/inzerat/900000025/prodam-byt-31-vhodny-k-pronajmu.php";
    http.on(saleSlug, uri -> BazosPages.html(uri, rental));
    assertThat(SaleOffer.isNotASale(fetch(saleSlug, "900000025", PropertyType.FLAT))).isTrue();
  }

  @Test
  void aPrivateFlat() {
    ListingDetail d = active(FLAT_URL, "900000025", PropertyType.FLAT);
    ListingSummary s = d.fields();
    assertThat(s.externalId()).isEqualTo("900000025");
    assertThat(s.url()).isEqualTo(FLAT_STORED);
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodám byt 3+1 v Třinci, testovací inzerát.");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("68");
    assertThat(s.price()).isEqualTo(Price.of(4_020_000));
    assertThat(s.locality())
        .isEqualTo(new Locality("Frýdek - Místek", null, "Frýdek-Místek", "MSK", "73961"));
    assertThat(s.location().lat()).isCloseTo(49.683, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(18.653, within(1e-6));
    assertThat(s.expiresAt()).isEqualTo(Instant.parse("2027-02-05T05:11:45Z"));
    assertThat(s.sourceCreatedAt()).isNull();
    // "Přímý majitel." in the description
    assertThat(s.sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(s.agencyName()).isNull();
    assertThat(s.agencyRef()).isNull();
    assertThat(s.sellerGroupHash()).isEqualTo(TestCrawlContext.of(http).pseudonymize("98000017"));
    assertThat(d.descriptionText())
        .startsWith("Prodám byt 3+1 v předposledním 7. patře o velikosti 68m2")
        .contains("Přímý majitel.");
    assertThat(d.floorNp()).isNull();
    assertThat(d.floorsTotal()).isNull();
    // fetched under a slug here; a stored x.php URL would give null (nothing to fix)
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_STORED);
    JsonNode p = payload(d);
    assertThat(p.get("lastModified").asString()).isEqualTo("2026-12-07T05:15:07Z");
    assertThat(p.get("unavailableAfter").asString()).isEqualTo("2027-02-05T05:11:45Z");
    assertThat(p.get("top").asBoolean()).isTrue();
    assertThat(p.get("topInfo").asString()).isEqualTo("TOP 3x Platí do 25.12. 2026");
    assertThat(p.get("dateShown").asString()).isEqualTo("2026-12-09");
    assertThat(p.get("views").asInt()).isPositive();
    assertThat(p.get("postcode").asString()).isEqualTo("73961");
    assertThat(p.get("category").asString()).isEqualTo("FLAT");
    assertThat(d.payloadJson()).doesNotContain("Prodejce", "99000017", "98000017");
    assertThat(http.requested()).containsExactly(URI.create(FLAT_URL));
  }

  @Test
  void aWrongSlugIs404ButStillTheAdWithItsCanonicalUrl() {
    ListingDetail d = active(WRONG_SLUG_URL, "900000025", PropertyType.FLAT);
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_STORED);
    assertThat(d.fields().url()).isEqualTo(FLAT_STORED);
    assertThat(d.fields().price()).isEqualTo(Price.of(4_020_000));
    assertThat(payload(d).get("httpStatus").asInt()).isEqualTo(404);
    assertThat(http.requested()).containsExactly(URI.create(WRONG_SLUG_URL));
  }

  @Test
  void aHouseWithLandAndAPrivateSeller() {
    // the ref's type is unknown (watchlist): the breadcrumb says "Domy"
    ListingDetail d = active(HOUSE_URL, "900000014", PropertyType.UNKNOWN);
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
    assertThat(s.disposition()).isEqualTo("5+1");
    assertThat(s.landAreaM2()).isEqualByComparingTo("1920");
    assertThat(s.usableAreaM2()).isNull();
    assertThat(s.sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(s.locality().postcode()).isEqualTo("73911");
    assertThat(s.location().lat()).isCloseTo(49.593, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(18.363, within(1e-6));
    assertThat(s.expiresAt()).isEqualTo(Instant.parse("2027-01-13T08:27:23Z"));
    assertThat(d.descriptionText()).contains("RK nevolat!!!").contains("\n");
    assertThat(payload(d).get("lastModified").asString()).isEqualTo("2026-11-20T16:21:25Z");
  }

  @Test
  void anAgencyFlatPastItsExpiryIsStillActive() {
    ListingDetail d = active(EXPIRED_URL, "900000001", PropertyType.FLAT);
    ListingSummary s = d.fields();
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(s.agencyRef()).isEqualTo("TST-0001");
    assertThat(s.expiresAt()).isEqualTo(Instant.parse("2026-12-09T00:51:42Z"));
    assertThat(s.locality())
        .isEqualTo(new Locality("Ostrava", "Ostrava", "Ostrava-město", "MSK", "70200"));
    assertThat(s.location().lat()).isCloseTo(49.853, within(1e-6));
    assertThat(s.disposition()).isEqualTo("2+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("63");
  }

  @Test
  void theDetailRepeatsTheCardsValues() {
    // a crawl after the detail must not flip values back and forth
    ListingSummary card =
        BazosListPage.parse(
                FixtureLoader.text("bazos", "list_byt_o0.html"),
                URI.create(BazosPages.FLATS),
                PropertyType.FLAT,
                cz.propertytracker.geo.PostcodeRegistry.shared(),
                TestCrawlContext.of(http)::pseudonymize)
            .cards()
            .stream()
            .filter(c -> c.id().equals("900000025"))
            .findFirst()
            .orElseThrow()
            .summary();
    ListingSummary detail = active(FLAT_URL, "900000025", PropertyType.FLAT).fields();
    assertThat(detail.url()).isEqualTo(card.url());
    assertThat(detail.title()).isEqualTo(card.title());
    assertThat(detail.disposition()).isEqualTo(card.disposition());
    assertThat(detail.usableAreaM2()).isEqualTo(card.usableAreaM2());
    assertThat(detail.locality()).isEqualTo(card.locality());
    assertThat(detail.price()).isEqualTo(card.price());
    assertThat(detail.sellerGroupHash()).isEqualTo(card.sellerGroupHash());
  }

  @Test
  void a410IsGone() {
    assertThat(fetch(GONE_URL, "99999999", PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
  }

  @Test
  void aRedirectToACategoryPageIsGoneAndNotFollowed() {
    assertThat(fetch(OLD_URL, "200000000", PropertyType.HOUSE))
        .isEqualTo(new DetailResult.NotFound(301, RemovalEvidence.BAZOS_REDIRECT_GONE));
    assertThat(http.requested()).containsExactly(URI.create(OLD_URL));
    assertThat(FixtureLoader.load("bazos", "detail_301").header("Location"))
        .contains("https://reality.bazos.cz/inzeraty/x/");
  }

  @Test
  void aRedirectToTheSameAdIsFollowedOnce() {
    String moved = BASE + "/inzerat/900000025/stary-slug.php";
    http.on(moved, uri -> redirect(uri, FLAT_URL));
    ListingDetail d = active(moved, "900000025", PropertyType.FLAT);
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_STORED);
    assertThat(http.requested()).containsExactly(URI.create(moved), URI.create(FLAT_URL));
  }

  @Test
  void aRedirectElsewhereIsAnError() {
    String odd = BASE + "/inzerat/900000025/jinam.php";
    http.on(odd, uri -> redirect(uri, BASE + "/inzerat/111/jiny.php"));
    DetailResult r = fetch(odd, "900000025", PropertyType.FLAT);
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).httpStatus()).isEqualTo(301);
  }

  @Test
  void a404WithoutTheAdIsGone() {
    String missing = BASE + "/inzerat/123456789/nic.php";
    assertThat(fetch(missing, "123456789", PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
  }

  @Test
  void aPageWithoutTheAdOrAnotherAdIsAnError() {
    String list = BASE + "/inzerat/123456789/seznam.php";
    http.on(list, uri -> BazosPages.html(uri, FixtureLoader.text("bazos", "list_byt_o0.html")));
    DetailResult notAnAd = fetch(list, "123456789", PropertyType.FLAT);
    assertThat(notAnAd).isInstanceOf(DetailResult.Error.class);

    String other = BASE + "/inzerat/123456789/jiny.php";
    http.on(other, "bazos", "detail_900000025.html");
    DetailResult wrongAd = fetch(other, "123456789", PropertyType.FLAT);
    assertThat(wrongAd).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) wrongAd).message()).contains("900000025");
  }

  @Test
  void aRefWithoutAUsableUrlIsFetchedById() {
    String byId = BASE + "/inzerat/900000025/";
    http.on(byId, "bazos", "detail_900000025_wrongslug.html");
    // a URL of another ad, or of another site: fetched by the ref's ID
    ListingDetail d = active(BASE + "/inzerat/111/jiny.php", "900000025", PropertyType.FLAT);
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_STORED);
    assertThat(http.requested()).containsExactly(URI.create(byId));
    assertThat(fetch("https://example.com/x", "abc", PropertyType.FLAT))
        .isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void unavailableAfterVariants() {
    assertThat(
            BazosDetailPage.unavailableAfter(
                withRobots("noindex, unavailable_after: Fri, 05 Feb 2027 05:11:45 GMT")))
        .isEqualTo(Instant.parse("2027-02-05T05:11:45Z"));
    assertThat(
            BazosDetailPage.unavailableAfter(
                withRobots("unavailable_after: 2027-02-05T05:11:45+00:00")))
        .isEqualTo(Instant.parse("2027-02-05T05:11:45Z"));
    assertThat(BazosDetailPage.unavailableAfter(withRobots("noarchive"))).isNull();
    assertThat(BazosDetailPage.unavailableAfter(withRobots("unavailable_after: soon"))).isNull();
  }

  private static HttpResponse withRobots(String value) {
    URI u = URI.create(FLAT_URL);
    return new HttpResponse(
        200, u, u, List.of(), Map.of("X-Robots-Tag", List.of(value)), new byte[0]);
  }

  private static HttpResponse redirect(URI from, String to) {
    return new HttpResponse(
        301, from, from, List.of(), Map.of("Location", List.of(to)), new byte[0]);
  }
}
