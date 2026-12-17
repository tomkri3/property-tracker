package cz.propertytracker.source;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a detail page says about the building: heating, insulation, reconstruction, condition and
 * energy class (FEAT). Every component is optional; {@code null} means "not observed" and never
 * overwrites a stored value. {@link Answer#UNKNOWN} means "looked, found nothing": it fills a
 * stored null but never replaces a stored YES or NO.
 *
 * <p>Evidence says where a value came from: {@link Evidence#FIELD} (a structured field of the
 * source) beats {@link Evidence#TEXT} (a phrase in the title or description). The raw values are
 * the source's own field text (or, for heating from text, the matched phrases); never personal
 * data.
 *
 * @param heating normalised heating categories (multi-label); null = not observed, never empty
 * @param heatingRaw the source's heating value(s), or the matched phrases for text evidence
 * @param heatingEvidence FIELD or TEXT; required with {@code heating}, else null
 * @param insulation YES (insulated, also partly), NO, UNKNOWN; null = not observed
 * @param insulationEvidence FIELD or TEXT with YES or NO, else null
 * @param reconstructed YES (any reconstruction, also partial), NO, UNKNOWN; null = not observed
 * @param reconstructionYear the (latest) reconstruction year, only with YES
 * @param reconstructionEvidence FIELD or TEXT with YES or NO, else null
 * @param buildingCondition normalised condition of the building (or of the unit if the source has
 *     no building condition)
 * @param buildingConditionRaw the source's condition value
 * @param energyClass PENB class, one letter {@code A}–{@code G}
 * @param energyClassEvidence FIELD or TEXT; required with {@code energyClass}, else null (FIX-B)
 */
public record BuildingFeatures(
    Set<Heating> heating,
    String heatingRaw,
    Evidence heatingEvidence,
    Answer insulation,
    Evidence insulationEvidence,
    Answer reconstructed,
    Integer reconstructionYear,
    Evidence reconstructionEvidence,
    Condition buildingCondition,
    String buildingConditionRaw,
    String energyClass,
    Evidence energyClassEvidence) {

  /**
   * Normalised heating categories; the SQL column {@code listing.heating} holds their names. {@link
   * #CENTRAL} is central heating whose fuel is not known (FIX-C, V5): it is given only when no fuel
   * or source is known.
   */
  public enum Heating {
    GAS,
    ELECTRIC,
    HEAT_PUMP,
    SOLID_FUEL,
    DISTRICT,
    SOLAR,
    CENTRAL,
    OTHER
  }

  /** A yes/no feature; UNKNOWN = the page was read but says nothing. */
  public enum Answer {
    YES,
    NO,
    UNKNOWN
  }

  /** Where a value came from; stored lower case ({@code field}, {@code text}). */
  public enum Evidence {
    FIELD,
    TEXT;

    /** The stored form: {@code field} or {@code text}. */
    public String stored() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** Normalised building condition. */
  public enum Condition {
    NEW_BUILD,
    VERY_GOOD,
    GOOD,
    AFTER_RECONSTRUCTION,
    BEFORE_RECONSTRUCTION,
    NEEDS_WORK,
    UNDER_CONSTRUCTION,
    DEMOLITION,
    OTHER
  }

  /** One PENB class letter. The same rule is a CHECK constraint on {@code listing}. */
  public static final Pattern ENERGY_CLASS = Pattern.compile("[A-G]");

  /** Longest raw value kept; longer ones are cut. */
  public static final int MAX_RAW_LENGTH = 200;

  /** Earliest and latest accepted reconstruction year. */
  public static final int MIN_YEAR = 1800;

  public static final int MAX_YEAR = 2100;

  private static final BuildingFeatures NONE =
      new BuildingFeatures(null, null, null, null, null, null, null, null, null, null, null, null);

  public BuildingFeatures {
    heating =
        heating == null || heating.isEmpty()
            ? null
            : Collections.unmodifiableSet(EnumSet.copyOf(heating));
    heatingRaw = raw(heatingRaw);
    if ((heating == null) != (heatingEvidence == null)) {
      throw new IllegalArgumentException("heating and heatingEvidence go together");
    }
    if (heating == null && heatingRaw != null) {
      throw new IllegalArgumentException("heatingRaw without heating");
    }
    requireEvidence(insulation, insulationEvidence, "insulation");
    requireEvidence(reconstructed, reconstructionEvidence, "reconstructed");
    if (reconstructionYear != null) {
      if (reconstructed != Answer.YES) {
        throw new IllegalArgumentException("reconstructionYear only with reconstructed YES");
      }
      if (reconstructionYear < MIN_YEAR || reconstructionYear > MAX_YEAR) {
        throw new IllegalArgumentException("implausible reconstructionYear " + reconstructionYear);
      }
    }
    buildingConditionRaw = raw(buildingConditionRaw);
    if (buildingCondition == null && buildingConditionRaw != null) {
      throw new IllegalArgumentException("buildingConditionRaw without buildingCondition");
    }
    if (energyClass != null) {
      energyClass = energyClass.strip().toUpperCase(Locale.ROOT);
      if (energyClass.isEmpty()) {
        energyClass = null;
      } else if (!ENERGY_CLASS.matcher(energyClass).matches()) {
        throw new IllegalArgumentException("energyClass must be A-G, got " + energyClass);
      }
    }
    if (energyClass == null) {
      energyClassEvidence = null;
    } else if (energyClassEvidence == null) {
      throw new IllegalArgumentException("energyClass needs its evidence");
    }
  }

  /** Nothing observed. */
  public static BuildingFeatures none() {
    return NONE;
  }

  /** A builder with every component null. */
  public static Builder builder() {
    return new Builder();
  }

  /** A builder starting from these values. */
  public Builder toBuilder() {
    Builder b = new Builder();
    b.heating = heating;
    b.heatingRaw = heatingRaw;
    b.heatingEvidence = heatingEvidence;
    b.insulation = insulation;
    b.insulationEvidence = insulationEvidence;
    b.reconstructed = reconstructed;
    b.reconstructionYear = reconstructionYear;
    b.reconstructionEvidence = reconstructionEvidence;
    b.buildingCondition = buildingCondition;
    b.buildingConditionRaw = buildingConditionRaw;
    b.energyClass = energyClass;
    b.energyClassEvidence = energyClassEvidence;
    return b;
  }

  /** True if nothing was observed (every component null). */
  public boolean isEmpty() {
    return equals(NONE);
  }

  private static void requireEvidence(Answer value, Evidence evidence, String name) {
    boolean known = value == Answer.YES || value == Answer.NO;
    if (known != (evidence != null)) {
      throw new IllegalArgumentException(
          name + " " + value + " needs evidence exactly when it is YES or NO");
    }
  }

  private static String raw(String s) {
    if (s == null) {
      return null;
    }
    String t = s.strip();
    if (t.isEmpty()) {
      return null;
    }
    return t.length() <= MAX_RAW_LENGTH ? t : t.substring(0, MAX_RAW_LENGTH).strip();
  }

  /** Fluent construction; {@link #build()} validates. */
  public static final class Builder {
    private Set<Heating> heating;
    private String heatingRaw;
    private Evidence heatingEvidence;
    private Answer insulation;
    private Evidence insulationEvidence;
    private Answer reconstructed;
    private Integer reconstructionYear;
    private Evidence reconstructionEvidence;
    private Condition buildingCondition;
    private String buildingConditionRaw;
    private String energyClass;
    private Evidence energyClassEvidence;

    private Builder() {}

    /** Heating categories, the raw value(s) and their evidence (an empty set clears all three). */
    public Builder heating(Collection<Heating> categories, String raw, Evidence evidence) {
      if (categories == null || categories.isEmpty()) {
        this.heating = null;
        this.heatingRaw = null;
        this.heatingEvidence = null;
      } else {
        this.heating = EnumSet.copyOf(categories);
        this.heatingRaw = raw;
        this.heatingEvidence = evidence;
      }
      return this;
    }

    public Builder insulation(Answer value, Evidence evidence) {
      this.insulation = value;
      this.insulationEvidence = evidence;
      return this;
    }

    public Builder reconstructed(Answer value, Integer year, Evidence evidence) {
      this.reconstructed = value;
      this.reconstructionYear = year;
      this.reconstructionEvidence = evidence;
      return this;
    }

    public Builder condition(Condition value, String raw) {
      this.buildingCondition = value;
      this.buildingConditionRaw = raw;
      return this;
    }

    /** A PENB class read from a field (evidence FIELD). */
    public Builder energyClass(String value) {
      return energyClass(value, Evidence.FIELD);
    }

    /** A PENB class and where it came from. */
    public Builder energyClass(String value, Evidence evidence) {
      this.energyClass = value;
      this.energyClassEvidence = evidence;
      return this;
    }

    public BuildingFeatures build() {
      return new BuildingFeatures(
          heating,
          heatingRaw,
          heatingEvidence,
          insulation,
          insulationEvidence,
          reconstructed,
          reconstructionYear,
          reconstructionEvidence,
          buildingCondition,
          buildingConditionRaw,
          energyClass,
          energyClassEvidence);
    }
  }
}
