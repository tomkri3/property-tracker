package cz.propertytracker.listing.topfloor;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TopFloorClassifierTest {

  final TopFloorClassifier classifier = TopFloorClassifier.fieldsOnly();

  TopFloor flat(Integer floor, Integer total) {
    return classifier
        .classify(PropertyType.FLAT, new TopFloorInput(floor, total, null))
        .orElseThrow();
  }

  @Test
  void fieldsRule() {
    assertThat(flat(8, 8)).isEqualTo(new TopFloor(TopFloor.Value.YES, TopFloor.FIELDS));
    assertThat(flat(1, 1)).isEqualTo(new TopFloor(TopFloor.Value.YES, TopFloor.FIELDS));
    assertThat(flat(3, 8)).isEqualTo(new TopFloor(TopFloor.Value.NO, TopFloor.FIELDS));
    assertThat(flat(0, 4)).isEqualTo(new TopFloor(TopFloor.Value.NO, TopFloor.FIELDS));
  }

  @Test
  void aFloorAboveTheBuildingIsInconsistent() {
    TopFloor t = flat(9, 8);
    assertThat(t.value()).isEqualTo(TopFloor.Value.UNKNOWN);
    assertThat(t.evidence()).isEqualTo(TopFloor.INCONSISTENT);
    assertThat(t.storedEvidence()).isEqualTo(TopFloor.INCONSISTENT);
  }

  @Test
  void aMissingNumberIsUnknown() {
    assertThat(flat(3, null)).isEqualTo(TopFloor.UNKNOWN);
    assertThat(flat(null, 5)).isEqualTo(TopFloor.UNKNOWN);
    assertThat(flat(null, null)).isEqualTo(TopFloor.UNKNOWN);
  }

  @Test
  void onlyFlats() {
    assertThat(classifier.classify(PropertyType.HOUSE, new TopFloorInput(2, 2, null))).isEmpty();
    assertThat(classifier.classify(PropertyType.UNKNOWN, new TopFloorInput(2, 2, null))).isEmpty();
  }

  @Test
  void aFurtherRuleDecidesWhenTheFieldsCannot() {
    TopFloorRule phrase =
        in ->
            in.description() != null && in.description().contains("v posledním patře")
                ? Optional.of(new TopFloor(TopFloor.Value.YES, TopFloor.TEXT))
                : Optional.empty();
    TopFloorClassifier extended = classifier.withRule(phrase);
    assertThat(extended.rules()).hasSize(2);
    assertThat(
            extended.classify(
                PropertyType.FLAT, new TopFloorInput(3, null, "Byt v posledním patře.")))
        .contains(new TopFloor(TopFloor.Value.YES, TopFloor.TEXT));
    // the fields win when both numbers are known
    assertThat(extended.classify(PropertyType.FLAT, new TopFloorInput(3, 8, "v posledním patře")))
        .contains(new TopFloor(TopFloor.Value.NO, TopFloor.FIELDS));
    assertThat(classifier.rules()).hasSize(1);
  }
}
