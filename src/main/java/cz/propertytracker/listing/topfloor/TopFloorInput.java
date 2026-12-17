package cz.propertytracker.listing.topfloor;

/**
 * What the classifier looks at, after the detail was merged into the listing.
 *
 * @param floorNp floor as NP (ground floor = 1), or null
 * @param floorsTotal above-ground floors of the building, or null
 * @param description the (redacted) listing description, or null
 */
public record TopFloorInput(Integer floorNp, Integer floorsTotal, String description) {}
