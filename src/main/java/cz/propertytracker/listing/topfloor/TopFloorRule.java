package cz.propertytracker.listing.topfloor;

import java.util.Optional;

/**
 * One way of deciding the top floor. {@link TopFloorClassifier} asks its rules in order; the first
 * decision wins. Package IW adds the description-phrase rule as another implementation.
 */
@FunctionalInterface
public interface TopFloorRule {

  /**
   * The rule's decision, or empty if it cannot decide.
   *
   * @param input floors and description of a flat
   */
  Optional<TopFloor> decide(TopFloorInput input);
}
