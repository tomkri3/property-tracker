package cz.propertytracker.source.bezrealitky;

import static cz.propertytracker.source.common.FeatureStrings.describe;
import static cz.propertytracker.source.common.FeatureStrings.reprocessed;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Condition;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.net.URI;
import org.junit.jupiter.api.Test;

/**
 * Building features of the bezrealitky detail fixtures: {@code condition} and {@code penb} are set
 * on both saved pages, {@code heating} and {@code reconstruction} are null, so those come from the
 * description.
 */
class BezrealitkyFeaturesTest {

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create(BezrealitkyDetailTest.BASE));
  final FakeHttpSession http =
      new FakeHttpSession()
          .on(BezrealitkyDetailTest.OSTRAVA_URL, "bezrealitky", "detail_9000033.html")
          .on(BezrealitkyDetailTest.PRAHA_URL, "bezrealitky", "detail_9000036.html");

  ListingDetail detail(String id, String url) {
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, id, url, PropertyType.FLAT), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  @Test
  void ostravaFlatHasConditionAndPenbFields() {
    ListingDetail d = detail("9000033", BezrealitkyDetailTest.OSTRAVA_URL);
    // condition "VERY_GOOD", penb "C", heating null, reconstruction null
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=- | insulation=UNKNOWN | reconstructed=UNKNOWN"
                + " | condition=VERY_GOOD 'VERY_GOOD' | energy=C");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void prahaFlatAddsHeatingAndReconstructionFromTheDescription() {
    ListingDetail d = detail("9000036", BezrealitkyDetailTest.PRAHA_URL);
    // "Byt je vytápěn centrálním / dálkovým topením", "Byt prošel kompletní rekonstrukcí"
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=DISTRICT/text 'vytápěn centrálním / dálkovým topením'"
                + " | insulation=UNKNOWN | reconstructed=YES/text"
                + " | condition=VERY_GOOD 'VERY_GOOD' | energy=C");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void advertFieldsWhenTheSiteSetsThem() {
    String payload =
        """
        {"heating": ["Plynový kotel", "Krbová kamna"], "reconstruction": 2018,
         "condition": "AFTER_RECONSTRUCTION", "penb": "B", "lowEnergy": true}
        """;
    var f = adapter.buildingFeatures(payload, "Prodej domu", "Dům není zateplený.");
    assertThat(f.heating()).containsExactly(Heating.GAS, Heating.SOLID_FUEL);
    assertThat(f.heatingRaw()).isEqualTo("Plynový kotel, Krbová kamna");
    assertThat(f.heatingEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.reconstructed()).isEqualTo(Answer.YES);
    assertThat(f.reconstructionYear()).isEqualTo(2018);
    assertThat(f.reconstructionEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.buildingCondition()).isEqualTo(Condition.AFTER_RECONSTRUCTION);
    assertThat(f.energyClass()).isEqualTo("B");
    // lowEnergy is a field and beats the text
    assertThat(f.insulation()).isEqualTo(Answer.YES);
    assertThat(f.insulationEvidence()).isEqualTo(Evidence.FIELD);
  }
}
