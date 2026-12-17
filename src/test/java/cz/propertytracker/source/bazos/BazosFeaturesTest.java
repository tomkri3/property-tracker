package cz.propertytracker.source.bazos;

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

/** Building features of the bazos detail fixtures: title and description only. */
class BazosFeaturesTest {

  final BazosAdapter adapter = new BazosAdapter(URI.create(BazosDetailTest.BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(BazosDetailTest.FLAT_URL, "bazos", "detail_900000025.html")
          .on(BazosDetailTest.HOUSE_URL, "bazos", "detail_900000014.html")
          .on(BazosDetailTest.EXPIRED_URL, "bazos", "detail_900000001.html");

  @ParameterizedTest(name = "{1}")
  @CsvSource(
      delimiter = ';',
      quoteCharacter = '"',
      value = {
        // "Koupelna a wc po rekonstrukci, zbytek bytu v původním stavu. Barák je zateplený, …
        // Energetická náročnost budovy C."
        "FLAT_URL    ; 900000025 ; FLAT  ; heating=- | insulation=YES/text"
            + " | reconstructed=YES/text | condition=- | energy=C",
        // "vytápění zemním plynem i kotlem na tuhá paliva", "Ihned k nastěhování nebo k
        // rekonstrukci dle Vašich představ."
        "HOUSE_URL   ; 900000014 ; HOUSE ; heating=GAS SOLID_FUEL/text 'vytápění zemním plynem,"
            + " tuhá paliva' | insulation=UNKNOWN | reconstructed=NO/text | condition=-"
            + " | energy=-",
        // "před osmi lety rekonstruovaný", "(nová plastová okna, fasáda, zateplení, …)",
        // "Energetický štítek: G"
        "EXPIRED_URL ; 900000001 ; FLAT  ; heating=- | insulation=YES/text"
            + " | reconstructed=YES/text | condition=- | energy=G",
      })
  void featuresOfTheFixtures(String fixture, String id, PropertyType type, String expected)
      throws Exception {
    String url = (String) BazosDetailTest.class.getDeclaredField(fixture).get(null);
    DetailResult r =
        adapter.fetchDetail(new ListingRef(7, id, url, type), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    ListingDetail d = ((DetailResult.Active) r).detail();
    assertThat(describe(d.features())).isEqualTo(expected);
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }
}
