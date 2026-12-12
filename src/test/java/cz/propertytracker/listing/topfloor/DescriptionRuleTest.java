package cz.propertytracker.listing.topfloor;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lifecycle rule 11, description part: the phrase table, negatives and the order of the rules. */
class DescriptionRuleTest {

  final TopFloorClassifier classifier = TopFloorClassifier.standard();

  TopFloor withText(Integer floor, Integer total, String description) {
    return classifier
        .classify(PropertyType.FLAT, new TopFloorInput(floor, total, description))
        .orElseThrow();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Byt se nachází v posledním patře cihlového domu.",
        "Byt je v posledním podlaží s výtahem.",
        "BYT V POSLEDNÍM PATŘE, KLIDNÁ LOKALITA",
        "byt v poslednim patre, bez diakritiky",
        "Nabízíme byt v posledním 4. patře panelového domu.",
        "Byt v posledním (5.) podlaží.",
        "Jednotka v posledním NP domu.",
        "Byt leží v nejvyšším patře domu.",
        "Prostorný byt v nejvyšším podlaží.",
        "Patro: nejvyšší patro, výtah.",
        "Nabízíme k prodeji podkrovní byt 3+kk.",
        "Prodej podkrovního bytu s krbem.",
        "Střešní byt s terasou a výhledem.",
        "Krásný půdní byt po rekonstrukci.",
        "Byt v podkroví cihlového domu.",
        "Tento byt je v podkroví.",
        "Luxusní Penthouse s terasou.",
        "PENTHOUSE 4+kk",
        "Dům není zateplen. Byt v posledním patře má nová okna.",
        "Byt v posledním\npatře, orientace na jih.",
      })
  void aTopFloorPhraseGivesYesFromText(String description) {
    assertThat(withText(3, null, description))
        .isEqualTo(new TopFloor(TopFloor.Value.YES, TopFloor.TEXT));
    assertThat(withText(null, 6, description))
        .isEqualTo(new TopFloor(TopFloor.Value.YES, TopFloor.TEXT));
    assertThat(withText(null, null, description).storedEvidence()).isEqualTo("text");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Podkroví domu je nevyužité.",
        "Půdní prostor nad bytem je společný.",
        "Byt se nachází v předposledním patře.",
        "Byt se nenachází v posledním patře.",
        "Byt není v posledním patře, ale ve třetím.",
        "Nejedná se o podkrovní byt.",
        "Není to penthouse, ale prostorný byt.",
        "Výtah jezdí až do posledního patra.",
        "Byt ve 3. patře z 5.",
        "Střešní terasa je společná pro všechny byty.",
        "Střešní okna v obývacím pokoji.",
        "Podkrovní prostory k vestavbě.",
        "V domě jsou i podkrovní byty.",
        "Nejvyšší kvalita provedení.",
        "Byt v přízemí, posledním majitelem byl...",
        "Superpenthousenot is no word; spenthouse neither.",
      })
  void otherTextStaysUnknown(String description) {
    assertThat(withText(3, null, description)).isEqualTo(TopFloor.UNKNOWN);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"   ", "\n"})
  void noDescriptionIsUnknown(String description) {
    assertThat(withText(null, null, description)).isEqualTo(TopFloor.UNKNOWN);
  }

  @Test
  void theFieldsWinWhenBothNumbersAreKnown() {
    assertThat(withText(3, 8, "Podkrovní byt v posledním patře."))
        .isEqualTo(new TopFloor(TopFloor.Value.NO, TopFloor.FIELDS));
    assertThat(withText(8, 8, "Byt ve třetím patře."))
        .isEqualTo(new TopFloor(TopFloor.Value.YES, TopFloor.FIELDS));
  }

  @Test
  void anInconsistentFloorStaysInconsistentWhateverTheText() {
    TopFloor t = withText(9, 8, "Podkrovní byt.");
    assertThat(t.value()).isEqualTo(TopFloor.Value.UNKNOWN);
    assertThat(t.storedEvidence()).isEqualTo(TopFloor.INCONSISTENT);
  }

  @Test
  void onlyFlats() {
    assertThat(
            classifier.classify(
                PropertyType.HOUSE, new TopFloorInput(null, null, "Podkrovní byt v domě.")))
        .isEmpty();
  }

  @Test
  void theStandardClassifierAsksFieldsThenDescription() {
    assertThat(classifier.rules())
        .hasExactlyElementsOfTypes(FieldsRule.class, DescriptionRule.class);
  }
}
