package cz.propertytracker.listing;

import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import java.util.Objects;

/**
 * Lifecycle rule 12 (FEAT): merges the {@link BuildingFeatures} of a detail into a stored listing.
 *
 * <ul>
 *   <li>Null never overwrites a stored value.
 *   <li>UNKNOWN fills a stored null but never replaces a stored YES or NO.
 *   <li>Field evidence beats text evidence: a text value never replaces a field value; a field
 *       value replaces a text value. With the same evidence the newer value wins. This holds for
 *       the energy class too, whose evidence is stored since V4 (FIX-B).
 *   <li>The reconstruction year goes with YES: a new YES without a year keeps the stored year, a
 *       text year fills a field YES without one, NO or UNKNOWN clears it.
 *   <li>Raw values are redacted like every free text.
 * </ul>
 *
 * When stored details are reprocessed ({@code recompute}), every value that came from text is read
 * again from scratch (FIX-B): text-evidence heating, insulation, reconstruction and energy class
 * are dropped first, and so is the year of a field YES (it may have come from the text), then the
 * new reading is merged by the rules above. So an improved extractor drops a false match, and field
 * values are re-read from the stored payload.
 */
final class FeatureMerge {

  static final String FIELD = Evidence.FIELD.stored();
  static final String TEXT = Evidence.TEXT.stored();

  private FeatureMerge() {}

  static void apply(StoredListing l, BuildingFeatures f, boolean recompute) {
    if (f == null) {
      return;
    }
    if (recompute) {
      dropTextValues(l);
    }
    heating(l, f);

    Pair insulation =
        answer(
            new Pair(l.insulation, l.insulationEvidence), f.insulation(), f.insulationEvidence());
    l.insulation = insulation.value();
    l.insulationEvidence = insulation.evidence();

    reconstruction(l, f);

    if (f.buildingCondition() != null) {
      l.buildingCondition = f.buildingCondition().name();
      l.buildingConditionRaw = PiiRedactor.redact(f.buildingConditionRaw());
    }
    energyClass(l, f);
  }

  /** Reprocessing: forgets every value that came from text, so the new reading decides it. */
  private static void dropTextValues(StoredListing l) {
    if (TEXT.equals(l.heatingEvidence)) {
      l.heating = null;
      l.heatingRaw = null;
      l.heatingEvidence = null;
    }
    if (TEXT.equals(l.insulationEvidence)) {
      l.insulation = null;
      l.insulationEvidence = null;
    }
    if (TEXT.equals(l.reconstructionEvidence)) {
      l.reconstructed = null;
      l.reconstructionEvidence = null;
    }
    // the year of a field YES may have come from the text: the reading gives it back if it holds
    l.reconstructionYear = null;
    if (TEXT.equals(l.energyClassEvidence)) {
      l.energyClass = null;
      l.energyClassEvidence = null;
    }
  }

  private static void heating(StoredListing l, BuildingFeatures f) {
    if (f.heating() == null) {
      return;
    }
    String evidence = f.heatingEvidence().stored();
    if (FIELD.equals(l.heatingEvidence) && TEXT.equals(evidence)) {
      return;
    }
    l.heating = f.heating().stream().map(Enum::name).toList();
    l.heatingRaw = PiiRedactor.redact(f.heatingRaw());
    l.heatingEvidence = evidence;
  }

  private static void reconstruction(StoredListing l, BuildingFeatures f) {
    Pair stored = new Pair(l.reconstructed, l.reconstructionEvidence);
    Pair merged = answer(stored, f.reconstructed(), f.reconstructionEvidence());
    Integer year = l.reconstructionYear;
    if (!Answer.YES.name().equals(merged.value())) {
      year = null;
    } else if (merged.equals(stored)) {
      // kept (or the same again): a year read now fills a missing one, a text year included
      if (year == null && f.reconstructed() == Answer.YES) {
        year = f.reconstructionYear();
      } else if (f.reconstructed() == Answer.YES
          && f.reconstructionYear() != null
          && Objects.equals(stored.evidence(), f.reconstructionEvidence().stored())) {
        year = f.reconstructionYear();
      }
    } else {
      // replaced by the new YES: its year, else the stored one if that was a YES too
      boolean storedYes = Answer.YES.name().equals(stored.value());
      year = f.reconstructionYear() != null ? f.reconstructionYear() : storedYes ? year : null;
    }
    l.reconstructed = merged.value();
    l.reconstructionEvidence = merged.evidence();
    l.reconstructionYear = year;
  }

  private static void energyClass(StoredListing l, BuildingFeatures f) {
    if (f.energyClass() == null) {
      return;
    }
    String evidence = f.energyClassEvidence().stored();
    if (FIELD.equals(l.energyClassEvidence) && TEXT.equals(evidence)) {
      return;
    }
    l.energyClass = f.energyClass();
    l.energyClassEvidence = evidence;
  }

  /** A stored answer and its evidence (SQL text). */
  record Pair(String value, String evidence) {}

  /** The yes/no merge of the class comment. */
  static Pair answer(Pair stored, Answer observed, Evidence evidence) {
    if (observed == null) {
      return stored;
    }
    if (observed == Answer.UNKNOWN) {
      return stored.value() == null ? new Pair(Answer.UNKNOWN.name(), null) : stored;
    }
    String e = evidence.stored();
    if (FIELD.equals(stored.evidence()) && TEXT.equals(e)) {
      return stored;
    }
    return new Pair(observed.name(), e);
  }
}
