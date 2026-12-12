package cz.propertytracker.listing.topfloor;

import java.util.Objects;

/**
 * Result of {@link TopFloorClassifier}.
 *
 * @param value YES, NO or UNKNOWN
 * @param evidence {@link #FIELDS} or {@link #TEXT} for YES/NO; for UNKNOWN null, or {@link
 *     #INCONSISTENT} when the floor is above the building's floor count. Stored as {@code
 *     listing.top_floor_evidence} (V2, CCR-4: {@code inconsistent} only with UNKNOWN); see {@link
 *     #storedEvidence()}.
 */
public record TopFloor(Value value, String evidence) {

  /** Both numbers known. */
  public static final String FIELDS = "fields";

  /** A description phrase (rule added by package IW). */
  public static final String TEXT = "text";

  /** {@code floorNp > floorsTotal}: the numbers contradict each other. */
  public static final String INCONSISTENT = "inconsistent";

  /** {@code listing.top_floor} values. */
  public enum Value {
    YES,
    NO,
    UNKNOWN
  }

  public static final TopFloor UNKNOWN = new TopFloor(Value.UNKNOWN, null);

  public TopFloor {
    Objects.requireNonNull(value, "value");
  }

  /**
   * The evidence as stored in {@code listing.top_floor_evidence}: {@code fields}/{@code text} with
   * YES or NO, {@code inconsistent} with UNKNOWN, else null.
   */
  public String storedEvidence() {
    if (value == Value.UNKNOWN) {
      return INCONSISTENT.equals(evidence) ? INCONSISTENT : null;
    }
    return evidence;
  }
}
