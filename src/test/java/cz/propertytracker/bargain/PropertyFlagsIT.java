package cz.propertytracker.bargain;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code v_property_flags} (R__65) on synthetic listing texts: every red flag with positives and
 * negatives (denials, common-part shares of flats), and the renovation state.
 */
@WatchlistIntegrationTest
class PropertyFlagsIT {

  @Autowired JdbcClient jdbc;

  BargainFixtures fx;
  int n;

  @BeforeEach
  void reset() {
    fx = new BargainFixtures(jdbc, new TestListings(jdbc));
    fx.reset();
    n = 0;
  }

  /** A flat with this title and description; its row of v_property_flags. */
  Map<String, Object> flags(String title, String description) {
    long listing = fx.seed("t-" + (++n), "title", title).listingId();
    if (description != null) {
      describe(listing, description);
    }
    long property =
        jdbc.sql("select property_id from listing where id = :id")
            .param("id", listing)
            .query(Long.class)
            .single();
    return row(property);
  }

  void describe(long listingId, String description) {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, now(), '{}'::jsonb, :text)
            """)
        .param("id", listingId)
        .param("text", description)
        .update();
  }

  Map<String, Object> row(long propertyId) {
    return jdbc.sql("select * from v_property_flags where property_id = :id")
        .param("id", propertyId)
        .query()
        .singleRow();
  }

  static List<String> names(Map<String, Object> row) {
    try {
      return List.of((String[]) ((java.sql.Array) row.get("flags")).getArray());
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  static final String PLAIN = "Prodej bytu 2+kk 50 m²";

  // --- share ------------------------------------------------------------------------------------

  @Test
  void aPlainListingHasNoFlagAndNoRenovationState() {
    Map<String, Object> r = flags(PLAIN, "Světlý byt v zateplené cihlové budově, blízko centra.");

    assertThat(names(r)).isEmpty();
    assertThat(r.get("flagged")).isEqualTo(false);
    assertThat(r.get("renovation")).isNull();
  }

  @Test
  void theSaleOfAShareIsFlaggedInTheTitleOrTheText() {
    assertThat(names(flags("Prodej podílu 1/2 rodinného domu", null))).containsExactly("SHARE");
    assertThat(names(flags("Prodej spoluvlastnického podílu na domě", null)))
        .containsExactly("SHARE");
    assertThat(names(flags("Prodej id. 1/2 rodinného domu", null))).containsExactly("SHARE");
    assertThat(names(flags("Prodej 1/2 rodinného domu", null))).containsExactly("SHARE");
    assertThat(
            names(
                flags(
                    PLAIN,
                    "Právně je předmětem prodeje spoluvlastnický podíl o velikosti 1/2 na"
                        + " rodinném domě.")))
        .containsExactly("SHARE");
    assertThat(names(flags(PLAIN, "Nabízíme k prodeji 1/6 vlastnického podílu na domě.")))
        .containsExactly("SHARE");
    assertThat(names(flags(PLAIN, "Nabízíme ideální ½ nemovitosti."))).containsExactly("SHARE");
    assertThat(names(flags("PRODEJ PODÍLU", null))).containsExactly("SHARE");
  }

  @Test
  void aFlatsShareOfTheCommonPartsAndLandIsNotAShareSale() {
    assertThat(
            names(
                flags(
                    "Prodej bytu 3+1 s podílem na pozemku",
                    "Součástí bytu je spoluvlastnický podíl na společných částech domu a"
                        + " pozemku.")))
        .isEmpty();
    assertThat(
            names(
                flags(
                    PLAIN,
                    "Spoluvlastnický podíl 4521/123456 na společných částech domu a pozemku.")))
        .isEmpty();
    assertThat(names(flags(PLAIN, "Podíl na pozemku 1/2 patří k bytu."))).isEmpty();
    assertThat(names(flags(PLAIN, "K bytu patří podíl 1/3 na příjezdové cestě."))).isEmpty();
    assertThat(names(flags(PLAIN, "Podíl 1/5 na přilehlé zahradě."))).isEmpty();
    assertThat(names(flags(PLAIN, "Ideální volba pro rodiny, 3. patro z 5, 1/2 dne práce")))
        .isEmpty();
    assertThat(names(flags(PLAIN, "Ideální byt pro mladý pár."))).isEmpty();
  }

  // --- the other flags --------------------------------------------------------------------------

  @Test
  void demolitionRuinAndTheirDenials() {
    assertThat(names(flags("Prodej domu k demolici", null))).containsExactly("DEMOLITION");
    assertThat(names(flags(PLAIN, "Objekt je vhodný k DEMOLICI."))).containsExactly("DEMOLITION");
    assertThat(names(flags(PLAIN, "Rodinný dům (ruina) s pozemkem.")))
        .containsExactly("DEMOLITION");
    assertThat(names(flags(PLAIN, "Dům nutno zbourat."))).containsExactly("DEMOLITION");
    assertThat(names(flags(PLAIN, "Po zbourání stodoly vznikne parcela.")))
        .containsExactly("DEMOLITION");
    assertThat(names(flags(PLAIN, "Dům není určen k demolici."))).isEmpty();
    assertThat(names(flags(PLAIN, "Bez nutnosti demolice."))).isEmpty();
    assertThat(names(flags(PLAIN, "Cena zahrnuje demoliční práce."))).isEmpty();
  }

  @Test
  void auctionExecutionInsolvencyAndTheirDenials() {
    assertThat(names(flags("Dražba bytu 2+kk", null))).containsExactly("AUCTION");
    assertThat(names(flags(PLAIN, "Prodej v rámci insolvenčního řízení.")))
        .containsExactly("AUCTION");
    assertThat(names(flags(PLAIN, "Na bytě je vedena exekuce."))).containsExactly("AUCTION");
    assertThat(names(flags(PLAIN, "Byt je bez exekucí a zástav."))).isEmpty();
    assertThat(names(flags(PLAIN, "Nemovitost nezatížena žádnými exekucemi."))).isEmpty();
    assertThat(names(flags(PLAIN, "Nejsou evidovány v registru exekucí."))).isEmpty();
    assertThat(names(flags(PLAIN, "Vlastník není v insolvenci."))).isEmpty();
  }

  @Test
  void lifelongTenancyAndEasement() {
    Map<String, Object> life = flags(PLAIN, "Na bytě vázne věcné břemeno doživotního bydlení.");
    assertThat(names(life)).containsExactly("LIFELONG_TENANCY", "EASEMENT");
    assertThat(names(flags(PLAIN, "Služebnost bydlení pro prodávající.")))
        .containsExactly("LIFELONG_TENANCY");
    assertThat(names(flags(PLAIN, "Prodej s právem doživotního užívání.")))
        .containsExactly("LIFELONG_TENANCY");
    assertThat(names(flags(PLAIN, "Zřízeno věcné břemeno průchodu přes pozemek.")))
        .containsExactly("EASEMENT");
    assertThat(names(flags(PLAIN, "Byt bez věcných břemen."))).isEmpty();
    assertThat(names(flags(PLAIN, "Nezatíženo věcným břemenem."))).isEmpty();
    assertThat(names(flags(PLAIN, "Doživotní záruka na okna."))).isEmpty();
  }

  @Test
  void aRentalOnlyCountsWhenTheTitleSaysSo() {
    assertThat(names(flags("Pronájem bytu 2+kk", null))).containsExactly("RENTAL");
    assertThat(names(flags("Byt 2+kk k pronájmu", null))).containsExactly("RENTAL");
    assertThat(names(flags("Prodej bytu 2+kk, vhodný i k pronájmu", null))).isEmpty();
    assertThat(names(flags(PLAIN, "Byt je vhodný k pronájmu, výnos 5 % ročně."))).isEmpty();
  }

  @Test
  void aFlagAnywhereInAnyListingOfTheProperty() {
    long first = fx.seed("multi-a", "title", PLAIN).listingId();
    long property =
        jdbc.sql("select property_id from listing where id = :id")
            .param("id", first)
            .query(Long.class)
            .single();
    long second = fx.addListing(property, "multi-b", "title", PLAIN);
    describe(second, "Prodej probíhá formou dražby.");

    assertThat(names(row(property))).containsExactly("AUCTION");
  }

  // --- renovation -------------------------------------------------------------------------------

  @Test
  void renovationNeedsAndDone() {
    assertThat(flags(PLAIN, "Dům určen k rekonstrukci.").get("renovation")).isEqualTo("NEEDS");
    assertThat(flags(PLAIN, "Vyžaduje celkovou rekonstrukci.").get("renovation"))
        .isEqualTo("NEEDS");
    assertThat(flags(PLAIN, "Nutná rekonstrukce střechy.").get("renovation")).isEqualTo("NEEDS");
    assertThat(flags(PLAIN, "Dům je ve špatném technickém stavu.").get("renovation"))
        .isEqualTo("NEEDS");
    assertThat(flags(PLAIN, "Byt v původním stavu.").get("renovation")).isEqualTo("NEEDS");
    assertThat(flags(PLAIN, "Byt po rekonstrukci.").get("renovation")).isEqualTo("DONE");
    assertThat(flags(PLAIN, "Byt po celkové rekonstrukci v roce 2023.").get("renovation"))
        .isEqualTo("DONE");
    assertThat(flags(PLAIN, "Nově zrekonstruovaný byt.").get("renovation")).isEqualTo("DONE");
    assertThat(flags(PLAIN, "Rekonstruovaný dům.").get("renovation")).isEqualTo("DONE");
    assertThat(flags(PLAIN, "Byt 2+kk, světlý.").get("renovation")).isNull();
  }

  @Test
  void whenBothPhrasesAppearTheFirstOneWins() {
    assertThat(flags("Prodej domu k rekonstrukci", "Střecha po rekonstrukci.").get("renovation"))
        .isEqualTo("NEEDS");
    assertThat(flags("Byt po rekonstrukci", "Společné prostory k rekonstrukci.").get("renovation"))
        .isEqualTo("DONE");
  }

  @Test
  void renovationNeverFlagsAProperty() {
    Map<String, Object> r = flags(PLAIN, "Dům k rekonstrukci.");

    assertThat(r.get("flagged")).isEqualTo(false);
    assertThat(names(r)).isEmpty();
  }
}
