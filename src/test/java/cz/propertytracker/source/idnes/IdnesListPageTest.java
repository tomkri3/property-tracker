package cz.propertytracker.source.idnes;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.privacy.Pseudonymizer;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.support.FixtureLoader;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Card parsing on the 0F list fixtures; expected values from fixtures/idnes/MANIFEST.md. */
class IdnesListPageTest {

  static final Pseudonymizer PSEUDO = new Pseudonymizer(TestCrawlContext.TEST_SALT);
  static final UnaryOperator<String> HASH = PSEUDO::pseudonymize;

  static IdnesListPage page(String name, PropertyType type) {
    return IdnesListPage.parse(
        FixtureLoader.text("idnes", name),
        URI.create("https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/"),
        type,
        HASH);
  }

  static IdnesListPage flatsP0() {
    return page("list_byty_p0.html", PropertyType.FLAT);
  }

  static IdnesListPage flatsP70() {
    return page("list_byty_p70.html", PropertyType.FLAT);
  }

  static IdnesListPage housesP0() {
    return page("list_domy_p0.html", PropertyType.HOUSE);
  }

  static IdnesListPage housesP57() {
    return page("list_domy_p57.html", PropertyType.HOUSE);
  }

  static ListingSummary card(IdnesListPage page, String id) {
    return page.cards().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().summary();
  }

  @Test
  void manifestCountsPerPage() {
    assertPage(flatsP0(), 1697, true, 25, "6ae88741aaaa000000000055", "6a9e5d11aaaa000000000079");
    assertPage(flatsP70(), 1697, false, 17, "6a831027aaaa000000000080", "6544cc8daaaa000000000094");
    assertPage(housesP0(), 1377, true, 25, "6a96ecf3aaaa000000000095", "6b17c840aaaa000000000032");
    assertPage(housesP57(), 1377, false, 9, "6ab26593aaaa000000000118", "60cdcd24aaaa000000000126");
  }

  static void assertPage(
      IdnesListPage p, int total, boolean hasNext, int cards, String tipId, String lastId) {
    assertThat(p.siteTotal()).isEqualTo(total);
    assertThat(p.hasNext()).isEqualTo(hasNext);
    assertThat(p.parseErrors()).isZero();
    assertThat(p.cards()).hasSize(cards);
    assertThat(p.cards().getFirst().id()).isEqualTo(tipId);
    assertThat(p.cards().getFirst().tip()).isTrue();
    assertThat(p.cards().stream().filter(IdnesListPage.Card::tip)).hasSize(1);
    assertThat(p.cards().getLast().id()).isEqualTo(lastId);
  }

  @Test
  void firstRegularFlatCard() {
    IdnesListPage p = flatsP0();
    IdnesListPage.Card first = p.cards().get(1);
    assertThat(first.tip()).isFalse();
    ListingSummary s = first.summary();
    assertThat(s.externalId()).isEqualTo("6a449d8faaaa000000000056");
    assertThat(s.url())
        .isEqualTo(
            "https://reality.idnes.cz/detail/prodej/byt/ukazka-19/6a449d8faaaa000000000056/");
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodej bytu 2+1 52 m²");
    assertThat(s.disposition()).isEqualTo("2+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("52");
    assertThat(s.landAreaM2()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(2_520_000));
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.locality())
        .isEqualTo(
            new Locality("Smyšlená 54, Ostrava - Zábřeh", "Ostrava", "Ostrava-město", "MSK", null));
    // the brand is a broker's name ("Makléř Anonym" after scrubbing): never stored
    assertThat(s.agencyName()).isNull();
    assertThat(s.sellerKind()).isNull();
    assertThat(s.sellerGroupHash())
        .isEqualTo(PSEUDO.pseudonymize("acc000000000000000000002"))
        .doesNotContain("acc0");
  }

  @Test
  void creationTimeComesFromTheObjectId() {
    ListingSummary s = card(flatsP0(), "6a449d8faaaa000000000056");
    assertThat(s.sourceCreatedAt()).isEqualTo(Instant.ofEpochSecond(0x6a449d8fL));
    assertThat(LocalDate.ofInstant(s.sourceCreatedAt(), ZoneOffset.UTC))
        .isEqualTo(LocalDate.of(2026, 7, 1));
  }

  @Test
  void priceOnRequest() {
    ListingSummary s = card(flatsP70(), "67f40d11aaaa000000000092");
    assertThat(s.price()).isEqualTo(Price.onRequest("Cena na vyžádání"));
    assertThat(cards(flatsP70()).filter(c -> c.price().onRequest())).hasSize(1);
    assertThat(cards(housesP0()).filter(c -> c.price().onRequest())).hasSize(1);
    assertThat(cards(housesP57()).filter(c -> c.price().onRequest())).hasSize(6);
    assertThat(cards(flatsP0()).filter(c -> c.price().onRequest())).isEmpty();
  }

  @Test
  void dispositionsIncludingAtyp() {
    assertThat(card(flatsP0(), "6ad87989aaaa000000000061").disposition()).isEqualTo("2+kk");
    ListingSummary atyp = card(flatsP0(), "6a9e5d11aaaa000000000079");
    assertThat(atyp.disposition()).isEqualTo("atyp");
    assertThat(atyp.usableAreaM2()).isEqualByComparingTo("203");
    assertThat(atyp.price()).isEqualTo(Price.of(15_660_000));
    assertThat(cards(flatsP0()).filter(c -> c.disposition() == null)).isEmpty();
  }

  @Test
  void houseAreaAndLand() {
    ListingSummary s = card(housesP0(), "6a8386c9aaaa000000000096");
    assertThat(s.title()).isEqualTo("Prodej domu 234 m² s pozemkem 641 m²");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("234");
    assertThat(s.landAreaM2()).isEqualByComparingTo("641");
    assertThat(s.disposition()).isNull();
    assertThat(s.subtype()).isNull();
    // thousands separated by a space
    ListingSummary big = card(housesP57(), "6a0ea8b3aaaa000000000121");
    assertThat(big.usableAreaM2()).isEqualByComparingTo("1650");
    assertThat(big.landAreaM2()).isEqualByComparingTo("5141");
    assertThat(big.price()).isEqualTo(Price.of(52_800_000));
    // a house without land in the title
    ListingSummary noLand = card(housesP0(), "6acd170faaaa000000000113");
    assertThat(noLand.usableAreaM2()).isEqualByComparingTo("189");
    assertThat(noLand.landAreaM2()).isNull();
  }

  @Test
  void landOfOneSquareMetreIsUnknown() {
    // CANABA catalogue houses and others show "s pozemkem 1 m²"
    ListingSummary s = card(housesP57(), "648ac1c9aaaa000000000119");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("99");
    assertThat(s.landAreaM2()).isNull();
    assertThat(s.price()).isEqualTo(Price.onRequest("Cena na vyžádání"));
    assertThat(card(housesP0(), "6967b74faaaa000000000097").landAreaM2()).isNull();
  }

  @Test
  void chataSubtypeInTheHouseCategory() {
    ListingSummary s = card(housesP0(), "6a4e387daaaa000000000038");
    assertThat(s.subtype()).isEqualTo("Chata nebo chalupa");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("65");
    assertThat(s.landAreaM2()).isEqualByComparingTo("218");
    assertThat(s.price()).isEqualTo(Price.onRequest("Cena na vyžádání"));
    assertThat(s.locality())
        .isEqualTo(new Locality("Hlučín, okres Opava", "Hlučín", "Opava", "MSK", null));
    assertThat(card(housesP57(), "646d014caaaa000000000120").subtype())
        .isEqualTo("Chata nebo chalupa");
    assertThat(
            Stream.of(housesP0(), housesP57())
                .flatMap(p -> p.cards().stream())
                .filter(c -> c.summary().subtype() != null))
        .hasSize(3);
  }

  @Test
  void reservedBadge() {
    ListingSummary s = card(flatsP70(), "677be443aaaa000000000029");
    assertThat(s.state()).isEqualTo(ListingState.RESERVED);
    assertThat(cards(flatsP70()).filter(c -> c.state() == ListingState.RESERVED)).hasSize(2);
    assertThat(cards(flatsP0()).filter(c -> c.state() == ListingState.RESERVED)).isEmpty();
  }

  @Test
  void localityWithOkres() {
    ListingSummary s = card(flatsP0(), "6ae88741aaaa000000000055");
    assertThat(s.locality())
        .isEqualTo(
            new Locality(
                "Zkušební 24, Orlová - Lutyně, okres Karviná", "Orlová", "Karviná", "MSK", null));
    assertThat(card(flatsP0(), "69a8a9cfaaaa000000000059").locality().district())
        .isEqualTo("Frýdek-Místek");
    assertThat(card(flatsP0(), "69a8a9cfaaaa000000000059").locality().city())
        .isEqualTo("Frýdek-Místek");
    assertThat(card(flatsP70(), "677be443aaaa000000000029").locality().district())
        .isEqualTo("Ostrava-město");
    // every card of every page resolves to an MSK okres
    assertThat(
            Stream.of(flatsP0(), flatsP70(), housesP0(), housesP57())
                .flatMap(p -> p.cards().stream())
                .map(c -> c.summary().locality().district()))
        .allSatisfy(d -> assertThat(cz.propertytracker.source.common.Districts.isMsk(d)).isTrue());
  }

  @Test
  void companyBrandsAreKeptPersonsNever() {
    // through the shared filter (AgencyNames; label shapes in SourceCommonTest)
    assertThat(card(flatsP0(), "6aee40a9aaaa000000000058").agencyName())
        .isEqualTo("Realitka Zeta s.r.o.");
    assertThat(card(flatsP0(), "6aee40a9aaaa000000000058").sellerKind())
        .isEqualTo(SellerKind.AGENCY);
    assertThat(card(flatsP0(), "6b183270aaaa000000000001").agencyName())
        .isEqualTo("Realitka Alfa s.r.o.");
    // mixed labels keep the company part only
    assertThat(card(flatsP0(), "6b18f15daaaa000000000076").agencyName())
        .isEqualTo("Realitka Chi s.r.o.");
    assertThat(card(housesP0(), "6acbb524aaaa000000000112").agencyName())
        .isEqualTo("Realitka Psi s.r.o.");
    assertThat(card(housesP0(), "6a8386c9aaaa000000000096").agencyName())
        .isEqualTo("Realitka Epsilon s.r.o.");
    List<String> agencies =
        Stream.of(flatsP0(), flatsP70(), housesP0(), housesP57())
            .flatMap(p -> p.cards().stream())
            .map(c -> c.summary().agencyName())
            .filter(Objects::nonNull)
            .toList();
    assertThat(agencies).noneMatch(a -> a.contains("Makléř") || a.contains("Anonym"));
    // two broker names and two brands without a company marker ("Realitka Tau s.r.o.")
    assertThat(cards(flatsP0()).filter(c -> c.agencyName() == null)).hasSize(4);
  }

  @Test
  void advertiserAccountsArePseudonymised() {
    List<String> hashes = cards(flatsP0()).map(ListingSummary::sellerGroupHash).distinct().toList();
    assertThat(hashes).hasSize(17).doesNotContainNull().allMatch(h -> h.matches("[0-9a-f]{64}"));
    assertThat(cards(flatsP70()).map(ListingSummary::sellerGroupHash).distinct()).hasSize(8);
    assertThat(cards(housesP0()).map(ListingSummary::sellerGroupHash).distinct()).hasSize(18);
    assertThat(cards(housesP57()).map(ListingSummary::sellerGroupHash).distinct()).hasSize(5);
  }

  @Test
  void everyCardHasTheBasics() {
    assertThat(
            Stream.of(flatsP0(), flatsP70(), housesP0(), housesP57())
                .flatMap(p -> p.cards().stream())
                .map(IdnesListPage.Card::summary))
        .hasSize(76)
        .allSatisfy(s -> {
          assertThat(s.url()).startsWith("https://reality.idnes.cz/detail/prodej/");
          assertThat(s.url()).endsWith("/" + s.externalId() + "/");
          assertThat(s.title()).startsWith("Prodej ");
          assertThat(s.usableAreaM2()).isPositive();
          assertThat(s.price()).isNotNull();
          assertThat(s.sourceCreatedAt()).isBefore(Instant.parse("2026-12-10T00:00:00Z"));
          assertThat(s.locality().region()).isEqualTo("MSK");
        });
  }

  static Stream<ListingSummary> cards(IdnesListPage p) {
    return p.cards().stream().map(IdnesListPage.Card::summary);
  }

  @Test
  void areaParsingIgnoresTheDispositionDigits() {
    assertThat(IdnesFields.usableArea("prodej bytu 3+1 104 m²")).isEqualByComparingTo("104");
    assertThat(IdnesFields.usableArea("prodej bytu 2+1 52,5 m²")).isEqualByComparingTo("52.5");
    assertThat(IdnesFields.usableArea("prodej domu 1 650 m² s pozemkem 5 141 m²"))
        .isEqualByComparingTo("1650");
    assertThat(IdnesFields.usableArea("prodej pozemku s pozemkem 500 m²")).isNull();
    assertThat(IdnesFields.landArea("prodej domu 97 m² s pozemkem 1 m²")).isNull();
    assertThat(IdnesFields.landArea("prodej domu 97 m² s pozemkem 2 m²"))
        .isEqualByComparingTo(BigDecimal.TWO);
  }
}
