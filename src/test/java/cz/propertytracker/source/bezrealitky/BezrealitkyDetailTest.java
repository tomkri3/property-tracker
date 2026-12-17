package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Detail pages on the 0F fixtures; expected values from fixtures/bezrealitky/MANIFEST.md. */
class BezrealitkyDetailTest {

  static final String BASE = "https://www.bezrealitky.cz";
  static final String OSTRAVA_URL =
      BASE + "/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu-testovaci-ostrava";
  static final String OSTRAVA_BARE = BASE + "/nemovitosti-byty-domy/9000033";
  static final String PRAHA_URL =
      BASE + "/nemovitosti-byty-domy/9000036-nabidka-prodej-bytu-pokusna-praha";
  static final String GONE_URL = BASE + "/nemovitosti-byty-domy/9000003";

  static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
  static final Pattern PHONE =
      Pattern.compile("(?:\\+|00)42[01]|(?<![\\d.])[2-9]\\d{2}[ ]?\\d{3}[ ]?\\d{3}(?![\\d])");
  static final Pattern HEX_ID = Pattern.compile("[0-9a-f]{12,}");
  static final Pattern PERSONAL_FIELD =
      Pattern.compile(
          "(?i)owner(?!ship)|^user|contact|phone|e-?mail|message|conversation|seller|name");

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create(BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(OSTRAVA_URL, "bezrealitky", "detail_9000033.html")
          .on(OSTRAVA_BARE, "bezrealitky", "detail_9000033_noslug")
          .on(PRAHA_URL, "bezrealitky", "detail_9000036.html")
          .on(GONE_URL, "bezrealitky", "detail_9000003.html");

  DetailResult fetch(String id, String url, PropertyType type) {
    return adapter.fetchDetail(new ListingRef(7, id, url, type), TestCrawlContext.of(http));
  }

  ListingDetail active(String id, String url, PropertyType type) {
    DetailResult r = fetch(id, url, type);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  static JsonNode payload(ListingDetail d) {
    return JsonMapper.shared().readTree(d.payloadJson());
  }

  static HttpResponse page(URI uri, int status, String body) {
    return new HttpResponse(
        status,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=utf-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  /** R1: a bare-ID watched URL does not tell the offer; the advert does. */
  @Test
  void aRentalAdvertIsNotASale() {
    String rental =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("\"offerType\":\"PRODEJ\"", "\"offerType\":\"PRONAJEM\"");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, rental));
    DetailResult r = fetch("9000033", OSTRAVA_URL, PropertyType.FLAT);
    assertThat(SaleOffer.isNotASale(r)).isTrue();
    assertThat(((DetailResult.Error) r).message()).contains("PRONAJEM");
  }

  @Test
  void anOstravaFlat() {
    ListingDetail d = active("9000033", OSTRAVA_URL, PropertyType.FLAT);
    ListingSummary s = d.fields();
    assertThat(s.externalId()).isEqualTo("9000033");
    assertThat(s.url()).isEqualTo(OSTRAVA_URL);
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodej bytu 3+1 70 m²");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("70");
    assertThat(s.price()).isEqualTo(Price.of(4_520_000));
    assertThat(s.location().lat()).isCloseTo(49.813, within(1e-7));
    assertThat(s.location().lon()).isCloseTo(18.233, within(1e-7));
    assertThat(s.locality())
        .isEqualTo(
            new Locality(
                "Testovací, Ostrava - Zábřeh nad Odrou, Moravskoslezský kraj",
                "Ostrava",
                "Ostrava-město",
                "MSK",
                "70030"));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(s.agencyName()).isNull();
    // datePosted (2026-11-08) is a re-publish time, not the creation time
    assertThat(s.sourceCreatedAt()).isNull();
    assertThat(d.canonicalUrl()).isNull();
    assertThat(d.descriptionText())
        .startsWith("Prodej bytu 3+1 o výměře 70 m² v 6. patře")
        .contains("K bytu patří sklep a balkon.");
  }

  /**
   * The floor convention: {@code etage} counts NP (ground floor = 1). The site renders it as "N.
   * podlaží z M"; advert 9000036 has etage 2 and totalFloors 4. Advert 9000033 (etage 6 of 8) says
   * "v 6. patře".
   */
  @Test
  void etageIsTheNpFloorAndTotalFloorsCountsPodlazi() {
    String praha = FixtureLoader.text("bezrealitky", "detail_9000036.html");
    assertThat(praha)
        .contains("v 1. patře (2. podlaží) čtyřpodlažního", "\"etage\":2,\"totalFloors\":4");
    ListingDetail p = active("9000036", PRAHA_URL, PropertyType.FLAT);
    assertThat(p.floorNp()).isEqualTo(2);
    assertThat(p.floorsTotal()).isEqualTo(4);
    assertThat(p.undergroundFloors()).isNull();

    assertThat(FixtureLoader.text("bezrealitky", "detail_9000033.html"))
        .contains("\"etage\":6,\"totalFloors\":8");
    ListingDetail o = active("9000033", OSTRAVA_URL, PropertyType.FLAT);
    assertThat(o.floorNp()).isEqualTo(6);
    assertThat(o.floorsTotal()).isEqualTo(8);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {"1, 1", "2, 2", "8, 8", "0, null", "-1, null", "null, null", "250, null"})
  void floorNpFromEtage(Integer etage, Integer np) {
    assertThat(BezrealitkyFields.floorNp(etage)).isEqualTo(np);
  }

  @Test
  void aHouseHasNoFloorButItsFloorCount() {
    String house =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("\"estateType\":\"BYT\"", "\"estateType\":\"DUM\"");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, house));
    ListingDetail d = active("9000033", OSTRAVA_URL, PropertyType.UNKNOWN);
    assertThat(d.fields().type()).isEqualTo(PropertyType.HOUSE);
    assertThat(d.floorNp()).isNull();
    assertThat(d.floorsTotal()).isEqualTo(8);
    assertThat(d.fields().title()).isEqualTo("Prodej domu 70 m²");
  }

  @Test
  void aPragueFlatOutsideTheRegion() {
    ListingDetail d = active("9000036", PRAHA_URL, PropertyType.FLAT);
    ListingSummary s = d.fields();
    assertThat(s.disposition()).isEqualTo("2+kk");
    assertThat(s.price()).isEqualTo(Price.of(8_180_000));
    assertThat(s.locality())
        .isEqualTo(
            new Locality("Pokusná, Praha - Braník", "Praha", "Hlavní město Praha", null, "14700"));
    assertThat(s.location().lat()).isCloseTo(50.033, within(1e-7));
    // isDiscounted with originalPrice 8 470 000: never read, our own price history decides
    assertThat(payload(d).has("originalPrice")).isFalse();
    assertThat(payload(d).get("isDiscounted").asBoolean()).isTrue();
  }

  @Test
  void theCardAndTheDetailAgree() {
    ListingSummary card =
        BezrealitkyListPageTest.card(
            BezrealitkyListPageTest.flats("list_byt_msk_p1.html"), "9000033");
    ListingSummary detail = active("9000033", OSTRAVA_URL, PropertyType.FLAT).fields();
    assertThat(detail.url()).isEqualTo(card.url());
    assertThat(detail.title()).isEqualTo(card.title());
    assertThat(detail.disposition()).isEqualTo(card.disposition());
    assertThat(detail.usableAreaM2()).isEqualByComparingTo(card.usableAreaM2());
    assertThat(detail.locality().text()).isEqualTo(card.locality().text());
    assertThat(detail.locality().city()).isEqualTo(card.locality().city());
    assertThat(detail.locality().district()).isEqualTo(card.locality().district());
    assertThat(detail.locality().region()).isEqualTo(card.locality().region());
    assertThat(detail.location()).isEqualTo(card.location());
    assertThat(detail.price()).isEqualTo(card.price());
    assertThat(detail.state()).isEqualTo(card.state());
    assertThat(detail.sellerKind()).isEqualTo(card.sellerKind());
  }

  @Test
  void theDetailNamesTheOkresWhereTheListCannot() {
    // a flat in Frenštát pod Radhoštěm: the list gives no district, the region tree does
    String moved =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("okres Ostrava-město", "okres Nový Jičín")
            .replace(
                "Testovací, Ostrava - Zábřeh nad Odrou",
                "Pokusná, Frenštát pod Radhoštěm - Frenštát pod Radhoštěm");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, moved));
    Locality l = active("9000033", OSTRAVA_URL, PropertyType.FLAT).fields().locality();
    assertThat(l.city()).isEqualTo("Frenštát pod Radhoštěm");
    assertThat(l.district()).isEqualTo("Nový Jičín");
    assertThat(l.region()).isEqualTo("MSK");
  }

  @Test
  void reserved() {
    String reserved =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("\"reserved\":false", "\"reserved\":true");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, reserved));
    ListingDetail d = active("9000033", OSTRAVA_URL, PropertyType.FLAT);
    assertThat(d.fields().state()).isEqualTo(ListingState.RESERVED);
    assertThat(payload(d).get("reserved").asBoolean()).isTrue();
  }

  @Test
  void aRemovedAdvertIsNotFound() {
    assertThat(fetch("9000003", GONE_URL, PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
    assertThat(http.requested()).containsExactly(URI.create(GONE_URL));
  }

  @Test
  void a404WithoutTheErrorPageIsAnError() {
    // e.g. a CDN or proxy page: not proof that the advert is gone
    String url = BASE + "/nemovitosti-byty-domy/9000004";
    http.on(url, uri -> page(uri, 404, "<html><body>Not Found</body></html>"));
    DetailResult r = fetch("9000004", url, PropertyType.FLAT);
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).httpStatus()).isEqualTo(404);
  }

  @Test
  void goneIsNotFound410() {
    String url = BASE + "/nemovitosti-byty-domy/9000005";
    http.on(url, uri -> new HttpResponse(410, uri, uri, List.of(), Map.of(), new byte[0]));
    assertThat(fetch("9000005", url, PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
  }

  @Test
  void theBareIdRedirectIsFollowedToTheSlugUrl() {
    HttpResponse recorded = FixtureLoader.load("bezrealitky", "detail_9000033_noslug");
    assertThat(recorded.status()).isEqualTo(308);

    ListingDetail d = active("9000033", OSTRAVA_BARE, PropertyType.UNKNOWN);

    assertThat(http.requested()).containsExactly(URI.create(OSTRAVA_BARE), URI.create(OSTRAVA_URL));
    assertThat(d.canonicalUrl()).isEqualTo(OSTRAVA_URL);
    assertThat(d.fields().url()).isEqualTo(OSTRAVA_URL);
    assertThat(d.fields().type()).isEqualTo(PropertyType.FLAT);
  }

  @Test
  void aRefWithoutABezrealitkyUrlIsFetchedByItsId() {
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "9000033", "https://example.test/watched", PropertyType.UNKNOWN),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    assertThat(http.requested()).startsWith(URI.create(OSTRAVA_BARE));
    assertThat(((DetailResult.Active) r).detail().canonicalUrl()).isEqualTo(OSTRAVA_URL);
  }

  @Test
  void aRefWithoutANumericIdIsAnErrorWithoutRequests() {
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, "abc", "https://example.test/x", PropertyType.FLAT),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(http.requested()).isEmpty();
  }

  @Test
  void thePageOfAnotherAdvertIsAnError() {
    String url = BASE + "/nemovitosti-byty-domy/9000034-nabidka-prodej-bytu-x";
    http.on(url, "bezrealitky", "detail_9000033.html");
    assertThat(fetch("9000034", url, PropertyType.FLAT)).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void aListPageIsAnError() {
    String url = BASE + "/nemovitosti-byty-domy/9000035";
    http.on(url, "bezrealitky", "list_byt_msk_p1.html");
    assertThat(fetch("9000035", url, PropertyType.FLAT)).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void anInactiveAdvertIsARemoval() {
    String inactive =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace("\"active\":true", "\"active\":false");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, inactive));
    assertThat(fetch("9000033", OSTRAVA_URL, PropertyType.FLAT))
        .isEqualTo(new DetailResult.Inactive(null, RemovalEvidence.BEZREALITKY_INACTIVE));
  }

  @Test
  void detailsAreFetchedFromTheBaseUrl() {
    BezrealitkyAdapter local = new BezrealitkyAdapter(URI.create("http://localhost:8089"));
    FakeHttpSession localHttp =
        new FakeHttpSession()
            .on(
                "http://localhost:8089/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu-testovaci-ostrava",
                "bezrealitky",
                "detail_9000033.html");
    DetailResult r =
        local.fetchDetail(
            new ListingRef(7, "9000033", OSTRAVA_URL, PropertyType.FLAT),
            TestCrawlContext.of(localHttp));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    // the stored URL stays the public one
    assertThat(((DetailResult.Active) r).detail().canonicalUrl()).isNull();
    assertThat(((DetailResult.Active) r).detail().fields().url()).isEqualTo(OSTRAVA_URL);
  }

  @Test
  void thePayloadHoldsSelectedPropertyFields() {
    JsonNode p = payload(active("9000033", OSTRAVA_URL, PropertyType.FLAT));
    assertThat(p.get("importType").asString()).isEqualTo("UNDEFINED");
    assertThat(p.get("etage").asInt()).isEqualTo(6);
    assertThat(p.get("totalFloors").asInt()).isEqualTo(8);
    assertThat(p.get("construction").asString()).isEqualTo("PANEL");
    assertThat(p.get("ownership").asString()).isEqualTo("OSOBNI");
    assertThat(p.get("condition").asString()).isEqualTo("VERY_GOOD");
    assertThat(p.get("penb").asString()).isEqualTo("C");
    assertThat(p.get("lift").asBoolean()).isTrue();
    assertThat(p.get("datePosted").asString()).isEqualTo("2026-11-08T19:35:13Z");
    assertThat(p.get("zip").asString()).isEqualTo("700 30");
    assertThat(p.get("address").asString())
        .isEqualTo("Testovací, Ostrava - Zábřeh nad Odrou, Moravskoslezský kraj");
    assertThat(p.get("tags").valueStream().map(JsonNode::asString))
        .containsExactly("Výtah", "Parkování", "Balkón 2 m²", "Sklep 2 m²");
    assertThat(p.get("regionTree").valueStream().map(JsonNode::asString))
        .containsExactly(
            "Moravskoslezský kraj", "okres Ostrava-město", "Ostrava", "Ostrava-Zábřeh nad Odrou");
  }

  @ParameterizedTest
  @ValueSource(strings = {"9000033", "9000036"})
  void thePayloadHoldsNoPersonalData(String id) {
    ListingDetail d = active(id, id.equals("9000033") ? OSTRAVA_URL : PRAHA_URL, PropertyType.FLAT);
    String json = d.payloadJson();
    JsonNode p = payload(d);
    assertThat(p.isObject()).isTrue();
    assertThat(EMAIL.matcher(json).find()).as("e-mail in %s", json).isFalse();
    assertThat(PHONE.matcher(json).find()).as("phone in %s", json).isFalse();
    assertThat(HEX_ID.matcher(json).find()).as("hex ID or hash in %s", json).isFalse();
    // no owner, user, contact, phone or e-mail field ("ownership" is the legal form of ownership)
    assertThat(p.propertyNames())
        .noneMatch(name -> PERSONAL_FIELD.matcher(name).find())
        .contains("ownership");
    assertThat(json.toLowerCase(Locale.ROOT))
        .doesNotContain("contact", "phone", "mail", "tel:", "message", "conversation", "@");
    for (String field :
        List.of("id", "uri", "ruianId", "houseUnit", "houseNumber", "street", "description")) {
      assertThat(p.has(field)).as(field).isFalse();
    }
    assertThat(json.length()).isLessThan(ListingDetail.MAX_PAYLOAD_BYTES);
    // the central redactor finds nothing to change
    assertThat(JsonMapper.shared().readTree(PiiRedactor.redactJsonObject(json))).isEqualTo(p);
  }

  @Test
  void ownerAndContactFieldsNeverReachThePayload() {
    // a logged-in page could carry them; the payload is a whitelist, so they are dropped
    String withOwner =
        FixtureLoader.text("bezrealitky", "detail_9000033.html")
            .replace(
                "\"externalId\":null",
                "\"externalId\":null,\"owner\":{\"name\":\"Jan Novak\","
                    + "\"phone\":\"+420 603 123 456\",\"email\":\"jan@example.invalid\"},"
                    + "\"contactPhone\":\"603123456\",\"userId\":\"a1b2c3d4e5f6a7b8c9d0\"");
    assertThat(withOwner).contains("Jan Novak");
    http.on(OSTRAVA_URL, uri -> page(uri, 200, withOwner));
    String json = active("9000033", OSTRAVA_URL, PropertyType.FLAT).payloadJson();
    assertThat(json).doesNotContain("Novak", "603", "@", "a1b2c3d4", "owner\"", "contact", "user");
  }
}
