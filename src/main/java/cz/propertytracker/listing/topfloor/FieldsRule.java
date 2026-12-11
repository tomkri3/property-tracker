package cz.propertytracker.listing.topfloor;

import java.util.Optional;

/**
 * Lifecycle rule 11, fields part: with both numbers known, {@code floorNp == floorsTotal} gives YES
 * and {@code floorNp < floorsTotal} NO (evidence {@code fields}). {@code floorNp > floorsTotal} is
 * inconsistent and left to the next rule; a missing number too.
 */
public final class FieldsRule implements TopFloorRule {

  @Override
  public Optional<TopFloor> decide(TopFloorInput in) {
    if (in.floorNp() == null || in.floorsTotal() == null) {
      return Optional.empty();
    }
    int floor = in.floorNp();
    int total = in.floorsTotal();
    if (floor == total) {
      return Optional.of(new TopFloor(TopFloor.Value.YES, TopFloor.FIELDS));
    }
    if (floor < total) {
      return Optional.of(new TopFloor(TopFloor.Value.NO, TopFloor.FIELDS));
    }
    return Optional.empty();
  }
}
