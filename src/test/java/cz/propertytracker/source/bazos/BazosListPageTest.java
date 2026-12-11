package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.geo.PostcodeRegistry;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** List pages on the 0F fixtures; expected values from fixtures/bazos/MANIFEST.md. */
class BazosListPageTest {

  final TestCrawlContext ctx = TestCrawlContext.of(new FakeHttpSession());

  BazosListPage parse(String html, PropertyType type) {
    return BazosListPage.parse(
        html, URI.create(BazosPages.FLATS), type, PostcodeRegistry.shared(), ctx::pseudonymize);
  }

  BazosListPage fixture(String name) {
    PropertyType type = name.contains("dum") ? PropertyType.HOUSE : PropertyType.FLAT;
    return parse(FixtureLoader.text("bazos", name), type);
  }

  static List<ListingSummary> summaries(BazosListPage lp) {
    return lp.cards().stream().map(BazosListPage.Card::summary).filter(Objects::nonNull).toList();
  }

  ListingSummary summary(BazosListPage lp, String id) {
    return lp.cards().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().summary();
  }

  @ParameterizedTest
  @CsvSource({
    "list_byt_o0.html,    9144, 1,    40, 40, 8, 900000038, 900000076",
    "list_byt_o4560.html, 9145, 4561, 40, 2,  5, 900000077, 900000116",
    "list_byt_o9120.html, 9146, 9121, 25, 0,  1, 900000117, 900000140",
    "list_dum_o0.html,    8231, 1,    40, 40, 3, 900000141, 900000179",
    "list_dum_o8160.html, 8231, 8161, 40, 0,  4, 900000180, 900000219",
  })
  void pagesAsInTheManifest(
      String name, int total, int start, int cards, int top, int msk, String first, String last) {
    BazosListPage lp = fixture(name);
    assertThat(lp.siteTotal()).isEqualTo(total);
    assertThat(lp.rangeStart()).isEqualTo(start);
    assertThat(lp.parseErrors()).isZero();
    assertThat(lp.cards()).hasSize(cards);
    assertThat(lp.cards().stream().filter(BazosListPage.Card::top)).hasSize(top);
    assertThat(lp.cards().stream().filter(BazosListPage.Card::msk)).hasSize(msk);
    assertThat(lp.cards().getFirst().id()).isEqualTo(first);
    assertThat(lp.cards().getLast().id()).isEqualTo(last);
    assertThat(lp.cards().stream().map(BazosListPage.Card::id)).doesNotHaveDuplicates();
  }

  @Test
  void pastTheEndIsAPageWithoutCards() {
    BazosListPage lp = fixture("list_byt_o9600.html");
    assertThat(lp.cards()).isEmpty();
    assertThat(lp.siteTotal()).isEqualTo(9144);
    assertThat(lp.parseErrors()).isZero();
  }

  @Test
  void theFirstCardOfTheTopBlock() {
    BazosListPage.Card c = fixture("list_byt_o0.html").cards().getFirst();
    // Praha 9, 190 00: shown, scanned, but not MSK, so no summary
    assertThat(c.id()).isEqualTo("900000038");
    assertThat(c.top()).isTrue();
    assertThat(c.date()).isEqualTo(LocalDate.of(2026, 12, 9));
    assertThat(c.msk()).isFalse();
    assertThat(c.summary()).isNull();
  }

  @Test
  void onlyMskCardsHaveASummary() {
    BazosListPage lp = fixture("list_byt_o0.html");
    assertThat(lp.cards().stream().filter(BazosListPage.Card::msk).map(BazosListPage.Card::id))
        .containsExactly(
            "900000056",
            "900000025",
            "900000059",
            "900000065",
            "900000069",
            "900000071",
            "900000073",
            "900000076");
    assertThat(lp.cards()).allSatisfy(c -> assertThat(c.summary() != null).isEqualTo(c.msk()));
    for (String name :
        List.of(
            "list_byt_o0.html",
            "list_byt_o4560.html",
            "list_byt_o9120.html",
            "list_dum_o0.html",
            "list_dum_o8160.html")) {
      assertThat(summaries(fixture(name)))
          .allSatisfy(s -> {
            assertThat(s.locality().region()).isEqualTo("MSK");
            assertThat(s.locality().postcode()).matches("7\\d{4}");
            assertThat(Districts.isMsk(s.locality().district())).isTrue();
            assertThat(s.url())
                .startsWith("https://reality.bazos.cz/inzerat/" + s.externalId() + "/");
            assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
            assertThat(s.sourceCreatedAt()).isNull();
            assertThat(s.expiresAt()).isNull();
            assertThat(s.sellerGroupHash()).matches("[0-9a-f]{64}");
          });
    }
  }

  @Test
  void aTrinecFlatFromTheTopBlock() {
    ListingSummary s = summary(fixture("list_byt_o0.html"), "900000025");
    assertThat(s.url()).isEqualTo("https://reality.bazos.cz/inzerat/900000025/x.php");
    assertThat(s.type()).isEqualTo(PropertyType.FLAT);
    assertThat(s.title()).isEqualTo("Prodám byt 3+1 v Třinci, testovací inzerát.");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("68");
    assertThat(s.landAreaM2()).isNull();
    assertThat(s.price()).isEqualTo(Price.of(4_020_000));
    assertThat(s.locality())
        .isEqualTo(new Locality("Frýdek - Místek", null, "Frýdek-Místek", "MSK", "73961"));
    assertThat(s.sellerGroupHash()).isEqualTo(ctx.pseudonymize("98000017"));
    assertThat(s.agencyName()).isNull();
  }

  @Test
  void anOstravaFlatGetsItsMunicipalityFromThePostcode() {
    ListingSummary s = summary(fixture("list_byt_o4560.html"), "900000077");
    assertThat(s.locality())
        .isEqualTo(new Locality("Ostrava", "Ostrava", "Ostrava-město", "MSK", "70200"));
    assertThat(s.disposition()).isEqualTo("2+kk");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("58");
  }

  @Test
  void housesGetTheirLand() {
    BazosListPage lp = fixture("list_dum_o0.html");
    ListingSummary s = summary(lp, "900000014");
    assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
    assertThat(s.disposition()).isEqualTo("5+1");
    assertThat(s.landAreaM2()).isEqualByComparingTo("1920");
    assertThat(s.usableAreaM2()).isNull();
    ListingSummary rd = summary(fixture("list_dum_o8160.html"), "900000194");
    assertThat(rd.usableAreaM2()).isEqualByComparingTo("104.5");
    assertThat(rd.landAreaM2()).isEqualByComparingTo("873");
  }

  @Test
  void agencySignalsOnCards() {
    // the title ends with an agency system's ID
    ListingSummary byId = summary(fixture("list_byt_o0.html"), "900000059");
    assertThat(byId.agencyRef()).isEqualTo("900005");
    assertThat(byId.sellerKind()).isEqualTo(SellerKind.AGENCY);
    // "ev.č. 90006" in the title
    ListingSummary byEv = summary(fixture("list_byt_o0.html"), "900000069");
    assertThat(byEv.agencyRef()).isEqualTo("90006");
    assertThat(byEv.sellerKind()).isEqualTo(SellerKind.AGENCY);
    // "včetně provize RK, Realitka Alfa s.r.o. …" in the snippet
    ListingSummary byText = summary(fixture("list_byt_o9120.html"), "900000001");
    assertThat(byText.sellerKind()).isEqualTo(SellerKind.AGENCY);
    // nothing either way in title and snippet
    assertThat(summary(fixture("list_byt_o0.html"), "900000025").sellerKind())
        .isEqualTo(SellerKind.UNKNOWN);
  }

  @Test
  void topFlagsIncludeExpiredBadgesFurtherDown() {
    BazosListPage lp = fixture("list_byt_o4560.html");
    assertThat(lp.cards().stream().filter(BazosListPage.Card::top).map(BazosListPage.Card::id))
        .hasSize(2)
        .contains("900000105");
    assertThat(fixture("list_dum_o0.html").cards()).allMatch(BazosListPage.Card::top);
    assertThat(fixture("list_dum_o8160.html").cards()).noneMatch(BazosListPage.Card::top);
  }

  // --- prices -----------------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    "list_byt_o0.html,    3",
    "list_byt_o4560.html, 4",
    "list_byt_o9120.html, 4",
    "list_dum_o0.html,    2",
    "list_dum_o8160.html, 3",
  })
  void textPricesOfEveryCardAsInTheManifest(String name, int textPrices) {
    List<Price> prices =
        Jsoup.parse(FixtureLoader.text("bazos", name))
            .select("div.inzeraty.inzeratyflex div.inzeratycena")
            .stream()
            .map(Element::text)
            .map(t -> BazosFields.price(t, "test"))
            .toList();
    assertThat(prices.stream().filter(p -> p != null && p.onRequest())).hasSize(textPrices);
    assertThat(prices.stream().filter(p -> p != null && p.onRequest()))
        .allSatisfy(p -> assertThat(p.note()).isIn("Dohodou", "V textu", "Nabídněte", "Zdarma"));
  }

  @Test
  void aTextPriceOnAnMskCard() {
    ListingSummary s = summary(fixture("list_byt_o4560.html"), "900000077");
    assertThat(s.price()).isEqualTo(Price.onRequest("Dohodou"));
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "' 12 840 000 Kč', 12840000, false, -",
        "'100 000 Kč',     100000,   false, -",
        "'99 999 Kč',      -,        -,     -",
        "'  50 000 Kč',    -,        -,     -",
        "'1 Kč',           -,        -,     -",
        "Dohodou,          -,        true,  Dohodou",
        "V textu,          -,        true,  V textu",
        "Nabídněte,        -,        true,  Nabídněte",
        "Zdarma,           -,        true,  Zdarma",
        "-,                -,        -,     -",
      })
  void pricesAndTheImplausibleOnes(String text, Long czk, Boolean onRequest, String note) {
    Price p = BazosFields.price(text, "test");
    if (onRequest == null) {
      assertThat(p).isNull();
    } else {
      assertThat(p).isEqualTo(new Price(czk, onRequest, note));
    }
  }

  @Test
  void anImplausiblePriceOnAnMskCardIsNotRecorded() {
    String html =
        FixtureLoader.text("bazos", "list_byt_o4560.html")
            .replace(
                "<span translate=\"no\"> 4 630 000 Kč</span>",
                "<span translate=\"no\">  50 000 Kč</span>");
    ListingSummary s = summary(parse(html, PropertyType.FLAT), "900000106");
    assertThat(s.price()).isNull();
    assertThat(s.disposition()).isEqualTo("3+1");
  }

  // --- sellers ----------------------------------------------------------------------------------

  @Test
  void theSellerGroupIsThePhoneElseTheUser() {
    String html = FixtureLoader.text("bazos", "list_byt_o0.html");
    String noPhone =
        html.replace(
            "odeslatakci('rating','99000017','98000017','Prodejce')",
            "odeslatakci('rating','99000017','0','Prodejce')");
    String none =
        html.replace(
            "odeslatakci('rating','99000017','98000017','Prodejce')",
            "odeslatakci('rating','0','0','Prodejce')");
    assertThat(summary(parse(noPhone, PropertyType.FLAT), "900000025").sellerGroupHash())
        .isEqualTo(ctx.pseudonymize("user:99000017"));
    assertThat(summary(parse(none, PropertyType.FLAT), "900000025").sellerGroupHash()).isNull();
  }

  @Test
  void aCompanyLabelBecomesTheAgencyName() {
    String html =
        FixtureLoader.text("bazos", "list_byt_o0.html")
            .replace(
                "odeslatakci('rating','99000017','98000017','Prodejce')",
                "odeslatakci('rating','99000017','98000017','Jan Novák - TESTREALITY s.r.o.')");
    ListingSummary s = summary(parse(html, PropertyType.FLAT), "900000025");
    assertThat(s.agencyName()).isEqualTo("TESTREALITY s.r.o.");
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(s.toString()).doesNotContain("Novák");
  }

  @Test
  void areasAreNeverOutsideTheRange() {
    for (String name : List.of("list_byt_o0.html", "list_dum_o8160.html")) {
      assertThat(summaries(fixture(name)))
          .allSatisfy(s -> {
            if (s.usableAreaM2() != null) {
              assertThat(s.usableAreaM2()).isBetween(BigDecimal.TEN, BigDecimal.valueOf(1500));
            }
          });
    }
  }
}
