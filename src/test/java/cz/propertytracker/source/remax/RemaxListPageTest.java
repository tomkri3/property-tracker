package cz.propertytracker.source.remax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.support.FixtureLoader;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** List pages on the 0F fixtures; expected values from fixtures/remax/MANIFEST.md. */
class RemaxListPageTest {

  static final URI FLATS =
      URI.create("https://www.remax-czech.cz/reality/byty/prodej/moravskoslezky-kraj/");
  static final URI HOUSES =
      URI.create("https://www.remax-czech.cz/reality/domy-a-vily/prodej/moravskoslezky-kraj/");

  /** MSK flats reserved on 2026-12-09: msk-flats-p5 minus msk-flats-noreserved-p5. */
  static final Set<String> RESERVED =
      Set.of(
          "900001", "900033", "900034", "900040", "900041", "900048", "900049", "900052", "900057",
          "900058", "900080", "900100", "900112");

  static RemaxListPage page(String name) {
    boolean houses = name.contains("houses");
    return RemaxListPage.parse(
        FixtureLoader.text("remax", name),
        houses ? HOUSES : FLATS,
        houses ? PropertyType.HOUSE : PropertyType.FLAT,
        "MSK");
  }

  static ListingSummary card(String name, String id) {
    return page(name).cards().stream()
        .filter(c -> c.id().equals(id))
        .findFirst()
        .orElseThrow()
        .summary();
  }

  static Stream<Arguments> manifest() {
    return Stream.of(
        Arguments.of(
            "msk-flats-p1.html",
            144,
            21,
            0,
            "900124",
            "923-NP00023",
            "900095",
            "999-NP00099",
            0,
            false),
        Arguments.of(
            "msk-flats-p5.html",
            144,
            21,
            2,
            "900012",
            "938-NP00038",
            "900083",
            "991-NP00091",
            8,
            false),
        Arguments.of(
            "msk-flats-noreserved-p5.html",
            131,
            21,
            15,
            "900011",
            "937-NP00037",
            "900042",
            "942-NP00042",
            15,
            false),
        Arguments.of(
            "msk-flats-p7.html",
            144,
            18,
            18,
            "900032",
            "940-NP00040",
            "900007",
            "935-NP00035",
            18,
            true),
        Arguments.of(
            "msk-houses-p1.html",
            100,
            21,
            0,
            "900121",
            "959-NP00059",
            "900067",
            "953-NP00053",
            1,
            false),
        Arguments.of(
            "msk-houses-p5.html",
            100,
            16,
            13,
            "900037",
            "911-NP00011",
            "900004",
            "919-NP00019",
            15,
            true));
  }

  @ParameterizedTest
  @MethodSource("manifest")
  void manifestCountsPerPage(
      String name,
      int total,
      int cards,
      int sold,
      String firstId,
      String firstRef,
      String lastId,
      String lastRef,
      int withoutNumericPrice,
      boolean last) {
    RemaxListPage p = page(name);
    assertThat(p.siteTotal()).isEqualTo(total);
    assertThat(p.parseErrors()).isZero();
    assertThat(p.cards()).hasSize(cards);
    assertThat(p.cards().stream().filter(RemaxListPage.Card::sold)).hasSize(sold);
    assertThat(p.cards().getFirst().id()).isEqualTo(firstId);
    assertThat(p.cards().getFirst().summary().agencyRef()).isEqualTo(firstRef);
    assertThat(p.cards().getLast().id()).isEqualTo(lastId);
    assertThat(p.cards().getLast().summary().agencyRef()).isEqualTo(lastRef);
    assertThat(
            p.cards().stream()
                .filter(c -> c.summary().price() == null || c.summary().price().onRequest()))
        .hasSize(withoutNumericPrice);
    assertThat(p.isLast()).isEqualTo(last);
    assertThat(p.hasNext()).isEqualTo(!last);
  }

  @Test
  void theHeaderRangeMarksTheLastPage() {
    assertThat(page("msk-flats-p1.html").rangeEnd()).isEqualTo(21);
    assertThat(page("msk-flats-p5.html").rangeEnd()).isEqualTo(105);
    assertThat(page("msk-flats-p7.html").rangeEnd()).isEqualTo(144);
    assertThat(page("msk-houses-p5.html").rangeEnd()).isEqualTo(100);
    // a page showing the last position is the last one even with a "next" link
    assertThat(new RemaxListPage(144, 144, true, List.of(), 0, List.of()).isLast()).isTrue();
    assertThat(new RemaxListPage(144, 105, true, List.of(), 0, List.of()).isLast()).isFalse();
  }

  @Test
  void firstFlatCard() {
    ListingSummary s = card("msk-flats-p1.html", "900124");
    assertThat(s.url())
        .isEqualTo(
            "https://www.remax-czech.cz/reality/detail/900124/prodej-bytu-4-1-v-druzstevnim-vlastnictvi-81-m2-bruntal");
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodej bytu 4+1 v družstevním vlastnictví 81 m², Bruntál");
    assertThat(s.disposition()).isEqualTo("4+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("81");
    assertThat(s.landAreaM2()).isNull();
    assertThat(s.locality())
        .isEqualTo(new Locality("ulice Testovací, Bruntál", "Bruntál", "Bruntál", "MSK", null));
    assertThat(s.location().lat()).isCloseTo(49.993, within(1e-6));
    assertThat(s.location().lon()).isCloseTo(17.463, within(1e-6));
    assertThat(s.price()).isEqualTo(Price.of(3_580_000));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.agencyRef()).isEqualTo("923-NP00023");
    assertThat(s.agencyName()).isNull();
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(s.sellerGroupHash()).isNull();
    assertThat(s.sourceCreatedAt()).isNull();
  }

  @Test
  void aSoldCardIsSoldWithoutAPrice() {
    RemaxListPage.Card c = page("msk-flats-p7.html").cards().getFirst();
    ListingSummary s = c.summary();
    assertThat(c.id()).isEqualTo("900032");
    assertThat(c.sold()).isTrue();
    assertThat(s.state()).isEqualTo(ListingState.SOLD);
    // "Prodáno" instead of a price: not observed, so the last asking price stays
    assertThat(s.price()).isNull();
    assertThat(s.disposition()).isEqualTo("4+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("113");
    assertThat(s.location().lat()).isCloseTo(49.923, within(1e-4));
    assertThat(s.location().lon()).isCloseTo(17.973, within(1e-4));
    assertThat(s.agencyRef()).isEqualTo("940-NP00040");
  }

  @Test
  void soldCardsOnAPageWithActiveOnes() {
    RemaxListPage p = page("msk-flats-p5.html");
    assertThat(p.cards().stream().filter(RemaxListPage.Card::sold).map(RemaxListPage.Card::id))
        .containsExactly("900103", "900083");
    assertThat(
            p.cards().stream()
                .filter(c -> c.summary().state() == ListingState.SOLD)
                .map(RemaxListPage.Card::id))
        .containsExactly("900103", "900083");
  }

  @Test
  void reservationsAreNotShownOnCards() {
    List<RemaxListPage.Card> cards = page("msk-flats-p5.html").cards();
    assertThat(cards.stream().map(RemaxListPage.Card::id)).containsAll(RESERVED);
    assertThat(cards)
        .filteredOn(c -> RESERVED.contains(c.id()))
        .allSatisfy(c -> assertThat(c.summary().state()).isEqualTo(ListingState.ACTIVE));
  }

  @Test
  void priceOnRequest() {
    assertThat(card("msk-houses-p5.html", "900037").price())
        .isEqualTo(Price.onRequest("Cena na vyžádání v kanceláři"));
    assertThat(card("msk-flats-p5.html", "900052").price())
        .isEqualTo(Price.onRequest("Cena na vyžádání v kanceláři"));
    assertThat(card("msk-houses-p1.html", "900082").price().onRequest()).isTrue();
  }

  @Test
  void houseCardsHaveAreaButNoDisposition() {
    ListingSummary s = card("msk-houses-p1.html", "900121");
    assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
    assertThat(s.title()).isEqualTo("Prodej domu 105 m², Ostrava");
    assertThat(s.disposition()).isNull();
    assertThat(s.usableAreaM2()).isEqualByComparingTo("105");
    assertThat(s.price()).isEqualTo(Price.of(9_790_000));
    assertThat(s.locality())
        .isEqualTo(
            new Locality(
                "ulice Smyšlená, Ostrava – městská část Slezská Ostrava",
                "Ostrava",
                "Ostrava-město",
                "MSK",
                null));
    assertThat(s.location().lat()).isCloseTo(49.853, within(1e-4));
    assertThat(s.location().lon()).isCloseTo(18.313, within(1e-4));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // id | page | municipality (title after its last comma) | okres
        "900119|msk-flats-p1.html|Orlová|Karviná",
        "900111|msk-flats-p1.html|Kunčice pod Ondřejníkem|Frýdek-Místek",
        "900115|msk-flats-p1.html|Ostrava|Ostrava-město",
        "900108|msk-flats-p1.html|Opava|Opava",
        "900113|msk-flats-p1.html|Píšť|Opava",
        "900095|msk-flats-p1.html|Bílovec|Nový Jičín",
        "900001|msk-flats-p5.html|Vrbno pod Pradědem|Bruntál",
        "900118|msk-houses-p1.html|Staré Město|Bruntál",
        "900067|msk-houses-p1.html|Doubrava|Karviná",
      })
  void municipalityAndOkres(String id, String page, String city, String district) {
    Locality l = card(page, id).locality();
    assertThat(l.city()).isEqualTo(city);
    assertThat(l.district()).isEqualTo(district);
    assertThat(l.region()).isEqualTo("MSK");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Testovací , Bruntál , Moravskoslezský kraj|Bruntál",
        "Zkušební 84 / 84 , Ostrava-město , Pustkovec, Moravskoslezský kraj|Ostrava-město",
        "Frýdek-Místek , Moravskoslezský kraj|Frýdek-Místek",
        "Ostrava-město , Ostrava-Jih, Moravskoslezský kraj|Ostrava-město",
        "Vzorová 40 / 40 , Opava , Opava (nečleněná část města), Moravskoslezský kraj|Opava",
        "Smyšlená 46, Karviná|Karviná",
        "nowhere|",
        "|",
      })
  void okresFromTheDisplayAddress(String address, String district) {
    assertThat(RemaxFields.districtFromDisplayAddress(address)).isEqualTo(district);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "49°59'34.80\"N,17°27'46.80\"E|49.993|17.463",
        "49°45'10.80\"N,18°7'58.80\"E|49.753|18.133",
        "50°0'10.80\"N,17°26'34.80\"E|50.003|17.443",
        "49°50'34.80\"N,18°15'46.80\"E|49.843|18.263",
        "49°45'46.80\"N,18°0'46.80\"E|49.763|18.013",
        "49°36'46.80\"N,18°9'10.80\"E|49.613|18.153",
        "33°51'54\"S,151°12'36\"E|-33.865|151.21",
        "40°26'46\"N,79°58'56\"W|40.446111|-79.982222",
        "49.993,17.463|49.993|17.463",
      })
  void dmsToDecimalDegrees(String dms, double lat, double lon) {
    GeoPoint p = RemaxFields.gps(dms);
    assertThat(p.lat()).isCloseTo(lat, within(1e-6));
    assertThat(p.lon()).isCloseTo(lon, within(1e-6));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"''", "garbage", "49°59'34.80\"N", "0°0'0\"N,0°0'0\"E", "95°0'0\"N,17°0'0\"E"})
  void unreadableGpsIsNull(String raw) {
    assertThat(RemaxFields.gps(raw)).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "(ID 930-NP00030)|930-NP00030",
        "(ID 905-NP00005)|905-NP00005",
        " ( ID 923-np00023 ) |923-NP00023",
        "Prodej bytu 4+1 81 m², Bruntál (ID 923-NP00023)|923-NP00023",
        "ID 923-NP00023|923-NP00023",
        "(ID 901-NP00001)|901-NP00001",
        "''|",
      })
  void agencyReferenceKeepsLeadingZeros(String raw, String ref) {
    String normalised = RemaxFields.agencyRef(raw);
    assertThat(normalised).isEqualTo(ref);
    if (ref != null) {
      assertThat(normalised).matches(RemaxFields.AGENCY_REF);
    }
  }

  @Test
  void everyCardHasTheBasics() {
    for (String name :
        List.of(
            "msk-flats-p1.html",
            "msk-flats-p5.html",
            "msk-flats-noreserved-p5.html",
            "msk-flats-p7.html",
            "msk-houses-p1.html",
            "msk-houses-p5.html")) {
      for (RemaxListPage.Card c : page(name).cards()) {
        ListingSummary s = c.summary();
        String where = name + " " + c.id();
        assertThat(s.externalId()).as(where).matches("\\d{6}");
        assertThat(s.url())
            .as(where)
            .startsWith("https://www.remax-czech.cz/reality/detail/" + c.id() + "/");
        assertThat(s.title()).as(where).startsWith("Prodej ");
        assertThat(s.usableAreaM2()).as(where).isGreaterThan(BigDecimal.ZERO);
        assertThat(s.agencyRef()).as(where).matches(RemaxFields.AGENCY_REF);
        assertThat(s.locality().text()).as(where).isNotBlank();
        assertThat(s.locality().city()).as(where).isNotBlank();
        assertThat(Districts.isMsk(s.locality().district())).as(where).isTrue();
        assertThat(s.location()).as(where).isNotNull();
        assertThat(s.location().lat()).as(where).isBetween(49.3, 50.4);
        assertThat(s.location().lon()).as(where).isBetween(17.1, 18.9);
        assertThat(s.sellerKind()).as(where).isEqualTo(SellerKind.AGENCY);
        assertThat(s.agencyName()).as(where).isNull();
        assertThat(c.sold()).as(where).isEqualTo(s.state() == ListingState.SOLD);
        assertThat(c.sold()).as(where).isEqualTo(s.price() == null);
        if (s.type() == PropertyType.FLAT) {
          assertThat(s.disposition()).as(where).isNotNull();
        } else {
          assertThat(s.disposition()).as(where).isNull();
        }
      }
    }
  }
}
