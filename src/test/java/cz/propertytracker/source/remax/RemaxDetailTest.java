package cz.propertytracker.source.remax;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Detail pages on the 0F fixtures; expected values from fixtures/remax/MANIFEST.md. */
class RemaxDetailTest {

  static final String BASE = "https://www.remax-czech.cz";
  static final String ACTIVE_URL =
      BASE + "/reality/detail/900124/prodej-bytu-4-1-v-druzstevnim-vlastnictvi-81-m2-bruntal";
  static final String RESERVED_URL =
      BASE + "/reality/detail/900112/prodej-bytu-3-kk-v-osobnim-vlastnictvi-67-m2-havirov";
  static final String SOLD_URL =
      BASE + "/reality/detail/900103/prodej-bytu-3-1-v-druzstevnim-vlastnictvi-73-m2-havirov";
  static final String DROPPED_URL = BASE + "/reality/detail/900063/prodej-domu-brno";
  static final String GAP_URL = BASE + "/reality/detail/900109/";

  static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
  static final Pattern PHONE =
      Pattern.compile("(?:\\+|00)42[01]|(?<![\\d.])[2-9]\\d{2}[ ]?\\d{3}[ ]?\\d{3}(?![\\d])");

  final RemaxAdapter adapter = new RemaxAdapter(URI.create(BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(ACTIVE_URL, "remax", "detail-active-900124.html")
          .on(RESERVED_URL, "remax", "detail-reserved-900112.html")
          .on(SOLD_URL, "remax", "detail-sold-900103.html")
          .on(DROPPED_URL, "remax", "detail-dropped-900063.html")
          .on(GAP_URL, "remax", "detail-gap-900109.html");

  DetailResult fetch(String url) {
    String id = RemaxFields.idFromDetailPath(URI.create(url).getPath());
    return adapter.fetchDetail(
        new ListingRef(7, id, url, PropertyType.FLAT), TestCrawlContext.of(http));
  }

  ListingDetail active(String url) {
    DetailResult r = fetch(url);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  static JsonNode payload(ListingDetail d) {
    return JsonMapper.shared().readTree(d.payloadJson());
  }

  static ListingSummary card(String page, String id) {
    return RemaxListPageTest.card(page, id);
  }

  @Test
  void activeFlatWithFloorAndFloorsTotal() {
    ListingDetail d = active(ACTIVE_URL);
    ListingSummary s = d.fields();
    assertThat(s.externalId()).isEqualTo("900124");
    assertThat(s.url()).isEqualTo(ACTIVE_URL);
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodej bytu 4+1 v družstevním vlastnictví 81 m², Bruntál");
    assertThat(s.disposition()).isEqualTo("4+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("81");
    assertThat(s.locality())
        .isEqualTo(new Locality("ulice Testovací, Bruntál", "Bruntál", "Bruntál", "MSK", null));
    assertThat(s.location()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(3_580_000));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.agencyName()).isEqualTo("Realitka Alfa s.r.o.");
    assertThat(s.agencyRef()).isEqualTo("923-NP00023");
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    // "Číslo podlaží: 4", "Počet podlaží v objektu: 8" (RE/MAX counts like NP: ground floor = 1)
    assertThat(d.floorNp()).isEqualTo(4);
    assertThat(d.floorsTotal()).isEqualTo(8);
    assertThat(d.undergroundFloors()).isNull();
    assertThat(d.canonicalUrl()).isNull();
    assertThat(d.descriptionText())
        .startsWith("Prodej bytu 4+1 v Bruntále\n\nHledáte klidné")
        .contains("\nK bytu náleží sklep.\n")
        .endsWith("na základě jím zvolených kritérií.");

    JsonNode p = payload(d);
    assertThat(p.get("params").get("Číslo podlaží").asString()).isEqualTo("4");
    assertThat(p.get("params").get("Počet podlaží v objektu").asString()).isEqualTo("8");
    assertThat(p.get("params").get("Vlastnictví").asString()).isEqualTo("Družstevní");
    assertThat(p.get("params").get("Druh objektu").asString()).isEqualTo("Panelová");
    assertThat(p.get("params").get("Stav objektu").asString()).isEqualTo("Velmi dobrý");
    assertThat(p.get("params").get("Energetická náročnost budovy").asString()).isEqualTo("C");
    assertThat(p.get("priceText").asString()).isEqualTo("3 580 000 Kč ( za nemovitost)");
    assertThat(p.get("priceNote").asString()).isEqualTo("Včetně provize RK a právního servisu.");
    assertThat(p.get("tags").get(0).asString()).isEqualTo("Exkluzivně");
    assertThat(p.get("sold").asBoolean()).isFalse();
    assertThat(p.get("reserved").asBoolean()).isFalse();
    assertThat(p.get("mapAddress").asString()).isEqualTo("Testovací, Bruntál, okres Bruntál");
  }

  @Test
  void reservedFromItsOwnBadgeNotFooledByRelatedSoldCards() {
    // the related-listing cards further down show "Prodáno" for other listings
    String html = FixtureLoader.text("remax", "detail-reserved-900112.html");
    assertThat(html.indexOf("tags__item--sold"))
        .isGreaterThan(html.indexOf("tags__item--reserved"));

    ListingDetail d = active(RESERVED_URL);
    assertThat(d.fields().state()).isEqualTo(ListingState.RESERVED);
    assertThat(d.fields().price()).isEqualTo(Price.of(4_420_000));
    assertThat(d.fields().agencyRef()).isEqualTo("994-NP00094");
    assertThat(d.fields().locality())
        .isEqualTo(
            new Locality(
                "ulice Vzorová, Havířov – část obce Podlesí", "Havířov", "Karviná", "MSK", null));
    // "Byt se nachází ve 3. podlaží": Číslo podlaží 3; the building's floor count is missing
    assertThat(d.descriptionText()).contains("ve 3. podlaží");
    assertThat(d.floorNp()).isEqualTo(3);
    assertThat(d.floorsTotal()).isNull();
    assertThat(payload(d).get("reserved").asBoolean()).isTrue();
    assertThat(payload(d).get("sold").asBoolean()).isFalse();
    assertThat(payload(d).get("tags").toString()).contains("Rezervace").doesNotContain("Prodáno");
  }

  /** R1: with its own badge block missing, a related card's "Prodáno" made the listing sold. */
  @Test
  void withoutItsOwnBadgeBlockARelatedSoldCardDoesNotCount() {
    String html =
        FixtureLoader.text("remax", "detail-active-900124.html")
            .replace("<div class=\"tags mb-4\">", "<div class=\"tags-moved\">")
            .replace(
                "</body>",
                "<div class=\"tags mb-4\"><span class=\"tags__item tags__item--sold\">"
                    + "Prodáno</span></div></body>");
    http.on(ACTIVE_URL, uri -> ok(uri, html));
    ListingDetail d = active(ACTIVE_URL);
    assertThat(d.fields().state()).isEqualTo(ListingState.ACTIVE);
    assertThat(payload(d).get("sold").asBoolean()).isFalse();
  }

  /** R1: a watched URL without its slug does not tell the offer; the page does. */
  @Test
  void aRentalPageIsNotASale() {
    String html =
        FixtureLoader.text("remax", "detail-active-900124.html")
            .replace("Prodej bytu", "Pronájem bytu")
            .replace("/reality/byty/prodej/", "/reality/byty/pronajem/");
    http.on(ACTIVE_URL, uri -> ok(uri, html));
    DetailResult r = fetch(ACTIVE_URL);
    assertThat(SaleOffer.isNotASale(r)).isTrue();
    assertThat(((DetailResult.Error) r).message()).contains("Pronájem bytu");

    String breadcrumbOnly =
        FixtureLoader.text("remax", "detail-active-900124.html")
            .replace("/reality/byty/prodej/", "/reality/byty/pronajem/");
    http.on(ACTIVE_URL, uri -> ok(uri, breadcrumbOnly));
    assertThat(SaleOffer.isNotASale(fetch(ACTIVE_URL))).isTrue();
  }

  @Test
  void soldDetailIsSoldWithTheBadgeAsEvidence() {
    DetailResult r = fetch(SOLD_URL);
    assertThat(r).isInstanceOf(DetailResult.Sold.class);
    DetailResult.Sold sold = (DetailResult.Sold) r;
    assertThat(sold.evidence()).isEqualTo(RemovalEvidence.REMAX_SOLD_BADGE);
    ListingDetail d = sold.detail();
    assertThat(d).isNotNull();
    assertThat(d.fields().state()).isEqualTo(ListingState.SOLD);
    // "Prodáno" instead of a price: not observed, the last asking price stays
    assertThat(d.fields().price()).isNull();
    assertThat(d.fields().agencyRef()).isEqualTo("993-NP00093");
    assertThat(d.fields().disposition()).isEqualTo("3+1");
    assertThat(d.descriptionText()).contains("v 7. podlaží");
    assertThat(d.floorNp()).isEqualTo(7);
    assertThat(d.floorsTotal()).isNull();
    assertThat(payload(d).get("sold").asBoolean()).isTrue();
    assertThat(payload(d).get("priceText").asString()).isEqualTo("Prodáno");
  }

  @Test
  void goneIsNotFound410() {
    assertThat(fetch(DROPPED_URL))
        .isEqualTo(new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
  }

  @Test
  void anUnknownIdIsNotFound404() {
    assertThat(fetch(GAP_URL)).isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
  }

  /** Re-review (FIX-D): any 404 was NotFound, so a proxy's or a CDN's 404 removed a listing. */
  @Test
  void a404WithoutTheRemaxNotFoundPageIsAnError() {
    http.on(
        ACTIVE_URL,
        uri ->
            new HttpResponse(
                404,
                uri,
                uri,
                List.of(),
                Map.of("Content-Type", List.of("text/html")),
                "<html><head><title>404 Not Found</title></head><body><h1>Not Found</h1></body></html>"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    DetailResult r = fetch(ACTIVE_URL);
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).httpStatus()).isEqualTo(404);
    assertThat(((DetailResult.Error) r).message()).contains("without the RE/MAX not-found page");

    http.on(ACTIVE_URL, uri -> new HttpResponse(404, uri, uri, List.of(), Map.of(), new byte[0]));
    assertThat(fetch(ACTIVE_URL)).isInstanceOf(DetailResult.Error.class);

    assertThat(
            RemaxDetailPage.isNotFoundPage(FixtureLoader.text("remax", "detail-gap-900109.html")))
        .isTrue();
    assertThat(
            RemaxDetailPage.isNotFoundPage(
                FixtureLoader.text("remax", "detail-active-900124.html")))
        .isFalse();
  }

  /**
   * Re-review (FIX-D): a stored URL whose slug the redactor replaced by "x" is not the listing's
   * slug; the detail is fetched without a slug (the site redirects to its own), so a 404 for the
   * made-up slug cannot remove the listing.
   */
  @Test
  void aRedactedSlugIsFetchedWithoutASlug() {
    String redacted = BASE + "/reality/detail/900124/x";
    String slugLess = BASE + "/reality/detail/900124/";
    http.on(redacted, "remax", "detail-gap-900109.html");
    http.on(slugLess, uri -> redirect(uri, 301, ACTIVE_URL));

    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "900124", redacted, PropertyType.FLAT), TestCrawlContext.of(http));

    assertThat(r).isInstanceOf(DetailResult.Active.class);
    assertThat(http.requested()).containsExactly(URI.create(slugLess), URI.create(ACTIVE_URL));
  }

  /**
   * Re-review (FIX-D): the URL slug never decides the offer. A sale reached through a slug with
   * "pronajem" is a sale, and a breadcrumb with the listing's own slug ("…-moznost-pronajmu") is no
   * rental breadcrumb.
   */
  @Test
  void aSaleUnderARentalSlugIsActive() {
    String rentalSlug = BASE + "/reality/detail/900124/pronajem-bytu-4-1-bruntal";
    http.on(rentalSlug, "remax", "detail-active-900124.html");
    assertThat(fetch(rentalSlug)).isInstanceOf(DetailResult.Active.class);

    String ownCrumb =
        FixtureLoader.text("remax", "detail-active-900124.html")
            .replace(
                "<a href=\"/reality/byty/prodej/moravskoslezky-kraj/bruntal/\" itemprop=\"item\">",
                "<a href=\"/reality/detail/900124/prodej-bytu-4-1-bruntal-moznost-pronajmu\""
                    + " itemprop=\"item\">");
    assertThat(ownCrumb).contains("moznost-pronajmu");
    http.on(ACTIVE_URL, uri -> ok(uri, ownCrumb));
    assertThat(fetch(ACTIVE_URL)).isInstanceOf(DetailResult.Active.class);
  }

  @Test
  void theCardAndTheDetailAgree() {
    List<String[]> pairs =
        List.of(
            new String[] {"msk-flats-p1.html", "900124", ACTIVE_URL},
            new String[] {"msk-flats-p5.html", "900112", RESERVED_URL},
            new String[] {"msk-flats-p5.html", "900103", SOLD_URL});
    for (String[] pair : pairs) {
      ListingSummary c = card(pair[0], pair[1]);
      DetailResult r = fetch(pair[2]);
      ListingSummary d =
          r instanceof DetailResult.Sold s
              ? s.detail().fields()
              : ((DetailResult.Active) r).detail().fields();
      assertThat(d.url()).as(pair[1]).isEqualTo(c.url());
      assertThat(d.type()).as(pair[1]).isEqualTo(c.type());
      assertThat(d.title()).as(pair[1]).isEqualTo(c.title());
      assertThat(d.disposition()).as(pair[1]).isEqualTo(c.disposition());
      assertThat(d.usableAreaM2()).as(pair[1]).isEqualTo(c.usableAreaM2());
      assertThat(d.locality()).as(pair[1]).isEqualTo(c.locality());
      assertThat(d.price()).as(pair[1]).isEqualTo(c.price());
      assertThat(d.agencyRef()).as(pair[1]).isEqualTo(c.agencyRef());
      assertThat(d.sellerKind()).as(pair[1]).isEqualTo(c.sellerKind());
    }
  }

  @Test
  void aWrongSlugIsRedirectedToTheCanonicalUrl() {
    String old = BASE + "/reality/detail/900124/prodej-bytu-stary-titulek";
    http.on(old, uri -> redirect(uri, 301, ACTIVE_URL.substring(BASE.length())));

    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "900124", old, PropertyType.FLAT), TestCrawlContext.of(http));

    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    assertThat(d.canonicalUrl()).isEqualTo(ACTIVE_URL);
    assertThat(d.fields().url()).isEqualTo(ACTIVE_URL);
    assertThat(http.requested()).containsExactly(URI.create(old), URI.create(ACTIVE_URL));
  }

  @Test
  void aSlugLessWatchlistUrlIsRedirectedAndGetsTheCanonicalUrl() {
    String slugLess = BASE + "/reality/detail/900124/";
    http.on(slugLess, uri -> redirect(uri, 301, ACTIVE_URL));

    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "900124", slugLess, PropertyType.UNKNOWN), TestCrawlContext.of(http));

    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    assertThat(d.canonicalUrl()).isEqualTo(ACTIVE_URL);
    // the type comes from the page (breadcrumbs), not from the UNKNOWN ref
    assertThat(d.fields().type()).isEqualTo(PropertyType.FLAT);
    assertThat(d.floorNp()).isEqualTo(4);
  }

  @Test
  void aRefThatIsNoRemaxListingIsAnErrorWithoutARequest() {
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "abc", "https://example.com/x", PropertyType.FLAT),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(http.requested()).isEmpty();
  }

  @Test
  void thePageOfAnotherListingIsAnError() {
    // the ref's URL names another ID, so the adapter fetches /reality/detail/999999/
    http.on(BASE + "/reality/detail/999999/", "remax", "detail-active-900124.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "999999", ACTIVE_URL, PropertyType.FLAT), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).message()).contains("900124");
  }

  @Test
  void anUnexpectedPageIsAnError() {
    String url = BASE + "/reality/detail/900109/stary-titulek";
    http.on(url, uri -> ok(uri, FixtureLoader.text("remax", "detail-gap-900109.html")));
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "900109", url, PropertyType.FLAT), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void detailsAreFetchedFromTheBaseUrl() {
    RemaxAdapter local = new RemaxAdapter(URI.create("http://localhost:8089"));
    FakeHttpSession localHttp =
        new FakeHttpSession()
            .on(
                "http://localhost:8089" + ACTIVE_URL.substring(BASE.length()),
                "remax",
                "detail-active-900124.html");
    DetailResult r =
        local.fetchDetail(
            new ListingRef(7, "900124", ACTIVE_URL, PropertyType.FLAT),
            TestCrawlContext.of(localHttp));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    // the stored URL stays the public one
    assertThat(((DetailResult.Active) r).detail().canonicalUrl()).isNull();
    assertThat(((DetailResult.Active) r).detail().fields().url()).isEqualTo(ACTIVE_URL);
  }

  @ParameterizedTest
  @ValueSource(strings = {ACTIVE_URL, RESERVED_URL, SOLD_URL})
  void thePayloadHoldsNoPersonalData(String url) {
    DetailResult r = fetch(url);
    ListingDetail d =
        r instanceof DetailResult.Sold s ? s.detail() : ((DetailResult.Active) r).detail();
    String json = d.payloadJson();
    assertThat(payload(d).isObject()).isTrue();
    assertThat(EMAIL.matcher(json).find()).as("e-mail in %s", json).isFalse();
    assertThat(PHONE.matcher(json).find()).as("phone in %s", json).isFalse();
    assertThat(json)
        .doesNotContain(
            "Makléř", "Anonym", "anonym", "makl", "tel:", "mailto", "/x.jpg", "mlsf.remax", "http");
    assertThat(json.length()).isLessThan(ListingDetail.MAX_PAYLOAD_BYTES);
    assertThat(JsonMapper.shared().readTree(PiiRedactor.redactJsonObject(json)))
        .isEqualTo(payload(d));
    // the office is kept only as the agency name, never a person
    assertThat(d.fields().agencyName()).isIn("Realitka Alfa s.r.o.", "Realitka Beta s.r.o.");
    assertThat(d.fields().toString()).doesNotContain("Anonym");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"4|4", "-1|-1", "8 podlaží|8", "přízemí|", "''|"})
  void floorValues(String raw, Integer value) {
    assertThat(RemaxFields.integer(raw)).isEqualTo(value);
  }

  static HttpResponse redirect(URI uri, int status, String location) {
    return new HttpResponse(
        status, uri, uri, List.of(), Map.of("Location", List.of(location)), new byte[0]);
  }

  static HttpResponse ok(URI uri, String body) {
    return RemaxCrawlTest.html(uri, body);
  }
}
