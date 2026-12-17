package cz.propertytracker.source.idnes;

import static cz.propertytracker.source.common.FeatureStrings.describe;
import static cz.propertytracker.source.common.FeatureStrings.reprocessed;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.net.URI;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Building features of the idnes detail fixtures: "Topení", "Stav budovy" / "Stav bytu",
 * "Rekonstrukce" and "PENB" from the parameter table, the rest from the description.
 */
class IdnesFeaturesTest {

  final IdnesAdapter adapter = new IdnesAdapter(URI.create(IdnesDetailTest.BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(IdnesDetailTest.FLAT_URL, "idnes", "detail_flat.html")
          .on(IdnesDetailTest.DISCOUNT_URL, "idnes", "detail_flat_discount.html")
          .on(IdnesDetailTest.RESERVED_URL, "idnes", "detail_flat_reserved.html")
          .on(IdnesDetailTest.HOUSE_URL, "idnes", "detail_house.html")
          .on(IdnesDetailTest.CHATA_URL, "idnes", "detail_house_onrequest.html");

  ListingDetail detail(String url, PropertyType type) {
    String id = IdnesFields.idFromDetailPath(URI.create(url).getPath());
    DetailResult r =
        adapter.fetchDetail(new ListingRef(7, id, url, type), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = ';',
      quoteCharacter = '"',
      value = {
        // Stav budovy "dobrý stav", Stav bytu "před rekonstrukcí", PENB "G (vyhl. č. 264/2020 Sb.)"
        "FLAT_URL     ; FLAT  ; heating=- | insulation=UNKNOWN | reconstructed=NO/field"
            + " | condition=GOOD 'dobrý stav' | energy=G",
        // only Stav bytu "velmi dobrý stav"; PENB F
        "DISCOUNT_URL ; FLAT  ; heating=- | insulation=UNKNOWN | reconstructed=UNKNOWN"
            + " | condition=VERY_GOOD 'velmi dobrý stav' | energy=F",
        // Topení "ústřední - dálkové", Stav bytu "novostavba", PENB B
        "RESERVED_URL ; FLAT  ; heating=DISTRICT/field 'ústřední - dálkové' | insulation=UNKNOWN"
            + " | reconstructed=UNKNOWN | condition=NEW_BUILD 'novostavba' | energy=B",
        // Topení "ústřední - dálkové", Stav budovy "po rekonstrukci", Rekonstrukce "2025", PENB C
        "HOUSE_URL    ; HOUSE ; heating=DISTRICT/field 'ústřední - dálkové' | insulation=UNKNOWN"
            + " | reconstructed=YES 2025/field | condition=AFTER_RECONSTRUCTION 'po rekonstrukci'"
            + " | energy=C",
        // a chata: Stav budovy "udržovaný", PENB G; "s kamny" is no heating type
        "CHATA_URL    ; HOUSE ; heating=- | insulation=UNKNOWN | reconstructed=UNKNOWN"
            + " | condition=GOOD 'udržovaný' | energy=G",
      })
  void featuresOfTheFixtures(String fixture, PropertyType type, String expected) throws Exception {
    String url = (String) IdnesDetailTest.class.getDeclaredField(fixture).get(null);
    ListingDetail d = detail(url, type);
    assertThat(describe(d.features())).isEqualTo(expected);
    // the reprocessing of the stored payload and description gives the same
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }
}
