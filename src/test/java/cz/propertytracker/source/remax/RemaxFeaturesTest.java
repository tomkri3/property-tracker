package cz.propertytracker.source.remax;

import static cz.propertytracker.source.common.FeatureStrings.describe;
import static cz.propertytracker.source.common.FeatureStrings.reprocessed;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.net.URI;
import org.junit.jupiter.api.Test;

/**
 * Building features of the RE/MAX detail fixtures: "Stav objektu" and "Energetická náročnost
 * budovy" from the parameter table, heating, insulation and reconstruction from the description (no
 * saved page has a heating row; "Plyn: Plynovod" is the gas connection, not heating).
 */
class RemaxFeaturesTest {

  final RemaxAdapter adapter = new RemaxAdapter(URI.create(RemaxDetailTest.BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(RemaxDetailTest.ACTIVE_URL, "remax", "detail-active-900124.html")
          .on(RemaxDetailTest.RESERVED_URL, "remax", "detail-reserved-900112.html")
          .on(RemaxDetailTest.SOLD_URL, "remax", "detail-sold-900103.html");

  ListingDetail detail(String url) {
    String id = RemaxFields.idFromDetailPath(URI.create(url).getPath());
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, id, url, PropertyType.FLAT), TestCrawlContext.of(http));
    return switch (r) {
      case DetailResult.Active a -> a.detail();
      case DetailResult.Sold s -> s.detail();
      default -> throw new AssertionError("unexpected " + r);
    };
  }

  @Test
  void activeFlat() {
    ListingDetail d = detail(RemaxDetailTest.ACTIVE_URL);
    // "Byt prošel v roce 2016 kompletní a vkusnou rekonstrukcí", "je kompletně zateplený",
    // Stav objektu "Velmi dobrý", Energetická náročnost budovy "C"
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=- | insulation=YES/text | reconstructed=YES 2016/text"
                + " | condition=VERY_GOOD 'Velmi dobrý' | energy=C");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void reservedFlat() {
    ListingDetail d = detail(RemaxDetailTest.RESERVED_URL);
    // "prošel kompletní rekonstrukcí", "Kuchyně prošla rekonstrukcí v roce 2025"; the bioethanol
    // fireplace ("bez přikládání dřeva") is no heating type; no energy row
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=- | insulation=UNKNOWN | reconstructed=YES 2025/text"
                + " | condition=VERY_GOOD 'Velmi dobrý' | energy=-");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void soldFlatStillHasItsFeatures() {
    ListingDetail d = detail(RemaxDetailTest.SOLD_URL);
    // "prošel částečnou rekonstrukcí"; "Elektřina a plyn se hradí samostatně" is no heating
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=- | insulation=UNKNOWN | reconstructed=YES/text"
                + " | condition=VERY_GOOD 'Velmi dobrý' | energy=-");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void aHeatingRowIsReadWhenPresent() {
    var f =
        adapter.buildingFeatures(
            "{\"params\": {\"Topení\": \"Ústřední - plynové\", \"Plyn\": \"Plynovod\","
                + " \"Rok rekonstrukce\": \"2012\"}}",
            null,
            null);
    assertThat(f.heating()).containsExactly(Heating.GAS);
    assertThat(f.heatingRaw()).isEqualTo("Ústřední - plynové");
    assertThat(f.heatingEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.reconstructionYear()).isEqualTo(2012);
  }
}
