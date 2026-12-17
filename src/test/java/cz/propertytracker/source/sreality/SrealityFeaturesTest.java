package cz.propertytracker.source.sreality;

import static cz.propertytracker.source.common.FeatureStrings.describe;
import static cz.propertytracker.source.common.FeatureStrings.reprocessed;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_ID;
import static cz.propertytracker.source.sreality.SrealityFixtures.DETAIL_URL;
import static cz.propertytracker.source.sreality.SrealityFixtures.detailUri;
import static cz.propertytracker.source.sreality.SrealityFixtures.edited;
import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import java.net.URI;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * Building features of the sreality detail fixture: {@code heating_source_set}, {@code
 * heating_element_set}, {@code building_condition}, {@code energy_efficiency_rating_cb}, {@code
 * reconstruction_year} and {@code low_energy}, then the description.
 */
class SrealityFeaturesTest {

  final SrealityAdapter adapter = new SrealityAdapter(URI.create(SrealityFixtures.BASE));

  ListingDetail detail(FakeHttpSession http) {
    DetailResult r =
        adapter.fetchDetail(
            new ListingRef(7, DETAIL_ID, DETAIL_URL, PropertyType.FLAT), TestCrawlContext.of(http));
    assertThat(r).isInstanceOf(DetailResult.Active.class);
    return ((DetailResult.Active) r).detail();
  }

  @Test
  void theDetailFixture() {
    ListingDetail d =
        detail(
            new FakeHttpSession().on(detailUri(DETAIL_ID), "sreality", "detail_9000000006.json"));
    // heating_source_set "Tepelné čerpadlo", heating_element_set "Podlahové vytápění",
    // building_condition "Novostavba", "B - Velmi úsporná", "moderní nízkoenergetickou bytovou
    // jednotku" in the description (low_energy is false)
    assertThat(describe(d.features()))
        .isEqualTo(
            "heating=HEAT_PUMP/field 'Tepelné čerpadlo, Podlahové vytápění'"
                + " | insulation=YES/text | reconstructed=UNKNOWN"
                + " | condition=NEW_BUILD 'Novostavba' | energy=B");
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }

  @Test
  void reconstructionYearAndLowEnergyAreFields() {
    ListingDetail d =
        detail(
            new FakeHttpSession()
                .on(
                    detailUri(DETAIL_ID),
                    edited(
                        "detail_9000000006.json",
                        root -> {
                          ObjectNode result = (ObjectNode) root.get("result");
                          result.put("reconstruction_year", 2014);
                          result.put("low_energy", true);
                          ObjectNode condition = result.putObject("building_condition");
                          condition.put("name", "Po rekonstrukci");
                          condition.put("value", 9);
                        })));
    assertThat(d.features().reconstructed()).isEqualTo(Answer.YES);
    assertThat(d.features().reconstructionYear()).isEqualTo(2014);
    assertThat(d.features().reconstructionEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(d.features().insulation()).isEqualTo(Answer.YES);
    assertThat(d.features().insulationEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(reprocessed(adapter, d)).isEqualTo(d.features());
  }
}
