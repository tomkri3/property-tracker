package cz.propertytracker.source.sreality;

import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_ID;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_URL;
import static cz.propertytracker.source.sreality.SrealityFixtures.FLATS;
import static cz.propertytracker.source.sreality.SrealityFixtures.detailUri;
import static cz.propertytracker.source.sreality.SrealityFixtures.edited;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.time.Instant;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** {@link SrealityAdapter#fetchDetail} on the 0F detail fixtures, through a fake session. */
class SrealityDetailTest {

  final SrealityAdapter adapter = new SrealityAdapter(URI.create(SrealityFixtures.BASE));

  static ListingRef ref(String id, String url) {
    return new ListingRef(7, id, url, PropertyType.FLAT);
  }

  DetailResult fetch(FakeHttpSession http, ListingRef ref) {
    return adapter.fetchDetail(ref, TestCrawlContext.of(http));
  }

  ListingDetail active(FakeHttpSession http, ListingRef ref) {
    DetailResult r = fetch(http, ref);
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  ListingDetail activeFixture() {
    return active(
        new FakeHttpSession().on(detailUri(DETAIL_ID), "sreality", "detail_9000000006.json"),
        ref(DETAIL_ID, DETAIL_URL));
  }

  /** The detail fixture with {@code result} changed by {@code edit}. */
  ListingDetail activeEdited(Consumer<ObjectNode> edit) {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                detailUri(DETAIL_ID),
                edited(
                    "detail_9000000006.json",
                    root -> edit.accept((ObjectNode) root.get("result"))));
    return active(http, ref(DETAIL_ID, DETAIL_URL));
  }

  // --- active -----------------------------------------------------------------------------------

  @Test
  void theActiveDetail() {
    FakeHttpSession http =
        new FakeHttpSession().on(detailUri(DETAIL_ID), "sreality", "detail_9000000006.json");

    ListingDetail d = active(http, ref(DETAIL_ID, DETAIL_URL));

    assertThat(http.requested()).containsExactly(URI.create(detailUri(DETAIL_ID)));
    ListingSummary f = d.fields();
    assertThat(f.externalId()).isEqualTo(DETAIL_ID);
    assertThat(f.type()).isEqualTo(PropertyType.FLAT);
    assertThat(f.url()).isEqualTo(DETAIL_URL);
    assertThat(f.title()).isEqualTo("Prodej bytu 3+kk 82 m²");
    assertThat(f.disposition()).isEqualTo("3+kk");
    assertThat(f.usableAreaM2()).isEqualByComparingTo("82");
    assertThat(f.locality())
        .isEqualTo(new Locality("Petřvald", "Petřvald", "Karviná", "MSK", null));
    assertThat(f.location()).isEqualTo(new GeoPoint(49.833, 18.393));
    assertThat(f.price()).isEqualTo(Price.of(6_180_000));
    assertThat(f.agencyName()).isEqualTo("Realitka Alfa s.r.o.");
    assertThat(f.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(f.sellerGroupHash())
        .isEqualTo(TestCrawlContext.of(http).pseudonymize("90000004"))
        .doesNotContain("90000004");
    assertThat(f.agencyRef()).isNull();
    // since 2026-06-17 = its Europe/Prague midnight (CEST, UTC+2)
    assertThat(f.sourceCreatedAt()).isEqualTo(Instant.parse("2026-06-16T22:00:00Z"));
    assertThat(f.subtype()).isNull();
    assertThat(f.landAreaM2()).isNull();

    // floor_number 0 with "v přízemí": the ground floor, NP 1; floors and underground are null
    assertThat(d.floorNp()).isEqualTo(1);
    assertThat(d.floorsTotal()).isNull();
    assertThat(d.undergroundFloors()).isNull();
    assertThat(d.descriptionText())
        .startsWith("Testovací inzerát: moderní nízkoenergetickou bytovou jednotku 3+kk")
        .contains("situovanou v přízemí rodinného domu")
        .contains("\n\nByt bude předán");
    assertThat(d.canonicalUrl()).isNull();
  }

  @Test
  void theDetailRepeatsTheValuesOfItsListItem() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, "sreality", "flats_msk.json")
            .on(detailUri(DETAIL_ID), "sreality", "detail_9000000006.json");
    CollectingSink sink = new CollectingSink();
    adapter.crawl(SrealityAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);
    ListingSummary card =
        sink.summaries().stream()
            .filter(s -> s.externalId().equals(DETAIL_ID))
            .findFirst()
            .orElseThrow();

    ListingSummary f = active(http, ref(DETAIL_ID, card.url())).fields();

    // the detail adds the agency name and the date; every value the card has is the same
    assertThat(f.toBuilder().agencyName(null).sourceCreatedAt(null).build()).isEqualTo(card);
  }

  @Test
  void theCanonicalUrlIsGivenWhenTheRefHasAnotherOne() {
    ListingDetail d =
        active(
            new FakeHttpSession().on(detailUri(DETAIL_ID), "sreality", "detail_9000000006.json"),
            ref(DETAIL_ID, "https://www.sreality.cz/detail/prodej/byt/3+kk/x/9000000006"));

    assertThat(d.canonicalUrl()).isEqualTo(DETAIL_URL);
    assertThat(d.fields().url()).isEqualTo(DETAIL_URL);
  }

  @Test
  void thePayloadHoldsSelectedFieldsAndNoPersonalData() {
    ListingDetail d = activeFixture();

    String payload = d.payloadJson();
    JsonNode p = SrealityFixtures.JSON.readTree(payload);
    assertThat(p.isObject()).isTrue();
    assertThat(p.get("hash_id").asString()).isEqualTo(DETAIL_ID);
    assertThat(p.get("category_sub").asString()).isEqualTo("3+kk");
    assertThat(p.get("category_sub_cb").asInt()).isEqualTo(6);
    assertThat(p.get("since").asString()).isEqualTo("2026-06-17");
    assertThat(p.get("edited").asString()).isEqualTo("2026-12-09");
    assertThat(p.get("energy_class").asString()).isEqualTo("B");
    assertThat(p.at("/price/czk").decimalValue()).isEqualByComparingTo("6180000");
    assertThat(p.at("/price/czk_m2").asInt()).isEqualTo(75366);
    assertThat(p.at("/price/old_czk").isNull()).isTrue();
    assertThat(p.at("/price/discount_show").asBoolean()).isFalse();
    // IČ: the fixture carries the placeholder 00000000, so no IČ is stored
    assertThat(p.at("/agency/ico").isNull()).isTrue();
    assertThat(p.at("/agency/name").asString()).isEqualTo("Realitka Alfa s.r.o.");
    assertThat(p.at("/agency/premise_id").asLong()).isEqualTo(90000004L);
    assertThat(p.at("/locality/region_id").asInt()).isEqualTo(12);
    assertThat(p.at("/params/usable_area").asInt()).isEqualTo(82);
    assertThat(p.at("/params/floor_number").asInt()).isZero();
    assertThat(p.at("/params/building_type").asString()).isEqualTo("Cihlová");
    assertThat(p.at("/params/building_condition").asString()).isEqualTo("Novostavba");
    assertThat(p.at("/params/ownership").asString()).isEqualTo("Osobní");
    assertThat(p.at("/params/energy_efficiency_rating_cb").asString())
        .isEqualTo("B - Velmi úsporná");
    assertThat(p.at("/params/heating_source_set").get(0).asString()).isEqualTo("Tepelné čerpadlo");
    // placeholders ("- vyber možnost", "- nezadáno") are not copied
    assertThat(p.at("/params/elevator").isMissingNode()).isTrue();
    assertThat(p.at("/params/furnished").isMissingNode()).isTrue();

    // never the broker block, e-mails, phones, portraits or the named places nearby
    assertThat(p.has("user")).isFalse();
    assertThat(p.has("labels")).isFalse();
    assertThat(payload)
        .doesNotContain("user")
        .doesNotContain("@")
        .doesNotContain("+420")
        .doesNotContain("phone")
        .doesNotContain("Makléř")
        .doesNotContain("Anonym")
        .doesNotContain("x.jpg")
        .doesNotContain("Smyšlená")
        .doesNotContain("MUDr.");
    // the fixture itself has them, so the assertions above are meaningful
    String raw = FixtureLoader.text("sreality", "detail_9000000006.json");
    assertThat(raw).contains("\"premise\"", "\"advert_description\"");
    assertThat(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThan(ListingDetail.MAX_PAYLOAD_BYTES);
  }

  @Test
  void aSoleTraderPremiseKeepsNeitherNameNorIco() {
    ListingDetail d =
        activeEdited(result -> ((ObjectNode) result.get("premise")).put("name", "Jana Nováková"));

    assertThat(d.fields().agencyName()).isNull();
    assertThat(d.fields().sellerKind()).isEqualTo(SellerKind.AGENCY);
    JsonNode p = SrealityFixtures.JSON.readTree(d.payloadJson());
    assertThat(p.at("/agency/name").isNull()).isTrue();
    assertThat(p.at("/agency/ico").isNull()).isTrue();
    assertThat(d.payloadJson()).doesNotContain("Nováková");
  }

  @Test
  void aDetailWithoutPremiseIsAPrivateSeller() {
    ListingDetail d = activeEdited(result -> result.putNull("premise"));

    assertThat(d.fields().sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(d.fields().agencyName()).isNull();
    assertThat(d.fields().sellerGroupHash()).isNull();
  }

  @Test
  void aDiscountedDetailKeepsTheOldPriceInThePayload() {
    ListingDetail d =
        activeEdited(result -> {
          result.put("price_summary_old", 6_590_000.0);
          result.put("discount_show", true);
          result.put("price_note", "včetně provize RK");
        });

    JsonNode p = SrealityFixtures.JSON.readTree(d.payloadJson());
    assertThat(p.at("/price/old_czk").decimalValue()).isEqualByComparingTo("6590000");
    assertThat(p.at("/price/discount_show").asBoolean()).isTrue();
    assertThat(d.fields().price()).isEqualTo(new Price(6_180_000L, false, "včetně provize RK"));
  }

  @Test
  void priceZeroInTheDetailIsOnRequestWithTheNote() {
    ListingDetail d =
        activeEdited(result -> {
          result.put("price_czk", 0.0);
          result.put("price", 0.0);
          result.put("price_note", "Info v RK");
        });

    assertThat(d.fields().price()).isEqualTo(Price.onRequest("Info v RK"));
  }

  @Test
  void aHouseDetail() {
    ListingDetail d =
        activeEdited(result -> {
          ObjectNode main = result.putObject("category_main_cb");
          main.put("name", "Domy");
          main.put("value", 2);
          ObjectNode sub = result.putObject("category_sub_cb");
          sub.put("name", "Rodinný");
          sub.put("value", 37);
          result.put("advert_name", "Prodej rodinného domu 140 m², pozemek 612 m²");
          result.put("floors", 2);
          result.put("underground_floors", 0);
        });

    assertThat(d.fields().type()).isEqualTo(PropertyType.HOUSE);
    assertThat(d.fields().subtype()).isEqualTo("Rodinný");
    assertThat(d.fields().disposition()).isNull();
    assertThat(d.fields().usableAreaM2()).isEqualByComparingTo("140");
    assertThat(d.fields().landAreaM2()).isEqualByComparingTo("612");
    assertThat(d.fields().url())
        .isEqualTo(
            "https://www.sreality.cz/detail/prodej/dum/rodinny/petrvald-petrvald-/9000000006");
    // a house has no floor of its own
    assertThat(d.floorNp()).isNull();
    assertThat(d.floorsTotal()).isEqualTo(2);
    assertThat(d.undergroundFloors()).isZero();
    assertThat(d.canonicalUrl()).isEqualTo(d.fields().url());
  }

  @Test
  void floorsFromTheDetailFields() {
    ListingDetail d =
        activeEdited(result -> {
          result.put("floor_number", 3);
          result.put("floors", 4);
          result.put(
              "advert_description",
              "Prodej bytu 3+kk ve 4. NP (poslední podlaží) domu se 4 nadzemními podlažími.");
        });

    assertThat(d.floorNp()).isEqualTo(4);
    assertThat(d.floorsTotal()).isEqualTo(4);
    assertThat(d.undergroundFloors()).isNull();
  }

  @Test
  void aFloorNumberWithoutEvidenceIsUnknown() {
    ListingDetail d =
        activeEdited(result -> {
          result.put("floor_number", 3);
          result.put("floors", 4);
          result.put("underground_floors", 1);
          result.put("advert_description", "Světlý byt s balkonem.");
        });

    assertThat(d.floorNp()).isNull();
    // with an underground floor it is unknown whether "floors" counts it
    assertThat(d.floorsTotal()).isNull();
    assertThat(d.undergroundFloors()).isEqualTo(1);
    JsonNode p = SrealityFixtures.JSON.readTree(d.payloadJson());
    assertThat(p.at("/params/floor_number").asInt()).isEqualTo(3);
    assertThat(p.at("/params/floors").asInt()).isEqualTo(4);
    assertThat(p.at("/params/underground_floors").asInt()).isEqualTo(1);
  }

  // --- not found and errors ---------------------------------------------------------------------

  @Test
  void theApis404JsonIsNotFound() {
    String id = "9000000099";
    FakeHttpSession http = new FakeHttpSession().on(detailUri(id), "sreality", "detail_404.json");

    DetailResult r = fetch(http, ref(id, "https://www.sreality.cz/detail/prodej/byt/2+kk/x/" + id));

    assertThat(r).isEqualTo(new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
    assertThat(r).isEqualTo(new DetailResult.NotFound(404, "http_404"));
    assertThat(http.requested()).containsExactly(URI.create(detailUri(id)));
  }

  @Test
  void a404WithoutTheApiBodyIsAnError() {
    // FakeHttpSession answers unregistered URIs with an empty 404
    DetailResult r = fetch(new FakeHttpSession(), ref(DETAIL_ID, DETAIL_URL));

    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).httpStatus()).isEqualTo(404);
  }

  @Test
  void aDetailOfAnotherListingIsAnError() {
    FakeHttpSession http =
        new FakeHttpSession().on(detailUri("123456"), "sreality", "detail_9000000006.json");

    DetailResult r = fetch(http, ref("123456", DETAIL_URL));

    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(((DetailResult.Error) r).message()).contains("9000000006");
  }

  @Test
  void aBodyWithoutResultIsAnError() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                detailUri(DETAIL_ID),
                uri -> SrealityFixtures.response(uri, 200, "{\"status_code\":200}"));

    assertThat(fetch(http, ref(DETAIL_ID, DETAIL_URL))).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void anHtmlPageIsAnError() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(detailUri(DETAIL_ID), uri -> SrealityFixtures.response(uri, 200, "<html></html>"));

    assertThat(fetch(http, ref(DETAIL_ID, DETAIL_URL))).isInstanceOf(DetailResult.Error.class);
  }

  @Test
  void aRefWithoutAHashIdIsAnErrorWithoutARequest() {
    FakeHttpSession http = new FakeHttpSession();

    DetailResult r = fetch(http, ref("aaaa00000000000000000001", DETAIL_URL));

    assertThat(r).isInstanceOf(DetailResult.Error.class);
    assertThat(http.requested()).isEmpty();
  }
}
