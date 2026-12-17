package cz.propertytracker.listing.topfloor;

import cz.propertytracker.source.PropertyType;
import java.util.List;
import java.util.Optional;

/**
 * Decides {@code listing.top_floor} for flats (lifecycle rule 11) when a detail is applied. Houses
 * and listings of unknown type get null.
 *
 * <p>The rules are asked in order and the first decision wins; if none decides, the result is
 * UNKNOWN with evidence {@link TopFloor#INCONSISTENT} when {@code floorNp > floorsTotal}, else
 * null. The application uses {@link #standard()}: the {@link FieldsRule}, then the {@link
 * DescriptionRule} (evidence {@code text}, only when a floor number is missing); the bean comes
 * from {@link TopFloorConfiguration}.
 */
public final class TopFloorClassifier {

  private final List<TopFloorRule> rules;

  public TopFloorClassifier(List<TopFloorRule> rules) {
    this.rules = List.copyOf(rules);
  }

  /** The fields rule only. */
  public static TopFloorClassifier fieldsOnly() {
    return new TopFloorClassifier(List.of(new FieldsRule()));
  }

  /** Lifecycle rule 11 in full: the fields rule, then the description rule. */
  public static TopFloorClassifier standard() {
    return fieldsOnly().withRule(new DescriptionRule());
  }

  /** A classifier that also asks {@code rule}, after the existing rules. */
  public TopFloorClassifier withRule(TopFloorRule rule) {
    return new TopFloorClassifier(
        java.util.stream.Stream.concat(rules.stream(), java.util.stream.Stream.of(rule)).toList());
  }

  /** The rules in the order they are asked. */
  public List<TopFloorRule> rules() {
    return rules;
  }

  /**
   * The top-floor decision for a listing.
   *
   * @return empty for anything but a flat (stored as null)
   */
  public Optional<TopFloor> classify(PropertyType type, TopFloorInput input) {
    if (type != PropertyType.FLAT) {
      return Optional.empty();
    }
    for (TopFloorRule rule : rules) {
      Optional<TopFloor> decision = rule.decide(input);
      if (decision.isPresent()) {
        return decision;
      }
    }
    boolean inconsistent =
        input.floorNp() != null
            && input.floorsTotal() != null
            && input.floorNp() > input.floorsTotal();
    return Optional.of(
        inconsistent
            ? new TopFloor(TopFloor.Value.UNKNOWN, TopFloor.INCONSISTENT)
            : TopFloor.UNKNOWN);
  }
}
