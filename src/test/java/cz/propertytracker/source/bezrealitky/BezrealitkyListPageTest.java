package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.support.FixtureLoader;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** List pages on the 0F fixtures; expected values from fixtures/bezrealitky/MANIFEST.md. */
class BezrealitkyListPageTest {

  static BezrealitkyListPage flats(String fixture) {
    return BezrealitkyListPage.parse(
        FixtureLoader.text("bezrealitky", fixture), PropertyType.FLAT, "MSK");
  }

  static BezrealitkyListPage houses(String fixture) {
    return BezrealitkyListPage.parse(
        FixtureLoader.text("bezrealitky", fixture), PropertyType.HOUSE, "MSK");
  }

  static ListingSummary card(BezrealitkyListPage page, String id) {
    return page.cards().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().summary();
  }

  static List<String> ids(BezrealitkyListPage page) {
    return page.cards().stream().map(BezrealitkyListPage.Card::id).toList();
  }

  @Test
  void theMainQueryIsTheOneWithoutDiscountedOnly() {
    // the teaser query (discountedOnly) of this page says totalCount 15 and holds no list
    BezrealitkyListPage p = flats("list_byt_msk_p1.html");
    assertThat(p.totalCount()).isEqualTo(54);
    assertThat(p.offset()).isZero();
    assertThat(p.limit()).isEqualTo(15);
    assertThat(p.estateTypes()).containsExactly("BYT");
    assertThat(p.cards()).hasSize(15);
    assertThat(p.parseErrors()).isZero();
    assertThat(ids(p).getFirst()).isEqualTo("9000033");
    assertThat(ids(p).getLast()).isEqualTo("9000023");
  }

  @Test
  void theTeaserIsSkippedWhereverItIs() {
    JsonNode root =
        JsonMapper.shared()
            .readTree(
                """
                {"listAdverts({\\"discountedOnly\\":true,\\"limit\\":3})":
                   {"list":[{"__ref":"Advert:1"}],"totalCount":15},
                 "listSimilarAdverts({\\"limit\\":15})": {"list":[],"totalCount":0},
                 "listAdverts({\\"limit\\":15,\\"offset\\":0})":
                   {"list":[{"__ref":"Advert:2"}],"totalCount":54}}
                """);
    Map.Entry<String, JsonNode> main = BezrealitkyListPage.mainQuery(root);
    assertThat(main).isNotNull();
    assertThat(main.getKey()).doesNotContain("discountedOnly");
    assertThat(main.getValue().get("totalCount").asInt()).isEqualTo(54);
  }

  @Test
  void otherPagesAndHouses() {
    BezrealitkyListPage p4 = flats("list_byt_msk_p4.html");
    assertThat(p4.totalCount()).isEqualTo(54);
    assertThat(p4.offset()).isEqualTo(45);
    assertThat(ids(p4)).hasSize(9).startsWith("9000024").endsWith("900001");

    BezrealitkyListPage h1 = houses("list_dum_msk_p1.html");
    assertThat(h1.totalCount()).isEqualTo(22);
    assertThat(h1.estateTypes()).containsExactly("DUM");
    assertThat(ids(h1)).hasSize(15).startsWith("9000046").endsWith("9000018");

    BezrealitkyListPage h2 = houses("list_dum_msk_p2.html");
    assertThat(h2.offset()).isEqualTo(15);
    assertThat(ids(h2)).hasSize(7).startsWith("9000028").endsWith("9000008");
  }

  @Test
  void aFlatCard() {
    ListingSummary s = card(flats("list_byt_msk_p1.html"), "9000033");
    assertThat(s.url())
        .isEqualTo(
            "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu-testovaci-ostrava");
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodej bytu 3+1 70 m²");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("70");
    assertThat(s.landAreaM2()).isNull();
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
                null));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(s.agencyName()).isNull();
    assertThat(s.agencyRef()).isNull();
    assertThat(s.sellerGroupHash()).isNull();
    // datePosted is a re-publish time and lists do not have it
    assertThat(s.sourceCreatedAt()).isNull();
    assertThat(s.expiresAt()).isNull();
  }

  @Test
  void localitiesWithAndWithoutAnOkresCity() {
    BezrealitkyListPage p = flats("list_byt_msk_p1.html");
    assertThat(card(p, "9000032").locality().district()).isEqualTo("Karviná");
    Locality kozlovice = card(p, "9000023").locality();
    assertThat(kozlovice.city()).isEqualTo("Kozlovice");
    assertThat(kozlovice.district()).isNull();
    assertThat(kozlovice.region()).isEqualTo("MSK");
    Locality fm = card(houses("list_dum_msk_p1.html"), "9000045").locality();
    assertThat(fm.city()).isEqualTo("Frýdek-Místek");
    assertThat(fm.district()).isEqualTo("Frýdek-Místek");
  }

  @Test
  void aHouseCard() {
    BezrealitkyListPage p = houses("list_dum_msk_p1.html");
    ListingSummary s = card(p, "9000046");
    assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
    assertThat(s.title()).isEqualTo("Prodej domu 204 m², pozemek 4147 m²");
    assertThat(s.disposition()).isEqualTo("4+kk");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("204");
    assertThat(s.landAreaM2()).isEqualByComparingTo("4147");
    assertThat(s.price()).isEqualTo(Price.of(8_470_000));
    assertThat(s.location().lat()).isCloseTo(49.683, within(1e-7));
    assertThat(s.location().lon()).isCloseTo(18.263, within(1e-7));
    assertThat(s.locality().city()).isEqualTo("Staříč");
    // OSTATNI ("other") is no disposition for a house
    assertThat(card(p, "9000054").disposition()).isNull();
    assertThat(card(houses("list_dum_msk_p2.html"), "9000008").disposition()).isEqualTo("7+1");
  }

  @ParameterizedTest
  @CsvSource({
    "9000033, 3+1",
    "9000032, 2+1",
    "9000030, 2+kk",
    "9000011, 3+kk",
    "9000025, 1+kk",
    "9000029, garsoniera",
  })
  void dispositions(String id, String disposition) {
    assertThat(card(flats("list_byt_msk_p1.html"), id).disposition()).isEqualTo(disposition);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {
        "DISP_2_KK, FLAT, 2+kk",
        "DISP_1_1, FLAT, 1+1",
        "DISP_6_1, HOUSE, 6+1",
        "GARSONIERA, FLAT, garsoniera",
        "OSTATNI, FLAT, atyp",
        "OSTATNI, HOUSE, null",
        "UNDEFINED, FLAT, null",
        "null, FLAT, null",
      })
  void dispositionMapping(String raw, PropertyType type, String expected) {
    assertThat(BezrealitkyFields.disposition(raw, type)).isEqualTo(expected);
  }

  @Test
  void excludedImportTypesAreScannedButNotEmitted() {
    // both BZR_COMFORT adverts of the page (9000026, 9000030) become foreign imports
    String html =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("\"type\":\"BZR_COMFORT\"", "\"type\":\"OHNEMAKLER\"");
    BezrealitkyListPage p = BezrealitkyListPage.parse(html, PropertyType.FLAT, "MSK");
    assertThat(p.cards()).hasSize(15);
    assertThat(p.cards().stream().filter(BezrealitkyListPage.Card::excluded))
        .extracting(BezrealitkyListPage.Card::id)
        .containsExactlyInAnyOrder("9000026", "9000030");

    String investuj =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("\"type\":\"BZR_COMFORT\"", "\"type\":\"INVESTUJ_DO_POLE\"");
    assertThat(
            BezrealitkyListPage.parse(investuj, PropertyType.FLAT, "MSK").cards().stream()
                .filter(BezrealitkyListPage.Card::excluded))
        .hasSize(2);
    // the fixture's own import types are kept
    assertThat(flats("list_byt_msk_p1.html").cards())
        .noneMatch(BezrealitkyListPage.Card::excluded)
        .extracting(BezrealitkyListPage.Card::importType)
        .containsOnly("UNDEFINED", "BZR_COMFORT");
  }

  @Test
  void theAddressKeyIsMatchedByItsPrefix() {
    // a detail page caches the address as address({"locale":"CS","withHouseNumber":false})
    String html =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace(
                "address({\\\"locale\\\":\\\"CS\\\"})",
                "address({\\\"locale\\\":\\\"CS\\\",\\\"withHouseNumber\\\":false})");
    assertThat(html).contains("withHouseNumber");
    BezrealitkyListPage p = BezrealitkyListPage.parse(html, PropertyType.FLAT, "MSK");
    assertThat(card(p, "9000033").locality().text())
        .isEqualTo("Testovací, Ostrava - Zábřeh nad Odrou, Moravskoslezský kraj");
  }

  @Test
  void priceAndCurrency() {
    assertThat(card(flats("list_byt_msk_p4.html"), "9000024").price())
        .isEqualTo(Price.of(2_160_000));
    assertThat(card(houses("list_dum_msk_p2.html"), "9000028").price())
        .isEqualTo(Price.of(7_600_000));
    // another currency or no positive price is "not observed", never a wrong CZK value
    String eur =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("\"currency\":\"CZK\"", "\"currency\":\"EUR\"");
    assertThat(card(BezrealitkyListPage.parse(eur, PropertyType.FLAT, "MSK"), "9000033").price())
        .isNull();
    String zero =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("\"price\":4520000,", "\"price\":0,");
    assertThat(card(BezrealitkyListPage.parse(zero, PropertyType.FLAT, "MSK"), "9000033").price())
        .isNull();
  }

  @Test
  void gpsOfEveryCard() {
    assertThat(flats("list_byt_msk_p1.html").cards())
        .allSatisfy(c -> assertThat(c.summary().location()).isNotNull());
    ListingSummary longDecimals = card(flats("list_byt_msk_p4.html"), "9000001");
    assertThat(longDecimals.location().lat()).isCloseTo(49.843, within(1e-8));
    assertThat(longDecimals.location().lon()).isCloseTo(18.293, within(1e-9));
  }

  @Test
  void aBrokenAdvertIsSkippedAndCounted() {
    String html =
        FixtureLoader.text("bezrealitky", "list_byt_msk_p1.html")
            .replace("{\"__ref\":\"Advert:9000032\"}", "{\"__ref\":\"Advert:999\"}");
    BezrealitkyListPage p = BezrealitkyListPage.parse(html, PropertyType.FLAT, "MSK");
    assertThat(p.parseErrors()).isEqualTo(1);
    assertThat(p.cards()).hasSize(14);
  }

  @Test
  void notAListPage() {
    assertThatThrownBy(() ->
            BezrealitkyListPage.parse("<html><body>x</body></html>", PropertyType.FLAT, "MSK"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            BezrealitkyListPage.parse(
                FixtureLoader.text("bezrealitky", "detail_9000033.html"), PropertyType.FLAT, "MSK"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
