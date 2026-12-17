package cz.propertytracker.interest;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.Districts;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One {@code interest_profile} row. Null limits and empty lists mean "no limit".
 *
 * @param propertyType FLAT, HOUSE or LAND
 * @param minPriceCzk lowest asking price, or null
 * @param maxPriceCzk highest asking price, or null
 * @param minAreaM2 smallest usable area (flats), or null
 * @param minLandM2 smallest land area (houses and plots), or null
 * @param dispositions canonical dispositions (flats); empty = any
 * @param districts okresy in Česká pošta spelling; empty = all of MSK
 * @param topFloorOnly flats only: keep {@code top_floor = YES}
 * @param includeUnknownFloor with {@code topFloorOnly}: also keep UNKNOWN / null top floor
 */
public record InterestProfile(
    PropertyType propertyType,
    Long minPriceCzk,
    Long maxPriceCzk,
    BigDecimal minAreaM2,
    BigDecimal minLandM2,
    List<String> dispositions,
    List<String> districts,
    boolean topFloorOnly,
    boolean includeUnknownFloor) {

  public InterestProfile {
    Objects.requireNonNull(propertyType, "propertyType");
    if (propertyType == PropertyType.UNKNOWN) {
      throw new IllegalArgumentException("an interest profile is for FLAT, HOUSE or LAND");
    }
    dispositions = List.copyOf(dispositions);
    districts = List.copyOf(districts);
  }

  /**
   * The FLAT, HOUSE and LAND profiles of the configuration ({@code INTEREST_*}). Dispositions are
   * canonicalised with {@link Dispositions}, districts with {@link Districts}; duplicates are
   * dropped, order is kept. A missing section means no limits.
   *
   * @throws IllegalStateException for a value that is not a disposition or an okres, or a limit
   *     that is not positive; the message names the environment key
   */
  public static List<InterestProfile> fromConfig(TrackerProperties.Interest interest) {
    TrackerProperties.Interest.Flat flat = interest == null ? null : interest.flat();
    TrackerProperties.Interest.House house = interest == null ? null : interest.house();
    List<String> districts = districts(interest == null ? null : interest.districts());
    InterestProfile flats =
        new InterestProfile(
            PropertyType.FLAT,
            null,
            positive(flat == null ? null : flat.maxPriceCzk(), "INTEREST_FLAT_MAX_PRICE_CZK"),
            positive(flat == null ? null : flat.minAreaM2(), "INTEREST_FLAT_MIN_AREA_M2"),
            null,
            dispositions(flat == null ? null : flat.dispositions()),
            districts,
            flat != null && flat.topFloorOnly(),
            flat == null || flat.includeUnknownFloor());
    InterestProfile houses =
        new InterestProfile(
            PropertyType.HOUSE,
            null,
            positive(house == null ? null : house.maxPriceCzk(), "INTEREST_HOUSE_MAX_PRICE_CZK"),
            null,
            positive(house == null ? null : house.minLandM2(), "INTEREST_HOUSE_MIN_LAND_M2"),
            List.of(),
            districts,
            false,
            true);
    TrackerProperties.Interest.Land land = interest == null ? null : interest.land();
    Long landMin =
        positive(land == null ? null : land.minPriceCzk(), "INTEREST_LAND_MIN_PRICE_CZK");
    Long landMax =
        positive(land == null ? null : land.maxPriceCzk(), "INTEREST_LAND_MAX_PRICE_CZK");
    if (landMin != null && landMax != null && landMin > landMax) {
      throw new IllegalStateException(
          "INTEREST_LAND_MIN_PRICE_CZK ("
              + landMin
              + ") must not be above INTEREST_LAND_MAX_PRICE_CZK ("
              + landMax
              + ")");
    }
    InterestProfile plots =
        new InterestProfile(
            PropertyType.LAND,
            landMin,
            landMax,
            null,
            positive(land == null ? null : land.minLandM2(), "INTEREST_LAND_MIN_LAND_M2"),
            List.of(),
            districts,
            false,
            true);
    return List.of(flats, houses, plots);
  }

  private static List<String> dispositions(List<String> raw) {
    Set<String> out = new LinkedHashSet<>();
    for (String value : blankless(raw)) {
      out.add(
          Dispositions.canonical(value)
              .orElseThrow(() ->
                  new IllegalStateException(
                      "INTEREST_FLAT_DISPOSITIONS: \""
                          + value
                          + "\" is not a disposition (e.g. 2+kk, 3+1, atyp, garsoniera)")));
    }
    return List.copyOf(out);
  }

  private static List<String> districts(List<String> raw) {
    Set<String> out = new LinkedHashSet<>();
    for (String value : blankless(raw)) {
      out.add(
          Districts.canonical(value)
              .orElseThrow(() ->
                  new IllegalStateException(
                      "INTEREST_DISTRICTS: \""
                          + value
                          + "\" is not an okres (e.g. Ostrava-město, Frýdek-Místek)")));
    }
    return List.copyOf(out);
  }

  private static List<String> blankless(List<String> raw) {
    List<String> out = new ArrayList<>();
    if (raw != null) {
      for (String v : raw) {
        if (v != null && !v.isBlank()) {
          out.add(v.strip());
        }
      }
    }
    return out;
  }

  private static Long positive(Long value, String key) {
    if (value != null && value <= 0) {
      throw new IllegalStateException(key + " must be positive or empty, not " + value);
    }
    return value;
  }

  private static BigDecimal positive(BigDecimal value, String key) {
    if (value != null && value.signum() <= 0) {
      throw new IllegalStateException(key + " must be positive or empty, not " + value);
    }
    return value;
  }
}
