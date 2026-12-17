package cz.propertytracker.bargain;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.bargain.BargainFixtures.Seeded;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code v_bargain} (R__70) on the real views and synthetic properties: the median of the
 * comparables (at least five, the property itself excluded), the district fallback, the price drop
 * from the peak, the thresholds of {@code bargain_profile} and the seeder.
 */
@WatchlistIntegrationTest
class BargainViewIT {

  @Autowired JdbcClient jdbc;
  @Autowired BargainProfileSeeder seeder;

  BargainFixtures fx;

  @BeforeEach
  void reset() {
    fx = new BargainFixtures(jdbc, new TestListings(jdbc));
    fx.reset();
    seeder.seed();
  }

  @AfterEach
  void restoreThresholds() {
    seeder.seed();
  }

  Map<String, Object> bargain(long propertyId) {
    List<Map<String, Object>> rows =
        jdbc.sql("select * from v_bargain where property_id = :id")
            .param("id", propertyId)
            .query()
            .listOfRows();
    assertThat(rows).as("rows of property " + propertyId).hasSizeLessThanOrEqualTo(1);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  static BigDecimal num(Object value) {
    return new BigDecimal(String.valueOf(value));
  }

  @Test
  void aSeededProfileHoldsTheDefaults() {
    Map<String, Object> p = jdbc.sql("select * from bargain_profile").query().singleRow();
    assertThat(num(p.get("below_median_pct"))).isEqualByComparingTo("15");
    assertThat(p.get("min_comparables")).isEqualTo(5);
    assertThat(num(p.get("price_drop_pct"))).isEqualByComparingTo("5");
    assertThat(p.get("house_min_price_czk")).isEqualTo(1_000_000L);
  }

  @Test
  void aFlatFarBelowTheMedianOfSixComparablesInItsTownIsABargain() {
    fx.flats("Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    fx.flats("Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000);
    Seeded cheap = fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_500_000);

    Map<String, Object> row = bargain(cheap.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("comparable_scope")).isEqualTo("town");
    assertThat(row.get("comparable_count")).isEqualTo(6);
    assertThat(num(row.get("price_per_m2"))).isEqualByComparingTo("70000");
    assertThat(num(row.get("median_price_per_m2"))).isEqualByComparingTo("100000");
    assertThat(num(row.get("discount_pct"))).isEqualByComparingTo("30.0");
    assertThat(row.get("below_median")).isEqualTo(true);
    assertThat(row.get("price_drop")).isEqualTo(false);
    assertThat(row.get("bargain_kind")).isEqualTo("below_median");
    assertThat(num(row.get("bargain_score"))).isEqualByComparingTo("30.0");
    assertThat(row.get("in_interest")).isEqualTo(true);
    // the others sit on the median: no bargain
    assertThat(jdbc.sql("select count(*) from v_bargain").query(Long.class).single()).isEqualTo(1);
  }

  @Test
  void theFifteenPercentLineIsInclusiveAndAnythingAboveItIsNot() {
    fx.flats(
        "Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    Seeded exactly = fx.flat("Ostrava", "Ostrava-město", "2+kk", 4_250_000);
    Seeded almost = fx.flat("Ostrava", "Ostrava-město", "2+kk", 4_260_000);

    assertThat(bargain(exactly.propertyId())).isNotNull();
    assertThat(bargain(almost.propertyId())).isNull();
  }

  @Test
  void fewerThanFiveComparablesAreNotEvaluatedAndThePropertyItselfDoesNotCount() {
    // five flats: each has only four comparables (itself excluded), whatever its price
    fx.flats("Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    Seeded cheap = fx.flat("Ostrava", "Ostrava-město", "2+kk", 2_000_000);

    assertThat(bargain(cheap.propertyId())).isNull();
    assertThat(jdbc.sql("select count(*) from v_bargain").query(Long.class).single()).isZero();
  }

  @Test
  void flatsOfAnotherDispositionRemovedListingsAndHousesAreNoComparables() {
    fx.flats("Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    fx.flats("Ostrava", "Ostrava-město", "3+1", 5_000_000, 5_000_000, 5_000_000);
    fx.house("Ostrava", "Ostrava-město", 5_000_000);
    fx.seed(
        "gone", "status", "REMOVED", "removed_at", "2026-12-01T10:00:00Z", "price_czk", 5_000_000L);
    Seeded cheap = fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_000_000);

    // four 2+kk comparables only
    assertThat(bargain(cheap.propertyId())).isNull();

    fx.flat("Ostrava", "Ostrava-město", "2+kk", 5_000_000);
    assertThat(bargain(cheap.propertyId())).isNotNull();
  }

  @Test
  void housesCompareWithHousesOfTheSameTown() {
    for (int i = 0; i < 5; i++) {
      fx.house("Opava", "Opava", 8_000_000);
    }
    fx.flats("Opava", "Opava", "2+kk", 1_000_000, 1_000_000, 1_000_000, 1_000_000, 1_000_000);
    Seeded cheap = fx.house("Opava", "Opava", 5_000_000);

    Map<String, Object> row = bargain(cheap.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("property_type")).isEqualTo("HOUSE");
    assertThat(row.get("comparable_count")).isEqualTo(5);
    assertThat(num(row.get("discount_pct"))).isEqualByComparingTo("37.5");
    // the interest profile has no limit on a house's price per m2; the house costs 5 M
    assertThat(row.get("in_interest")).isEqualTo(true);
  }

  @Test
  void withTooFewInTheTownTheDistrictIsTheFallbackScope() {
    fx.flats("Havířov", "Karviná", "2+kk", 5_000_000, 5_000_000);
    fx.flats("Karviná", "Karviná", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    Seeded cheap = fx.flat("Havířov", "Karviná", "2+kk", 3_000_000);

    Map<String, Object> row = bargain(cheap.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("comparable_scope")).isEqualTo("district");
    assertThat(row.get("comparable_count")).isEqualTo(6);
    assertThat(num(row.get("discount_pct"))).isEqualByComparingTo("40.0");
  }

  @Test
  void aTownWithEnoughComparablesIsPreferredToTheDistrict() {
    // 5 comparables in the town at 100k, many cheaper ones elsewhere in the district
    fx.flats("Havířov", "Karviná", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    fx.flats("Karviná", "Karviná", "2+kk", 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000);
    Seeded cheap = fx.flat("Havířov", "Karviná", "2+kk", 4_000_000);

    Map<String, Object> row = bargain(cheap.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("comparable_scope")).isEqualTo("town");
    assertThat(row.get("comparable_count")).isEqualTo(5);
    assertThat(num(row.get("discount_pct"))).isEqualByComparingTo("20.0");
  }

  @Test
  void aPriceCutOfAtLeastFivePercentFromThePeakIsABargainSinceThatDay() {
    TestListings db = new TestListings(jdbc);
    Seeded cut = fx.flat("Ostrava", "Ostrava-město", "2+kk", 4_500_000);
    db.price(cut.listingId(), "2026-10-01T10:00:00Z", 5_000_000L);
    db.price(cut.listingId(), "2026-11-01T10:00:00Z", 5_200_000L);
    db.price(cut.listingId(), "2026-11-20T10:00:00Z", 4_800_000L);
    db.price(cut.listingId(), "2026-12-01T10:00:00Z", 4_500_000L);
    Seeded small = fx.flat("Ostrava", "Ostrava-město", "3+1", 4_950_000);
    db.price(small.listingId(), "2026-10-01T10:00:00Z", 5_200_000L);
    db.price(small.listingId(), "2026-12-01T10:00:00Z", 4_950_000L);
    Seeded back = fx.flat("Ostrava", "Ostrava-město", "1+1", 5_000_000);
    db.price(back.listingId(), "2026-10-01T10:00:00Z", 5_000_000L);
    db.price(back.listingId(), "2026-11-01T10:00:00Z", 4_000_000L);
    db.price(back.listingId(), "2026-12-01T10:00:00Z", 5_000_000L);

    Map<String, Object> row = bargain(cut.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("price_drop")).isEqualTo(true);
    assertThat(row.get("below_median")).isEqualTo(false);
    assertThat(row.get("bargain_kind")).isEqualTo("price_drop");
    assertThat(num(row.get("peak_price_czk"))).isEqualByComparingTo("5200000");
    assertThat(num(row.get("drop_pct"))).isEqualByComparingTo("13.5");
    // the first lower price after the last peak
    assertThat(String.valueOf(row.get("drop_since"))).startsWith("2026-11-20");
    assertThat(row.get("comparable_scope")).isNull();
    // 4.8 % below its peak is no bargain; back at its peak is none either
    assertThat(bargain(small.propertyId())).isNull();
    assertThat(bargain(back.propertyId())).isNull();
  }

  @Test
  void theDropIsMeasuredOnTheListingsOwnHistoryNotAcrossSites() {
    TestListings db = new TestListings(jdbc);
    Seeded p = fx.flat("Ostrava", "Ostrava-město", "2+kk", 4_000_000);
    db.price(p.listingId(), "2026-10-01T10:00:00Z", 4_000_000L);
    // a second site asks more, but never asked less: no drop on either listing
    long other = fx.addListing(p.propertyId(), "twin", "source", "bazos", "price_czk", 4_500_000L);
    db.price(other, "2026-10-02T10:00:00Z", 4_500_000L);

    assertThat(bargain(p.propertyId())).isNull();
  }

  @Test
  void aPropertyThatIsBothIsMarkedBothAndTheThresholdsComeFromTheProfile() {
    TestListings db = new TestListings(jdbc);
    fx.flats(
        "Ostrava", "Ostrava-město", "2+kk", 5_000_000, 5_000_000, 5_000_000, 5_000_000, 5_000_000);
    Seeded both = fx.flat("Ostrava", "Ostrava-město", "2+kk", 3_900_000);
    db.price(both.listingId(), "2026-10-01T10:00:00Z", 4_300_000L);
    db.price(both.listingId(), "2026-12-01T10:00:00Z", 3_900_000L);

    Map<String, Object> row = bargain(both.propertyId());
    assertThat(row.get("bargain_kind")).isEqualTo("both");
    assertThat(num(row.get("discount_pct"))).isEqualByComparingTo("22.0");
    assertThat(num(row.get("drop_pct"))).isEqualByComparingTo("9.3");
    assertThat(num(row.get("bargain_score"))).isEqualByComparingTo("22.0");

    jdbc.sql("update bargain_profile set below_median_pct = 25, price_drop_pct = 10").update();
    row = bargain(both.propertyId());
    assertThat(row).isNull();

    jdbc.sql("update bargain_profile set below_median_pct = 25, price_drop_pct = 9").update();
    row = bargain(both.propertyId());
    assertThat(row.get("bargain_kind")).isEqualTo("price_drop");

    jdbc.sql("update bargain_profile set min_comparables = 6, below_median_pct = 15").update();
    row = bargain(both.propertyId());
    assertThat(row.get("below_median")).isEqualTo(false);
    assertThat(row.get("bargain_kind")).isEqualTo("price_drop");
  }

  @Test
  void anExpensiveBargainIsNotInTheInterestSet() {
    fx.flats(
        "Ostrava",
        "Ostrava-město",
        "5+1",
        12_000_000,
        12_000_000,
        12_000_000,
        12_000_000,
        12_000_000);
    Seeded cheap = fx.flat("Ostrava", "Ostrava-město", "5+1", 9_000_000);

    Map<String, Object> row = bargain(cheap.propertyId());

    assertThat(row).isNotNull();
    assertThat(row.get("in_interest")).isEqualTo(false);
  }

  @Test
  void theSeederWritesTheConfiguredThresholds() {
    jdbc.sql("update bargain_profile set below_median_pct = 40, min_comparables = 9").update();

    seeder.seed();

    Map<String, Object> p = jdbc.sql("select * from bargain_profile").query().singleRow();
    assertThat(num(p.get("below_median_pct"))).isEqualByComparingTo("15");
    assertThat(p.get("min_comparables")).isEqualTo(5);
  }

  @Test
  void cottagesAreComparedOnlyWithCottagesAndHousesWithHouses() {
    for (int i = 0; i < 5; i++) {
      fx.house("Opava", "Opava", 8_000_000);
    }
    for (int i = 0; i < 5; i++) {
      fx.seed(
          "cottage-" + i,
          "property_type",
          "HOUSE",
          "partition_key",
          "SALE/HOUSE/MSK",
          "title",
          "Prodej chaty 100 m²",
          "property_subtype",
          "Chata nebo chalupa",
          "disposition",
          null,
          "usable_area_m2",
          100,
          "price_czk",
          3_000_000L,
          "city",
          "Opava",
          "district",
          "Opava");
    }
    // a house at 5 M is 37.5 % under the houses' median but dear next to the cottages
    Seeded house = fx.house("Opava", "Opava", 5_000_000);
    // a cottage (subtype only, neutral title) at 2.2 M is 26.7 % under the cottages' median
    Seeded cottage =
        fx.seed(
            "cottage-cheap",
            "property_type",
            "HOUSE",
            "partition_key",
            "SALE/HOUSE/MSK",
            "title",
            "Prodej domu 100 m²",
            "property_subtype",
            "Chata nebo chalupa",
            "disposition",
            null,
            "usable_area_m2",
            100,
            "price_czk",
            2_200_000L,
            "city",
            "Opava",
            "district",
            "Opava");

    Map<String, Object> h = bargain(house.propertyId());
    Map<String, Object> c = bargain(cottage.propertyId());

    assertThat(h.get("comparable_class")).isEqualTo("HOUSE");
    assertThat(h.get("comparable_count")).isEqualTo(5);
    assertThat(num(h.get("median_price_per_m2"))).isEqualByComparingTo("80000");
    assertThat(c.get("comparable_class")).isEqualTo("HOUSE_COTTAGE");
    assertThat(c.get("comparable_count")).isEqualTo(5);
    assertThat(num(c.get("median_price_per_m2"))).isEqualByComparingTo("30000");
    assertThat(c.get("below_median")).isEqualTo(true);
    // 22,000 per m2 against 30,000
    assertThat(num(c.get("discount_pct"))).isEqualByComparingTo("26.7");
  }

  @Test
  void aCottageTitleAloneMakesAHouseACottage() {
    Seeded s =
        fx.seed(
            "chalupa",
            "property_type",
            "HOUSE",
            "partition_key",
            "SALE/HOUSE/MSK",
            "title",
            "Prodej chalupy 60 m²",
            "disposition",
            null,
            "usable_area_m2",
            60,
            "price_czk",
            1_500_000L);
    db().price(s.listingId(), "2026-10-01T10:00:00Z", 2_000_000L);
    db().price(s.listingId(), "2026-11-15T10:00:00Z", 1_500_000L);

    assertThat(bargain(s.propertyId()).get("comparable_class")).isEqualTo("HOUSE_COTTAGE");
  }

  @Test
  void housesBelowThePriceFloorAreNoBargainsAndNoComparables() {
    // a cheap plot-like house: price cut a lot, but below 1 M
    Seeded cheap = fx.house("Opava", "Opava", 900_000);
    db().price(cheap.listingId(), "2026-10-01T10:00:00Z", 1_500_000L);
    db().price(cheap.listingId(), "2026-11-15T10:00:00Z", 900_000L);
    Seeded exactlyAtTheFloor = fx.house("Opava", "Opava", 1_000_000);
    db().price(exactlyAtTheFloor.listingId(), "2026-10-01T10:00:00Z", 1_500_000L);
    db().price(exactlyAtTheFloor.listingId(), "2026-11-15T10:00:00Z", 1_000_000L);

    assertThat(bargain(cheap.propertyId())).isNull();
    assertThat(bargain(exactlyAtTheFloor.propertyId())).isNotNull();

    // five houses at 8 M and one at 900,000: the cheap one is not among the five comparables
    for (int i = 0; i < 5; i++) {
      fx.house("Ostrava", "Ostrava-město", 8_000_000);
    }
    Seeded plot = fx.house("Ostrava", "Ostrava-město", 900_000);
    assertThat(bargain(plot.propertyId())).isNull();
  }

  @Test
  void theFloorFollowsTheProfile() {
    Seeded s = fx.house("Opava", "Opava", 900_000);
    db().price(s.listingId(), "2026-10-01T10:00:00Z", 1_500_000L);
    db().price(s.listingId(), "2026-11-15T10:00:00Z", 900_000L);
    assertThat(bargain(s.propertyId())).isNull();

    jdbc.sql("update bargain_profile set house_min_price_czk = 500000").update();

    assertThat(bargain(s.propertyId())).isNotNull();
  }

  @Test
  void aFlaggedPropertyCarriesItsFlagsInTheView() {
    Seeded s = fx.house("Opava", "Opava", 5_000_000);
    db().price(s.listingId(), "2026-10-01T10:00:00Z", 6_000_000L);
    db().price(s.listingId(), "2026-11-15T10:00:00Z", 5_000_000L);
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, now(), '{}'::jsonb, 'Prodej v rámci insolvenčního řízení, dům k rekonstrukci.')
            """)
        .param("id", s.listingId())
        .update();

    Map<String, Object> row = bargain(s.propertyId());

    assertThat(row.get("flagged")).isEqualTo(true);
    assertThat(row.get("flag_auction")).isEqualTo(true);
    assertThat(row.get("flag_share")).isEqualTo(false);
    assertThat(row.get("renovation")).isEqualTo("NEEDS");
    assertThat(row.get("flags").toString()).contains("AUCTION");
  }

  TestListings db() {
    return new TestListings(jdbc);
  }

  @Test
  void theBindingRefusesNonsense() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new BargainProperties(BigDecimal.ZERO, 5, BigDecimal.TEN, 1_000_000L))
        .hasMessageContaining("BARGAIN_BELOW_MEDIAN_PCT");
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new BargainProperties(BigDecimal.TEN, 0, BigDecimal.TEN, 1_000_000L))
        .hasMessageContaining("BARGAIN_MIN_COMPARABLES");
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new BargainProperties(BigDecimal.TEN, 5, BigDecimal.valueOf(100), 1_000_000L))
        .hasMessageContaining("BARGAIN_PRICE_DROP_PCT");
  }
}
