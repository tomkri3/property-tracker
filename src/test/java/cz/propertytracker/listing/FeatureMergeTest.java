package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@link FeatureMerge}: rule 12 and reprocessing from scratch (FIX-B). */
class FeatureMergeTest {

  final StoredListing l = new StoredListing();

  /** R1: a year read from text on a field YES survived reprocessing with a fixed extractor. */
  @Test
  void reprocessingDropsATextYearOnAFieldYes() {
    // what the old extractor read from "Stav budovy: po rekonstrukci" + "pozemek 2000 m2"
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder().reconstructed(Answer.YES, 2000, Evidence.FIELD).build(),
        false);
    assertThat(l.reconstructionYear).isEqualTo(2000);

    FeatureMerge.apply(
        l,
        BuildingFeatures.builder().reconstructed(Answer.YES, null, Evidence.FIELD).build(),
        true);

    assertThat(l.reconstructed).isEqualTo("YES");
    assertThat(l.reconstructionEvidence).isEqualTo("field");
    assertThat(l.reconstructionYear).isNull();
  }

  @Test
  void reprocessingKeepsAYearTheReadingGivesAgain() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder().reconstructed(Answer.YES, 2019, Evidence.FIELD).build(),
        false);
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder().reconstructed(Answer.YES, 2019, Evidence.FIELD).build(),
        true);
    assertThat(l.reconstructionYear).isEqualTo(2019);
  }

  /** R1: an energy class read from text had no evidence, so reprocessing could never drop it. */
  @Test
  void reprocessingDropsATextEnergyClass() {
    FeatureMerge.apply(l, BuildingFeatureExtractor.fromText("Energetický průkaz: A"), false);
    assertThat(l.energyClass).isEqualTo("A");
    assertThat(l.energyClassEvidence).isEqualTo("text");

    FeatureMerge.apply(l, BuildingFeatureExtractor.fromText("Energetický průkaz: Ano"), true);

    assertThat(l.energyClass).isNull();
    assertThat(l.energyClassEvidence).isNull();
  }

  @Test
  void aTextEnergyClassNeverReplacesAFieldOneAFieldOneReplacesText() {
    FeatureMerge.apply(
        l, BuildingFeatures.builder().energyClass("B", Evidence.TEXT).build(), false);
    FeatureMerge.apply(l, BuildingFeatures.builder().energyClass("C").build(), false);
    assertThat(l.energyClass).isEqualTo("C");
    assertThat(l.energyClassEvidence).isEqualTo("field");

    FeatureMerge.apply(
        l, BuildingFeatures.builder().energyClass("G", Evidence.TEXT).build(), false);
    assertThat(l.energyClass).isEqualTo("C");
    assertThat(l.energyClassEvidence).isEqualTo("field");

    // reprocessing re-reads text values only: a field class the reading does not give stays
    FeatureMerge.apply(l, BuildingFeatures.none(), true);
    assertThat(l.energyClass).isEqualTo("C");
  }

  @Test
  void reprocessingRecomputesEveryTextValueFromScratch() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .heating(Set.of(Heating.GAS), "plynový sporák", Evidence.TEXT)
            .insulation(Answer.YES, Evidence.TEXT)
            .reconstructed(Answer.YES, 2027, Evidence.TEXT)
            .build(),
        false);

    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .heating(Set.of(Heating.SOLID_FUEL), "kotel na tuhá paliva", Evidence.TEXT)
            .insulation(Answer.UNKNOWN, null)
            .reconstructed(Answer.UNKNOWN, null, null)
            .build(),
        true);

    assertThat(l.heating).isEqualTo(List.of("SOLID_FUEL"));
    assertThat(l.heatingRaw).isEqualTo("kotel na tuhá paliva");
    assertThat(l.insulation).isEqualTo("UNKNOWN");
    assertThat(l.insulationEvidence).isNull();
    assertThat(l.reconstructed).isEqualTo("UNKNOWN");
    assertThat(l.reconstructionYear).isNull();
  }

  @Test
  void reprocessingKeepsFieldValuesTheReadingDoesNotGive() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .heating(Set.of(Heating.DISTRICT), "ústřední - dálkové", Evidence.FIELD)
            .insulation(Answer.YES, Evidence.FIELD)
            .build(),
        false);
    FeatureMerge.apply(l, BuildingFeatures.none(), true);
    assertThat(l.heating).isEqualTo(List.of("DISTRICT"));
    assertThat(l.heatingEvidence).isEqualTo("field");
    assertThat(l.insulation).isEqualTo("YES");
  }

  /**
   * FIX-C: what the FIX-B extractor stored from an outbuilding ("zateplená hospodářská budova") and
   * a construction year ("postaven v roce 1919 … prošel několika rekonstrukcemi") goes when the
   * stored text is read again.
   */
  @Test
  void reprocessingDropsARejectedTextYesAndAConstructionYear() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .insulation(Answer.YES, Evidence.TEXT)
            .reconstructed(Answer.YES, 1919, Evidence.TEXT)
            .build(),
        false);

    FeatureMerge.apply(
        l,
        BuildingFeatureExtractor.fromText(
            "Prodej domu",
            "Dům byl postaven v roce 1919 a v průběhu let prošel několika rekonstrukcemi. "
                + "U domu je studna a zateplená hospodářská budova."),
        true);

    assertThat(l.insulation).isEqualTo("UNKNOWN");
    assertThat(l.insulationEvidence).isNull();
    assertThat(l.reconstructed).isEqualTo("YES");
    assertThat(l.reconstructionEvidence).isEqualTo("text");
    assertThat(l.reconstructionYear).isNull();
  }

  /** FIX-C: a text YES about a public place goes; so does a "yes" a whole "no" beats. */
  @Test
  void reprocessingDropsAYesAboutAnotherObjectAndAPartialYes() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .insulation(Answer.YES, Evidence.TEXT)
            .reconstructed(Answer.YES, null, Evidence.TEXT)
            .build(),
        false);

    FeatureMerge.apply(
        l,
        BuildingFeatureExtractor.fromText(
            "Prodej domu",
            "V nedalekém parku je zrekonstruovaný aquapark. Dům není zateplený, pouze jedna "
                + "místnost v podkroví má zateplení."),
        true);

    assertThat(l.reconstructed).isEqualTo("UNKNOWN");
    assertThat(l.reconstructionEvidence).isNull();
    assertThat(l.insulation).isEqualTo("NO");
    assertThat(l.insulationEvidence).isEqualTo("text");
  }

  /**
   * FIX-C: bezrealitky CENTRAL, stored as OTHER before, is CENTRAL or the source the text names.
   */
  @Test
  void reprocessingReplacesAFieldOtherByCentralOrItsSource() {
    FeatureMerge.apply(
        l,
        BuildingFeatures.builder()
            .heating(Set.of(Heating.OTHER), "CENTRAL", Evidence.FIELD)
            .build(),
        false);

    FeatureMerge.apply(
        l,
        BuildingFeatureExtractor.extract(
            new BuildingFeatureExtractor.Fields().heating("CENTRAL"), "Pěkný byt."),
        true);
    assertThat(l.heating).isEqualTo(List.of("CENTRAL"));
    assertThat(l.heatingEvidence).isEqualTo("field");

    FeatureMerge.apply(
        l,
        BuildingFeatureExtractor.extract(
            new BuildingFeatureExtractor.Fields().heating("CENTRAL"), "Dálkové vytápění."),
        true);
    assertThat(l.heating).isEqualTo(List.of("DISTRICT"));
    assertThat(l.heatingRaw).isEqualTo("CENTRAL, Dálkové vytápění");
  }

  @Test
  void anEnergyClassNeedsItsEvidence() {
    assertThat(BuildingFeatures.builder().energyClass("c").build().energyClassEvidence())
        .isEqualTo(Evidence.FIELD);
    assertThat(BuildingFeatures.builder().energyClass(null, Evidence.TEXT).build())
        .isEqualTo(BuildingFeatures.none());
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> BuildingFeatures.builder().energyClass("C", null).build())
        .isInstanceOf(IllegalArgumentException.class);
  }
}
