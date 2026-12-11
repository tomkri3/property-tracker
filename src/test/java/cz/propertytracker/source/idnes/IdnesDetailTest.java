package cz.propertytracker.source.idnes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.privacy.Pseudonymizer;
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
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Detail pages on the 0F fixtures; expected values from fixtures/idnes/MANIFEST.md. */
class IdnesDetailTest {

  static final String BASE = "https://reality.idnes.cz";
  static final String FLAT_URL = BASE + "/detail/prodej/byt/ukazka-01/6b183270aaaa000000000001/";
  static final String DISCOUNT_URL =
      BASE + "/detail/prodej/byt/ukazka-05/6ac4ab75aaaa000000000024/";
  static final String RESERVED_URL =
      BASE + "/detail/prodej/byt/ukazka-08/677be443aaaa000000000029/";
  static final String HOUSE_URL = BASE + "/detail/prodej/dum/ukazka-09/6b17c840aaaa000000000032/";
  static final String CHATA_URL = BASE + "/detail/prodej/dum/hlucin/6a4e387daaaa000000000038/";
  static final String INACTIVE_URL =
      BASE + "/detail/prodej/byt/ukazka-13/6a17f566aaaa000000000050/";

  static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
  static final Pattern PHONE =
      Pattern.compile("(?:\\+|00)42[01]|(?<![\\d.])[2-9]\\d{2}[ ]?\\d{3}[ ]?\\d{3}(?![\\d])");

  final IdnesAdapter adapter = new IdnesAdapter(URI.create(BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(FLAT_URL, "idnes", "detail_flat.html")
          .on(DISCOUNT_URL, "idnes", "detail_flat_discount.html")
          .on(RESERVED_URL, "idnes", "detail_flat_reserved.html")
          .on(HOUSE_URL, "idnes", "detail_house.html")
          .on(CHATA_URL, "idnes", "detail_house_onrequest.html")
          .on(INACTIVE_URL, "idnes", "detail_inactive.html");

  DetailResult fetch(String url, PropertyType type) {
    String id = IdnesFields.idFromDetailPath(URI.create(url).getPath());
    return adapter.fetchDetail(new ListingRef(7, id, url, type), TestCrawlContext.of(http));
  }

  ListingDetail active(String url, PropertyType type) {
    DetailResult r = fetch(url, type);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  static JsonNode payload(ListingDetail d) {
    return JsonMapper.shared().readTree(d.payloadJson());
  }

  @Test
  void flatFromDataLayerAndParameters() {
    ListingDetail d = active(FLAT_URL, PropertyType.FLAT);
    ListingSummary s = d.fields();
    assertThat(s.externalId()).isEqualTo("6b183270aaaa000000000001");
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.subtype()).isNull();
    assertThat(s.title()).isEqualTo("Prodej bytu 3+1 104 m²");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("104");
    assertThat(s.landAreaM2()).isNull();
    assertThat(s.location().lat()).isCloseTo(49.833, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(18.293, within(1e-6));
    assertThat(s.locality())
        .isEqualTo(new Locality("Smyšlená 14, Ostrava", "Ostrava", "Ostrava-město", "MSK", null));
    assertThat(s.price()).isEqualTo(Price.of(6_240_000));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.agencyName()).isEqualTo("Realitka Alfa s.r.o.");
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(s.agencyRef()).isEqualTo("TST-0001");
    assertThat(s.sellerGroupHash())
        .isEqualTo(
            new Pseudonymizer(TestCrawlContext.TEST_SALT).pseudonymize("acc000000000000000000010"));
    assertThat(s.sourceCreatedAt()).isEqualTo(IdnesFields.createdAt("6b183270aaaa000000000001"));
    // "4. patro (5. NP)" and "6 podlaží"
    assertThat(d.floorNp()).isEqualTo(5);
    assertThat(d.floorsTotal()).isEqualTo(6);
    assertThat(d.undergroundFloors()).isNull();
    assertThat(d.canonicalUrl()).isNull();
    assertThat(d.descriptionText())
        .startsWith("Prodej bytu 3+1 os.vl. Ostrava - Moravská Ostrava, ul. Smyšlená 14\n\n")
        .contains("Byt se nachází ve 4. patře cihlového domu")
        .contains("\n\nJednopodlažní byt je před rekonstrukcí")
        .doesNotContain("<br>", "‍", " ");
  }

  @Test
  void theCardAndTheDetailAgree() {
    ListingSummary card =
        IdnesListPageTest.card(IdnesListPageTest.flatsP0(), "6b183270aaaa000000000001");
    ListingSummary detail = active(FLAT_URL, PropertyType.FLAT).fields();
    assertThat(detail.url()).isEqualTo(card.url());
    assertThat(detail.title()).isEqualTo(card.title());
    assertThat(detail.disposition()).isEqualTo(card.disposition());
    assertThat(detail.usableAreaM2()).isEqualByComparingTo(card.usableAreaM2());
    assertThat(detail.locality()).isEqualTo(card.locality());
    assertThat(detail.price()).isEqualTo(card.price());
    assertThat(detail.agencyName()).isEqualTo(card.agencyName());
    assertThat(detail.sourceCreatedAt()).isEqualTo(card.sourceCreatedAt());

    ListingSummary chataCard =
        IdnesListPageTest.card(IdnesListPageTest.housesP0(), "6a4e387daaaa000000000038");
    ListingSummary chata = active(CHATA_URL, PropertyType.HOUSE).fields();
    assertThat(chata.title()).isEqualTo(chataCard.title());
    assertThat(chata.subtype()).isEqualTo(chataCard.subtype());
    assertThat(chata.landAreaM2()).isEqualByComparingTo(chataCard.landAreaM2());
    assertThat(chata.locality()).isEqualTo(chataCard.locality());
    assertThat(chata.price()).isEqualTo(chataCard.price());
    assertThat(chata.agencyName()).isEqualTo(chataCard.agencyName());
  }

  @Test
  void discountedKeepsTheOldPriceInThePayload() {
    ListingDetail d = active(DISCOUNT_URL, PropertyType.FLAT);
    assertThat(d.fields().price()).isEqualTo(Price.of(8_910_000));
    assertThat(d.fields().disposition()).isEqualTo("4+1");
    assertThat(d.fields().agencyRef()).isEqualTo("TST-0002");
    assertThat(d.floorNp()).isEqualTo(2);
    assertThat(d.floorsTotal()).isEqualTo(6);
    JsonNode p = payload(d);
    assertThat(p.get("oldPrice").asLong()).isEqualTo(9_760_000L);
    assertThat(p.get("oldPriceText").asString()).isEqualTo("9 760 000 Kč");
    assertThat(p.get("price").asLong()).isEqualTo(8_910_000L);
    assertThat(p.get("labels").asString()).isEqualTo("Zlevněno");
    assertThat(p.get("params").get("Balkon").asString()).isEqualTo("6 m2");
  }

  @Test
  void reservedFromTheTitleAndATopFloorFlat() {
    ListingDetail d = active(RESERVED_URL, PropertyType.FLAT);
    assertThat(d.fields().state()).isEqualTo(ListingState.RESERVED);
    assertThat(d.fields().title()).isEqualTo("Prodej bytu 2+kk 50 m²");
    assertThat(d.fields().agencyRef()).isEqualTo("TST-0003");
    assertThat(d.fields().agencyName()).isEqualTo("Realitka Omikron s.r.o.");
    // "2. patro (3. NP)" of "3 podlaží": the top floor
    assertThat(d.floorNp()).isEqualTo(3);
    assertThat(d.floorsTotal()).isEqualTo(3);
    assertThat(payload(d).get("reserved").asBoolean()).isTrue();
    assertThat(active(FLAT_URL, PropertyType.FLAT).fields().state()).isEqualTo(ListingState.ACTIVE);
  }

  @Test
  void house() {
    ListingDetail d = active(HOUSE_URL, PropertyType.HOUSE);
    ListingSummary s = d.fields();
    assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
    assertThat(s.subtype()).isEqualTo("Rodinný dům");
    assertThat(s.disposition()).isNull();
    assertThat(s.usableAreaM2()).isEqualByComparingTo("239");
    assertThat(s.landAreaM2()).isEqualByComparingTo("644");
    assertThat(s.price()).isEqualTo(Price.of(13_640_000));
    assertThat(s.agencyRef()).isEqualTo("TST-0004");
    assertThat(s.agencyName()).isEqualTo("Realitka Epsilon s.r.o.");
    assertThat(s.location().lat()).isCloseTo(49.793, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(18.223, within(1e-6));
    assertThat(s.locality().city()).isEqualTo("Ostrava");
    assertThat(s.locality().district()).isEqualTo("Ostrava-město");
    assertThat(d.floorNp()).isNull();
    assertThat(d.floorsTotal()).isEqualTo(2);
    assertThat(d.undergroundFloors()).isEqualTo(1);
    JsonNode params = payload(d).get("params");
    assertThat(params.get("Poloha domu").asString()).isEqualTo("řadový");
    assertThat(params.get("Plocha pozemku").asString()).isEqualTo("644 m2");
    assertThat(params.get("Sklep").asBoolean()).isTrue();
    assertThat(params.has("Cena")).isFalse();
    assertThat(params.has("Spočítej stěhování")).isFalse();
  }

  @Test
  void houseOnRequestIsAChata() {
    ListingDetail d = active(CHATA_URL, PropertyType.HOUSE);
    ListingSummary s = d.fields();
    assertThat(s.price()).isEqualTo(Price.onRequest("Cena na vyžádání"));
    assertThat(s.subtype()).isEqualTo("Chata nebo chalupa");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("65");
    assertThat(s.landAreaM2()).isEqualByComparingTo("218");
    assertThat(s.agencyRef()).isEqualTo("TST-0005");
    assertThat(s.location().lat()).isCloseTo(49.903, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(18.193, within(1e-6));
    assertThat(s.locality().district()).isEqualTo("Opava");
    assertThat(d.floorsTotal()).isEqualTo(3);
    JsonNode p = payload(d);
    assertThat(p.get("price").isNull()).isTrue();
    assertThat(p.get("priceText").asString()).isEqualTo("Cena na vyžádání");
    assertThat(p.get("priceNotes")).hasSize(2);
  }

  @Test
  void inactivePageWithItsDate() {
    DetailResult r = fetch(INACTIVE_URL, PropertyType.FLAT);
    assertThat(r)
        .isEqualTo(
            new DetailResult.Inactive(
                LocalDate.of(2026, 11, 19), RemovalEvidence.IDNES_INACTIVE_PAGE));
  }

  @Test
  void purgedListingIsNotFound() {
    String url = BASE + "/detail/prodej/byt/ostrava-x/6a0000000000000000000001/";
    http.on(url, "idnes", "detail_404.html");
    assertThat(fetch(url, PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
  }

  /** R1: any 404 (a proxy, a CDN, a maintenance page) was taken for a removed listing. */
  @Test
  void a404WithoutTheSiteErrorPageIsAnError() {
    String url = BASE + "/detail/prodej/byt/ostrava-x/6a0000000000000000000004/";
    http.on(
        url,
        uri ->
            new HttpResponse(
                404,
                uri,
                uri,
                List.of(),
                Map.of("Content-Type", List.of("text/html")),
                "<html><body><h1>Not Found</h1></body></html>"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    DetailResult r = fetch(url, PropertyType.FLAT);
    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).httpStatus()).isEqualTo(404);
  }

  /** R1: a slug-less watched URL that redirects to a rental is no sale listing. */
  @Test
  void aPageThatTurnsOutToBeARentalIsNotASale() {
    String id = "6b183270aaaa000000000001";
    String slugless = BASE + "/detail/prodej/byt/x/" + id + "/";
    String rental = BASE + "/detail/pronajem/byt/ukazka-01/" + id + "/";
    http.on(
            slugless,
            uri ->
                new HttpResponse(
                    301, uri, uri, List.of(), Map.of("Location", List.of(rental)), new byte[0]))
        .on(rental, "idnes", "detail_flat.html");
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, id, "https://example.test/watched", PropertyType.UNKNOWN),
            TestCrawlContext.of(http));
    assertThat(SaleOffer.isNotASale(r)).isTrue();
  }

  @Test
  void goneIsNotFound410() {
    String url = BASE + "/detail/prodej/byt/ostrava-x/6a0000000000000000000002/";
    http.on(url, uri -> new HttpResponse(410, uri, uri, List.of(), Map.of(), new byte[0]));
    assertThat(fetch(url, PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
  }

  @Test
  void aWrongSlugIsRedirectedToTheCanonicalUrl() {
    String wrong = BASE + "/detail/prodej/byt/stary-slug/6b183270aaaa000000000001/";
    http.on(
        wrong,
        uri ->
            new HttpResponse(
                301, uri, uri, List.of(), Map.of("Location", List.of(FLAT_URL)), new byte[0]));
    ListingDetail d = active(wrong, PropertyType.FLAT);
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_URL);
    assertThat(d.fields().url()).isEqualTo(FLAT_URL);
    assertThat(http.requested()).containsExactly(URI.create(wrong), URI.create(FLAT_URL));
  }

  @Test
  void theRecordedSlugRedirectIsFollowed() {
    String wrong = BASE + "/detail/prodej/byt/spatny-slug/6af57d7baaaa000000000054/";
    String canonical = BASE + "/detail/prodej/byt/ukazka-17/6af57d7baaaa000000000054/";
    http.on(wrong, "idnes", "detail_wrongslug").on(canonical, "idnes", "detail_404.html");
    assertThat(fetch(wrong, PropertyType.FLAT))
        .isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
    assertThat(http.requested()).containsExactly(URI.create(wrong), URI.create(canonical));
  }

  @Test
  void thePageOfAnotherListingIsAnError() {
    String url = BASE + "/detail/prodej/byt/ukazka-01/6b183270aaaa000000000099/";
    http.on(url, "idnes", "detail_flat.html");
    assertThat(fetch(url, PropertyType.FLAT)).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void anUnexpectedPageIsAnError() {
    String url = BASE + "/detail/prodej/byt/x/6a0000000000000000000003/";
    http.on(url, "idnes", "list_byty_p0.html");
    assertThat(fetch(url, PropertyType.FLAT)).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void aRefWithoutAnIdnesUrlIsFetchedByItsId() {
    String id = "6b183270aaaa000000000001";
    String slugless = BASE + "/detail/prodej/byt/x/" + id + "/";
    http.on(
        slugless,
        uri ->
            new HttpResponse(
                301, uri, uri, List.of(), Map.of("Location", List.of(FLAT_URL)), new byte[0]));
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, id, "https://example.test/watched", PropertyType.UNKNOWN),
            TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    assertThat(d.fields().type()).isEqualTo(PropertyType.FLAT);
    assertThat(d.canonicalUrl()).isEqualTo(FLAT_URL);
  }

  @Test
  void detailsAreFetchedFromTheBaseUrl() {
    IdnesAdapter local = new IdnesAdapter(URI.create("http://localhost:8089"));
    FakeHttpSession localHttp =
        new FakeHttpSession()
            .on(
                "http://localhost:8089/detail/prodej/byt/ukazka-01/6b183270aaaa000000000001/",
                "idnes",
                "detail_flat.html");
    DetailResult r =
        local.fetchDetail(
            new ListingRef(7, "6b183270aaaa000000000001", FLAT_URL, PropertyType.FLAT),
            TestCrawlContext.of(localHttp));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    // the stored URL stays the public one
    assertThat(((DetailResult.Active) r).detail().canonicalUrl()).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {FLAT_URL, DISCOUNT_URL, RESERVED_URL, HOUSE_URL, CHATA_URL})
  void thePayloadHoldsNoPersonalData(String url) {
    ListingDetail d = active(url, url.contains("/dum/") ? PropertyType.HOUSE : PropertyType.FLAT);
    String json = d.payloadJson();
    assertThat(payload(d).isObject()).isTrue();
    assertThat(EMAIL.matcher(json).find()).as("e-mail in %s", json).isFalse();
    assertThat(PHONE.matcher(json).find()).as("phone in %s", json).isFalse();
    assertThat(json)
        .doesNotContain("Makléř", "Anonym", "makler", "tel:", "mailto", "brand", "account");
    assertThat(json.length()).isLessThan(ListingDetail.MAX_PAYLOAD_BYTES);
    // the central redactor finds nothing to change (it would also mangle hex IDs that start
    // with nine digits, so the listing ID is not repeated in the payload)
    assertThat(payload(d).has("listingId")).isFalse();
    assertThat(JsonMapper.shared().readTree(PiiRedactor.redactJsonObject(json)))
        .isEqualTo(payload(d));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "4. patro (5. NP)|5",
        "1. patro (2. NP)|2",
        "přízemí (1. NP)|1",
        "2. patro|3",
        "přízemí|1",
        "zvýšené přízemí|1",
        "1. PP|0",
        "suterén|0",
        "mezipatro|",
        // R1 (FIX-B): a range is a maisonette, its upper floor; never negative
        "2.-3. patro|4",
        "2. - 3. patro|4",
        "4.-5. NP|5",
        "mezonet 5. – 6. NP|6",
        "2. PP|",
        "-2. patro|",
      })
  void floorAsNp(String text, Integer np) {
    assertThat(IdnesFields.floorNp(text)).isEqualTo(np);
  }

  @Test
  void floorCounts() {
    assertThat(IdnesFields.count("6 podlaží")).isEqualTo(6);
    assertThat(IdnesFields.count("12 podlaží")).isEqualTo(12);
    assertThat(IdnesFields.count("podlaží")).isNull();
  }
}
