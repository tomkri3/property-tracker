package cz.propertytracker.property;

import static cz.propertytracker.property.Listings.at;
import static cz.propertytracker.property.Listings.flat;
import static cz.propertytracker.property.Listings.m2;
import static cz.propertytracker.property.Listings.north;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** {@link PropertyGrouper}: the chaining guard, ambiguity, same-source relists, determinism. */
class PropertyGrouperTest {

  static final PropertyMatchingProperties SETTINGS = PropertyMatchingProperties.defaults();
  final MatchRules rules = new MatchRules(SETTINGS);

  /** Spatial candidates by haversine, as the database would give them with ST_DWithin. */
  static PropertyGrouper.Spatial spatial(List<MatchListing> listings) {
    Map<Long, Map<Long, Double>> out = new HashMap<>();
    for (MatchListing a : listings) {
      for (MatchListing b : listings) {
        Double d = MatchRules.distance(a, b);
        if (a.id == b.id || d == null) {
          continue;
        }
        double radius =
            a.approximateLocation || b.approximateLocation
                ? SETTINGS.approximateRadiusM()
                : SETTINGS.preciseRadiusM();
        if (d <= radius) {
          out.computeIfAbsent(a.id, k -> new HashMap<>()).put(b.id, d);
        }
      }
    }
    return id -> out.getOrDefault(id, Map.of());
  }

  PropertyGrouper grouper(List<MatchListing> listings) {
    return new PropertyGrouper(rules, listings, spatial(listings));
  }

  /** The groups as sets of listing ids (group keys differ between runs, the grouping must not). */
  static Set<Set<Long>> grouping(PropertyGrouper.Result r) {
    return r.groups().values().stream().map(HashSet::new).collect(Collectors.toSet());
  }

  static MatchListing.Builder seen(MatchListing.Builder b, int day) {
    return b.firstSeenAt(at("2026-10-01T10:00:00Z").plusSeconds(86_400L * day));
  }

  @Test
  void aListingThatMatchesOneButConflictsWithAnotherListingOfThePropertyStaysAlone() {
    // A-B and B-C match on area (±2 m²), but A and C are 3 m² apart: no chain A-B-C
    MatchListing a = seen(flat(1), 0).build();
    MatchListing b = seen(flat(2).source("bezrealitky").usableArea(m2("51.5")), 1).build();
    MatchListing c = seen(flat(3).source("remax").usableArea(m2("53")), 2).build();
    PropertyGrouper.Result r = grouper(List.of(a, b, c)).rebuild();
    assertThat(grouping(r)).containsExactlyInAnyOrder(Set.of(1L, 2L), Set.of(3L));
    PropertyGrouper.Assignment ac = r.assignments().get(3L);
    assertThat(ac.rule()).isEqualTo(MatchRule.ANCHOR);
    assertThat(ac.evidence().get("refused"))
        .isEqualTo(
            List.of(
                Map.of(
                    "listing_id",
                    2L,
                    "rule",
                    "GPS_AREA",
                    "conflict",
                    "area",
                    "conflicting_listing_id",
                    1L)));
    PropertyGrouper.Assignment ab = r.assignments().get(2L);
    assertThat(ab.rule()).isEqualTo(MatchRule.GPS_AREA);
    assertThat(ab.partnerId()).isEqualTo(1L);
    assertThat(ab.evidence()).containsEntry("matched_listing_id", 1L);
  }

  @Test
  void aListingThatMatchesTwoPropertiesEquallyWellStaysAlone() {
    // two identical units of one building on idnes (one source: never one property)
    MatchListing u1 = seen(flat(1), 0).build();
    MatchListing u2 = seen(flat(2), 1).build();
    MatchListing other = seen(flat(3).source("bezrealitky"), 2).build();
    PropertyGrouper.Result r = grouper(List.of(u1, u2, other)).rebuild();
    assertThat(grouping(r)).containsExactlyInAnyOrder(Set.of(1L), Set.of(2L), Set.of(3L));
    PropertyGrouper.Assignment a = r.assignments().get(3L);
    assertThat(a.rule()).isEqualTo(MatchRule.ANCHOR);
    assertThat(a.evidence().get("ambiguous"))
        .isEqualTo(
            List.of(
                Map.of("listing_id", 1L, "rule", "GPS_AREA"),
                Map.of("listing_id", 2L, "rule", "GPS_AREA")));
    assertThat(r.assignments().get(2L).evidence().get("refused"))
        .isEqualTo(
            List.of(Map.of("listing_id", 1L, "rule", "GPS_AREA", "conflict", "same_source")));
  }

  @Test
  void theStrongestRuleWinsAndIsNotAmbiguous() {
    MatchListing idnes =
        seen(
                flat(1)
                    .agencyRef("923-NP00023")
                    .agencyName("REMAX Czech Republic")
                    .location(north(400), Listings.LON),
                0)
            .build();
    MatchListing bezrealitky = seen(flat(2).source("bezrealitky"), 1).build();
    MatchListing remax =
        seen(flat(3).source("remax").agencyRef("923-NP00023").agencyName("REMAX Easy"), 2).build();
    PropertyGrouper.Result r = grouper(List.of(idnes, bezrealitky, remax)).rebuild();
    assertThat(grouping(r)).containsExactlyInAnyOrder(Set.of(1L, 3L), Set.of(2L));
    assertThat(r.assignments().get(3L).rule()).isEqualTo(MatchRule.AGENCY_REF);
    assertThat(r.assignments().get(3L).confidence()).isEqualTo(0.95);
  }

  @Test
  void aRepostOfOneSourceJoinsTheRemovedListing() {
    MatchListing old =
        seen(flat(1).status("REMOVED").removedAt(at("2026-10-20T08:00:00Z")), 0).build();
    MatchListing repost = seen(flat(2), 21).build();
    MatchListing twin = seen(flat(3), 5).build(); // listed while the old one still was
    PropertyGrouper.Result r = grouper(List.of(old, repost)).rebuild();
    assertThat(grouping(r)).containsExactly(Set.of(1L, 2L));
    PropertyGrouper.Result withTwin = grouper(List.of(old, twin)).rebuild();
    assertThat(grouping(withTwin)).containsExactlyInAnyOrder(Set.of(1L), Set.of(3L));
  }

  @Test
  void typesAreNeverCrossedAndUnmatchableListingsStayAlone() {
    MatchListing f = seen(flat(1).agencyRef("923-NP00023").agencyName("REMAX Easy"), 0).build();
    MatchListing h =
        seen(
                Listings.house(2)
                    .source("remax")
                    .agencyRef("923-NP00023")
                    .agencyName("REMAX Easy")
                    .usableArea(m2("50")),
                1)
            .build();
    MatchListing unknown = seen(flat(3).source("sreality").type("UNKNOWN"), 2).build();
    PropertyGrouper.Result r = grouper(List.of(f, h, unknown)).rebuild();
    assertThat(grouping(r)).containsExactlyInAnyOrder(Set.of(1L), Set.of(2L), Set.of(3L));
    assertThat(r.assignments().get(3L).evidence()).containsEntry("not_matched", "type");
  }

  @Test
  void theGroupingDoesNotDependOnTheInputOrder() {
    List<MatchListing> listings = new ArrayList<>();
    String[] sources = {"idnes", "remax", "bezrealitky", "bazos"};
    Random random = new Random(7);
    for (int i = 1; i <= 120; i++) {
      MatchListing.Builder b =
          seen(flat(i), random.nextInt(30))
              .source(sources[random.nextInt(sources.length)])
              .usableArea(m2(String.valueOf(40 + random.nextInt(6))))
              .location(north(random.nextInt(8) * 15.0), Listings.LON)
              .price(4_000_000L + random.nextInt(3) * 100_000L, false);
      if (random.nextInt(3) == 0) {
        b.agencyRef("REF" + (10_000 + random.nextInt(20))).agencyName("Alfa Reality");
      }
      listings.add(b.build());
    }
    PropertyGrouper.Result first = grouper(listings).rebuild();
    List<MatchListing> shuffled = new ArrayList<>(listings);
    Collections.shuffle(shuffled, new Random(11));
    PropertyGrouper.Result second = grouper(shuffled).rebuild();
    assertThat(grouping(second)).isEqualTo(grouping(first));
    assertThat(second.assignments()).isEqualTo(first.assignments());
    assertThat(grouping(first).stream().anyMatch(g -> g.size() > 1)).isTrue();
  }

  @Test
  void theStoredPropertiesNeverChangeTheGrouping() {
    // the reviewer's counterexample: an old run left L4 in a property of its own, L7 and L3 could
    // join it later. A rebuild looks at the listings only.
    MatchListing l7 =
        seen(flat(7).source("remax").agencyRef("654321").agencyName("STING Reality s.r.o."), 2)
            .price(3_040_000L, false)
            .usableArea(m2("51"))
            .build();
    MatchListing l6 =
        seen(flat(6).source("remax").location(north(1_900), Listings.LON), 11)
            .price(3_000_000L, false)
            .usableArea(m2("52"))
            .build();
    MatchListing l3 =
        seen(flat(3).source("bazos").location(north(30), Listings.LON), 17)
            .approximateLocation(true)
            .price(3_040_000L, false)
            .usableArea(m2("50"))
            .build();
    MatchListing l4 =
        seen(flat(4).source("bazos").location(null, null).city("Karviná"), 18)
            .agencyRef("654321")
            .agencyName("STING Reality s.r.o.")
            .status("REMOVED")
            .removedAt(at("2026-11-01T10:00:00Z"))
            .price(3_040_000L, false)
            .usableArea(m2("52"))
            .build();
    List<MatchListing> clean = List.of(l7, l6, l3, l4);
    PropertyGrouper.Result fresh = grouper(clean).rebuild();
    List<MatchListing> stored = new ArrayList<>();
    for (MatchListing l : clean) {
      stored.add(copyWithProperty(l, l.id == 4 ? 100L : 100L + l.id));
    }
    assertThat(grouping(grouper(stored).rebuild())).isEqualTo(grouping(fresh));
  }

  private static MatchListing copyWithProperty(MatchListing l, long property) {
    return MatchListing.builder(l.id)
        .source(l.source)
        .type(l.type)
        .status(l.status)
        .disposition(l.disposition)
        .usableArea(l.usableArea)
        .landArea(l.landArea)
        .floorNp(l.floorNp)
        .city(l.city)
        .location(l.lat, l.lon)
        .approximateLocation(l.approximateLocation)
        .agencyRef(l.agencyRef)
        .agencyName(l.agencyName)
        .price(l.priceCzk, l.priceOnRequest)
        .firstSeenAt(l.firstSeenAt)
        .removedAt(l.removedAt)
        .stored(property, null, null, "h")
        .build();
  }

  @Test
  void aKnownPriceGapDecidesBetweenEquallyStrongCandidates() {
    // two idnes flats on the same street without a location; a bazos flat without a location
    MatchListing near = seen(flat(1).location(null, null).price(3_000_000L, false), 0).build();
    MatchListing far =
        seen(flat(2).location(null, null).price(3_050_000L, false).usableArea(m2("50.3")), 1)
            .build();
    MatchListing bazos =
        seen(flat(3).source("bazos").location(null, null).price(3_000_000L, false), 2).build();
    PropertyGrouper.Result r = grouper(List.of(near, far, bazos)).rebuild();
    // near: exact price (0.60); far: 1.6% off (0.50), so no tie at all
    assertThat(r.assignments().get(3L).partnerId()).isEqualTo(1L);
    assertThat(r.assignments().get(3L).confidence()).isEqualTo(0.60);
    assertThat(r.assignments().get(3L).evidence()).doesNotContainKey("ambiguous");
  }

  @Test
  void equalPricesAndEqualGapStillAreAmbiguous() {
    MatchListing a = seen(flat(1).location(null, null), 0).build();
    MatchListing b = seen(flat(2).location(null, null), 1).build();
    MatchListing c = seen(flat(3).source("bazos").location(null, null), 2).build();
    // a and b share a source, so they are two properties; c fits both equally well
    PropertyGrouper.Result r = grouper(List.of(a, b, c)).rebuild();
    assertThat(r.assignments().get(3L).rule()).isEqualTo(MatchRule.ANCHOR);
    assertThat(r.assignments().get(3L).evidence()).containsKey("ambiguous");
  }
}
