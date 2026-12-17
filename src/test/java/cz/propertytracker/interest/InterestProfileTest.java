package cz.propertytracker.interest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.PropertyType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link InterestProfile#fromConfig}: canonical values, empty = no limit, invalid values fail. */
class InterestProfileTest {

  static TrackerProperties.Interest interest(
      Long flatMax,
      BigDecimal minArea,
      List<String> dispositions,
      boolean topOnly,
      boolean unknownFloor,
      Long houseMax,
      BigDecimal minLand,
      List<String> districts) {
    return new TrackerProperties.Interest(
        new TrackerProperties.Interest.Flat(flatMax, minArea, dispositions, topOnly, unknownFloor),
        new TrackerProperties.Interest.House(houseMax, minLand),
        new TrackerProperties.Interest.Land(null, 2_000_000L, null),
        districts);
  }

  @Test
  void theCurrentEnvGivesBothProfiles() {
    List<InterestProfile> p =
        InterestProfile.fromConfig(
            interest(7_000_000L, null, List.of(), true, true, 7_000_000L, null, List.of()));

    assertThat(p)
        .containsExactly(
            new InterestProfile(
                PropertyType.FLAT, null, 7_000_000L, null, null, List.of(), List.of(), true, true),
            new InterestProfile(
                PropertyType.HOUSE,
                null,
                7_000_000L,
                null,
                null,
                List.of(),
                List.of(),
                false,
                true),
            new InterestProfile(
                PropertyType.LAND,
                null,
                2_000_000L,
                null,
                null,
                List.of(),
                List.of(),
                false,
                true));
  }

  @Test
  void dispositionsAndDistrictsAreCanonicalAndDeduplicated() {
    List<InterestProfile> p =
        InterestProfile.fromConfig(
            interest(
                null,
                new BigDecimal("45.5"),
                List.of("2+KK", " 3 + 1 ", "2kk", "", "Garsoniéra"),
                false,
                false,
                null,
                new BigDecimal("400"),
                List.of("ostrava - mesto", "okres Frýdek - Místek", "Ostrava-město", " ")));

    InterestProfile flat = p.get(0);
    assertThat(flat.maxPriceCzk()).isNull();
    assertThat(flat.minAreaM2()).isEqualByComparingTo("45.5");
    assertThat(flat.dispositions()).containsExactly("2+kk", "3+1", "garsoniera");
    assertThat(flat.districts()).containsExactly("Ostrava-město", "Frýdek-Místek");
    assertThat(flat.topFloorOnly()).isFalse();
    assertThat(flat.includeUnknownFloor()).isFalse();
    InterestProfile house = p.get(1);
    assertThat(house.maxPriceCzk()).isNull();
    assertThat(house.minLandM2()).isEqualByComparingTo("400");
    assertThat(house.dispositions()).isEmpty();
    assertThat(house.districts()).containsExactly("Ostrava-město", "Frýdek-Místek");
  }

  @Test
  void aMissingSectionMeansNoLimits() {
    List<InterestProfile> p = InterestProfile.fromConfig(null);
    assertThat(p).extracting(InterestProfile::maxPriceCzk).containsOnlyNulls();
    assertThat(p.get(0).topFloorOnly()).isFalse();
    assertThat(p.get(0).includeUnknownFloor()).isTrue();
  }

  @Test
  void invalidValuesFailWithTheKey() {
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                interest(null, null, List.of("2+kk", "big"), true, true, null, null, List.of())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("INTEREST_FLAT_DISPOSITIONS")
        .hasMessageContaining("big");
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                interest(null, null, List.of(), true, true, null, null, List.of("Atlantis"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("INTEREST_DISTRICTS");
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                interest(0L, null, List.of(), true, true, null, null, List.of())))
        .hasMessageContaining("INTEREST_FLAT_MAX_PRICE_CZK");
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                interest(null, null, List.of(), true, true, null, new BigDecimal("-1"), List.of())))
        .hasMessageContaining("INTEREST_HOUSE_MIN_LAND_M2");
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                new TrackerProperties.Interest(
                    null, null, new TrackerProperties.Interest.Land(null, 0L, null), List.of())))
        .hasMessageContaining("INTEREST_LAND_MAX_PRICE_CZK");
    assertThatThrownBy(() ->
            InterestProfile.fromConfig(
                new TrackerProperties.Interest(
                    null,
                    null,
                    new TrackerProperties.Interest.Land(null, null, new BigDecimal("-5")),
                    List.of())))
        .hasMessageContaining("INTEREST_LAND_MIN_LAND_M2");
  }
}
