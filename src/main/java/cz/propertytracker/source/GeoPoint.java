package cz.propertytracker.source;

/**
 * WGS84 coordinates. Stored as {@code ST_MakePoint(lon, lat)} in {@code listing.location}. Pass
 * {@code null} instead of a point when the position is unknown; {@code (0, 0)} is rejected.
 */
public record GeoPoint(double lat, double lon) {

  public GeoPoint {
    if (!(lat >= -90 && lat <= 90) || !(lon >= -180 && lon <= 180)) {
      throw new IllegalArgumentException("coordinates out of range: " + lat + ", " + lon);
    }
    if (lat == 0 && lon == 0) {
      throw new IllegalArgumentException("(0, 0) is not a position; pass null instead");
    }
  }
}
