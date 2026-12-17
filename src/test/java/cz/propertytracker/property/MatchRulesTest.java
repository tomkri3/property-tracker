package cz.propertytracker.property;

import static cz.propertytracker.property.Listings.at;
import static cz.propertytracker.property.Listings.flat;
import static cz.propertytracker.property.Listings.house;
import static cz.propertytracker.property.Listings.m2;
import static cz.propertytracker.property.Listings.north;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** {@link MatchRules}: every rule positive and negative, and every conflict. */
class MatchRulesTest {

  final MatchRules rules = new MatchRules(PropertyMatchingProperties.defaults());

  Optional<MatchRules.Match> match(MatchListing a, MatchListing b, Double gps) {
    return rules.match(a, b, gps);
  }

  MatchRule rule(MatchListing a, MatchListing b, Double gps) {
    return match(a, b, gps).map(MatchRules.Match::rule).orElse(null);
  }

  @Nested
  class Rule1AgencyReference {

    @Test
    void theSameReferenceOfTheSameAgencyMatchesAtAnyDistance() {
      MatchListing a = flat(1).agencyRef("923-NP00023").agencyName("REMAX Czech Republic").build();
      MatchListing b =
          flat(2)
              .source("remax")
              .agencyRef("923-NP00023")
              .agencyName("REMAX Easy")
              .location(north(5000), Listings.LON)
              .usableArea(m2("80"))
              .build();
      MatchRules.Match m = match(a, b, null).orElseThrow();
      assertThat(m.rule()).isEqualTo(MatchRule.AGENCY_REF);
      assertThat(m.confidence()).isEqualTo(0.95);
      assertThat(m.evidence())
          .containsEntry("agency_ref", "923NP00023")
          .containsEntry("same_agency", true)
          .containsEntry("agency", "remax")
          .containsEntry("matched_listing_id", 2L);
    }

    @Test
    void differentAgenciesNeedTheLocationsWithin300m() {
      MatchListing a = flat(1).agencyRef("N120518").agencyName("Alfa Reality").build();
      MatchListing near =
          flat(2)
              .source("bazos")
              .agencyRef("N120518")
              .agencyName("Beta Domy")
              .location(north(250), Listings.LON)
              .build();
      MatchListing far =
          flat(3)
              .source("bazos")
              .agencyRef("N120518")
              .agencyName("Beta Domy")
              .location(north(400), Listings.LON)
              .build();
      MatchListing.Builder unknown =
          flat(4).source("bazos").agencyRef("N120518").location(null, null);
      assertThat(match(a, near, null).orElseThrow().confidence()).isEqualTo(0.90);
      assertThat(rule(a, far, null)).isNull();
      // no location, no agency: the reference alone is not enough (the city rule needs a price)
      assertThat(rule(a, unknown.price(null, false).build(), null)).isNull();
    }

    @Test
    void shortReferencesNeverMatchEvenOfTheSameAgencyAtTheSameSpot() {
      // idnes numbers such as TST-0001 (stored "017") collide across listings
      MatchListing a = flat(1).agencyRef("017").agencyName("Alfa Reality").build();
      MatchListing.Builder b =
          flat(2).source("remax").agencyRef("TST-0001").agencyName("Alfa Reality");
      // a different area, so no other rule matches either
      assertThat(rule(a, b.usableArea(m2("70")).build(), 0.0)).isNull();
      // "09001" has 4 significant digits
      MatchListing c = flat(3).agencyRef("09001").agencyName("Alfa Reality").build();
      MatchListing d =
          flat(4)
              .source("bazos")
              .agencyRef("09001")
              .agencyName("Alfa Reality")
              .usableArea(m2("70"))
              .build();
      assertThat(rule(c, d, 0.0)).isNull();
    }

    @Test
    void aReferenceOfFiveSignificantCharactersCounts() {
      MatchListing a = flat(1).agencyRef("12345").agencyName("Alfa Reality").build();
      MatchListing b =
          flat(2)
              .source("bazos")
              .agencyRef("012345")
              .agencyName("ALFA reality s.r.o.")
              .location(null, null)
              .build();
      assertThat(rule(a, b, null)).isEqualTo(MatchRule.AGENCY_REF);
    }
  }

  @Nested
  class Rule2Location {

    @Test
    void exactLocationsWithin25mAndTheSameAreaMatch() {
      MatchListing a = flat(1).build();
      MatchListing b =
          flat(2).source("bezrealitky").usableArea(m2("51.5")).disposition(null).build();
      MatchRules.Match m = match(a, b, 10.0).orElseThrow();
      assertThat(m.rule()).isEqualTo(MatchRule.GPS_AREA);
      assertThat(m.confidence()).isEqualTo(0.85);
      assertThat(m.evidence()).containsKey("distance_m").containsKey("usable_area_m2");
    }

    @Test
    void fartherThan25mOrADifferentAreaOrDispositionDoesNot() {
      MatchListing a = flat(1).build();
      MatchListing b = flat(2).source("bezrealitky").build();
      assertThat(rule(a, b, 25.0)).isEqualTo(MatchRule.GPS_AREA);
      assertThat(rule(a, b, 25.5)).isNull();
      assertThat(rule(a, b, null)).isNull();
      // 3% of 53 is 1.59, so 2 m² decides: 52 matches, 52.5 does not
      assertThat(rule(a, flat(3).source("bezrealitky").usableArea(m2("52")).build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
      assertThat(rule(a, flat(3).source("bezrealitky").usableArea(m2("52.5")).build(), 5.0))
          .isNull();
      // 3% of a large area is more than 2 m²
      assertThat(
              rule(house(5).build(), house(6).source("remax").usableArea(m2("123.5")).build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
      assertThat(rule(a, flat(4).source("bezrealitky").disposition("3+1").build(), 5.0)).isNull();
      assertThat(rule(a, flat(4).source("bezrealitky").usableArea(null).build(), 5.0)).isNull();
    }

    @Test
    void anApproximateLocationNeedsThePriceWithin3Percent() {
      MatchListing a = flat(1).build();
      MatchListing.Builder bazos =
          flat(2).source("bazos").approximateLocation(true).location(north(1500), Listings.LON);
      MatchRules.Match m = match(a, bazos.price(4_900_000L, false).build(), 1500.0).orElseThrow();
      assertThat(m.rule()).isEqualTo(MatchRule.GPS_APPROX_PRICE);
      assertThat(m.confidence()).isEqualTo(0.70);
      assertThat(rule(a, bazos.price(4_800_000L, false).build(), 1500.0)).isNull();
      assertThat(rule(a, bazos.price(null, true).build(), 1500.0)).isNull();
      assertThat(rule(a, bazos.price(5_000_000L, false).build(), 3100.0)).isNull();
      // within 25 m an approximate location still needs the price
      assertThat(rule(a, bazos.price(null, false).build(), 10.0)).isNull();
    }
  }

  @Nested
  class Rule3NoLocation {

    MatchListing.Builder bazosFlat(long id) {
      return flat(id).source("bazos").location(null, null);
    }

    @Test
    void sameCityAreaDispositionAndPriceMatch() {
      MatchListing a = flat(1).build();
      MatchRules.Match m =
          match(a, bazosFlat(2).city("OSTRAVA").price(5_000_000L, false).build(), null)
              .orElseThrow();
      assertThat(m.rule()).isEqualTo(MatchRule.CITY_AREA);
      assertThat(m.confidence()).isEqualTo(0.60);
      assertThat(m.evidence()).containsEntry("city", "ostrava");
      // a price within 2% but not equal is a weaker match
      assertThat(
              match(a, bazosFlat(3).price(4_950_000L, false).build(), null)
                  .orElseThrow()
                  .confidence())
          .isEqualTo(0.50);
    }

    @Test
    void anythingDifferentOrUnknownForAFlatDoesNot() {
      MatchListing a = flat(1).build();
      assertThat(rule(a, bazosFlat(2).city("Karviná").build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).usableArea(m2("51")).build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).disposition(null).build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).price(null, true).build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).price(4_800_000L, false).build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).city(null).build(), null)).isNull();
      // both with a location: rule 2 decides, not the city
      assertThat(rule(a, flat(2).source("bazos").location(north(5000), 18.0).build(), null))
          .isNull();
    }

    @Test
    void twoDifferentKnownAgenciesDoNot() {
      MatchListing a = flat(1).agencyName("Alfa Reality").build();
      assertThat(rule(a, bazosFlat(2).agencyName("Beta Domy").build(), null)).isNull();
      assertThat(rule(a, bazosFlat(2).agencyName("ALFA reality").build(), null))
          .isEqualTo(MatchRule.CITY_AREA);
      assertThat(rule(a, bazosFlat(2).build(), null)).isEqualTo(MatchRule.CITY_AREA);
    }

    @Test
    void housesNeedTheSameLandAreaButNotAPriceOrDisposition() {
      MatchListing a = house(1).build();
      MatchListing.Builder b = house(2).source("bazos").location(null, null).disposition("4+1");
      assertThat(rule(a, b.price(null, true).build(), null)).isEqualTo(MatchRule.CITY_AREA);
      assertThat(rule(a, b.landArea(m2("620")).build(), null)).isNull();
      assertThat(rule(a, b.landArea(null).build(), null)).isNull();
    }
  }

  @Nested
  class NeverAcrossTypes {

    @Test
    void aFlatAndAHouseNeverMatchOrShareAProperty() {
      MatchListing a = flat(1).agencyRef("923-NP00023").agencyName("REMAX Easy").build();
      MatchListing b =
          house(2)
              .source("remax")
              .agencyRef("923-NP00023")
              .agencyName("REMAX Easy")
              .usableArea(m2("50"))
              .build();
      assertThat(rule(a, b, 0.0)).isNull();
      assertThat(rules.conflict(a, b, true)).isEqualTo("type");
    }

    @Test
    void unknownTypesAndRentalsNeverMatch() {
      MatchListing a = flat(1).build();
      assertThat(rule(a, flat(2).source("sreality").type("UNKNOWN").build(), 0.0)).isNull();
      assertThat(rule(a, flat(2).source("bazos").lastDetailStatus("NOT_SALE").build(), 0.0))
          .isNull();
      assertThat(
              rules.conflict(a, flat(2).source("bazos").lastDetailStatus("NOT_SALE").build(), true))
          .isEqualTo("type");
    }
  }

  @Nested
  class Conflicts {

    @Test
    void twoActiveListingsOfOneSourceConflict() {
      assertThat(rules.conflict(flat(1).build(), flat(2).build(), true)).isEqualTo("same_source");
    }

    @Test
    void oneSourceIsARelistWhenTheOlderWasGoneBeforeTheNewerAppeared() {
      MatchListing old = flat(1).status("REMOVED").removedAt(at("2026-11-01T00:00:00Z")).build();
      MatchListing later = flat(2).firstSeenAt(at("2026-11-02T00:00:00Z")).build();
      assertThat(rules.conflict(old, later, false)).isNull();
      assertThat(rules.conflict(later, old, false)).isNull();
      // up to relist-grace (3 days) of overlap
      MatchListing overlap = flat(3).firstSeenAt(at("2026-10-30T00:00:00Z")).build();
      assertThat(rules.conflict(old, overlap, false)).isNull();
      MatchListing coexisted = flat(4).firstSeenAt(at("2026-10-20T00:00:00Z")).build();
      assertThat(rules.conflict(old, coexisted, false)).isEqualTo("same_source");
      // a listing of the source's first crawl was already there
      MatchListing preExisting =
          flat(5).firstSeenAt(at("2026-11-02T00:00:00Z")).appearanceKnown(false).build();
      assertThat(rules.conflict(old, preExisting, false)).isEqualTo("same_source");
      // a SOLD_CONFIRMED listing too
      MatchListing sold =
          flat(6).status("SOLD_CONFIRMED").removedAt(at("2026-11-01T00:00:00Z")).build();
      assertThat(rules.conflict(sold, later, false)).isNull();
    }

    @Test
    void differentKnownAttributesConflict() {
      MatchListing a = flat(1).floorNp(3).build();
      assertThat(rules.conflict(a, flat(2).source("remax").disposition("2+1").build(), true))
          .isEqualTo("disposition");
      assertThat(rules.conflict(a, flat(2).source("remax").usableArea(m2("53")).build(), true))
          .isEqualTo("area");
      assertThat(rules.conflict(a, flat(2).source("remax").floorNp(5).build(), true))
          .isEqualTo("floor");
      assertThat(rules.conflict(a, flat(2).source("remax").floorNp(3).build(), true)).isNull();
      assertThat(rules.conflict(a, flat(2).source("remax").floorNp(null).build(), true)).isNull();
      assertThat(rules.conflict(a, flat(2).source("remax").city("Karviná").build(), true))
          .isEqualTo("city");
      assertThat(
              rules.conflict(
                  house(1).build(), house(2).source("remax").landArea(m2("700")).build(), true))
          .isEqualTo("land");
    }

    @Test
    void differentReferencesOfOneAgencyOrSourceConflict() {
      MatchListing a = flat(1).agencyRef("344-NP00890").agencyName("REMAX Czech Republic").build();
      MatchListing b =
          flat(2).source("remax").agencyRef("344-NP00892").agencyName("REMAX Easy").build();
      assertThat(rules.conflict(a, b, true)).isEqualTo("agency_ref");
      // other agencies may use their own numbers for the same flat
      MatchListing c =
          flat(3).source("bazos").agencyRef("137163").agencyName("STING Reality").build();
      assertThat(rules.conflict(a, c, true)).isNull();
      // one source, unknown agencies (RE/MAX sold cards): still two listings
      MatchListing sold1 =
          flat(4)
              .source("remax")
              .status("SOLD_CONFIRMED")
              .removedAt(at("2026-10-01T10:00:00Z"))
              .agencyRef("912-NP00113")
              .build();
      MatchListing sold2 =
          flat(5)
              .source("remax")
              .firstSeenAt(at("2026-10-02T10:00:00Z"))
              .agencyRef("912-NP00112")
              .build();
      assertThat(rules.conflict(sold1, sold2, false)).isEqualTo("agency_ref");
    }

    @Test
    void exactLocationsMoreThan1kmApartConflictUnlessTheReferenceIsTheSame() {
      MatchListing a = flat(1).build();
      MatchListing far = flat(2).source("remax").location(north(1200), Listings.LON).build();
      assertThat(rules.conflict(a, far, true)).isEqualTo("distance");
      MatchListing.Builder approx =
          flat(3).source("bazos").approximateLocation(true).location(north(1200), Listings.LON);
      assertThat(rules.conflict(a, approx.build(), true)).isNull();
      MatchListing refA = flat(4).agencyRef("923-NP00023").build();
      MatchListing.Builder refFar =
          flat(5).source("remax").agencyRef("923-NP00023").location(north(5000), Listings.LON);
      assertThat(rules.conflict(refA, refFar.build(), true)).isNull();
    }

    @Test
    void pricesFarApartConflictOnlyBetweenTwoActiveListings() {
      MatchListing a = flat(1).build();
      MatchListing b = flat(2).source("remax").price(3_500_000L, false).build();
      assertThat(rules.conflict(a, b, true)).isEqualTo("price");
      assertThat(rules.conflict(a, b, false)).isNull();
      assertThat(rules.conflict(a, flat(2).source("remax").price(4_000_000L, false).build(), true))
          .isNull();
    }
  }

  @Nested
  class FixM {

    @Test
    void aCardSoldBeforeTrackingMatchesOnlyByReference() {
      MatchListing sold =
          flat(1)
              .source("remax")
              .status("SOLD_CONFIRMED")
              .removedAt(at("2026-10-02T00:00:00Z"))
              .soldBeforeTracking(true)
              .agencyRef("KOS12345")
              .agencyName("Alfa Reality")
              .build();
      MatchListing active =
          flat(2).source("bazos").agencyRef("KOS99999").agencyName("Alfa Reality").build();
      assertThat(rule(sold, active, 1.7)).isNull();
      assertThat(rule(active, sold, 1.7)).isNull();
      MatchListing sameRef =
          flat(3).source("bazos").agencyRef("KOS12345").agencyName("Alfa Reality").build();
      assertThat(rule(sold, sameRef, 1.7)).isEqualTo(MatchRule.AGENCY_REF);
    }

    @Test
    void exactLocationFlatsWithAnUnknownFloorNeedAClosePriceOrTheSameAgency() {
      MatchListing a = flat(1).agencyName("Alfa Reality").build();
      MatchListing.Builder b = flat(2).source("bazos").agencyName("Beta Domy");
      assertThat(rule(a, b.price(5_100_000L, false).build(), 5.0)).isEqualTo(MatchRule.GPS_AREA);
      assertThat(rule(a, b.price(5_400_000L, false).build(), 5.0)).isNull();
      assertThat(rule(a, b.price(null, false).build(), 5.0)).isNull();
      // the same agency, or both floors known and equal, needs no price
      assertThat(rule(a, b.price(5_400_000L, false).agencyName("ALFA reality").build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
      assertThat(
              rule(flat(3).floorNp(2).build(), b.price(5_400_000L, false).floorNp(2).build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
      // houses have no floors
      assertThat(
              rule(
                  house(5).build(), house(6).source("remax").price(7_000_000L, false).build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
    }

    @Test
    void theSameReferenceOfTheSameAgencyIgnoresAreaLandAndDispositionConflicts() {
      MatchListing a = flat(1).agencyRef("N120518").agencyName("Alfa Reality").build();
      MatchListing b =
          flat(2)
              .source("bazos")
              .agencyRef("N120518")
              .agencyName("ALFA reality s.r.o.")
              .usableArea(m2("80"))
              .disposition("garsoniera")
              .build();
      assertThat(rules.conflict(a, b, true)).isNull();
      MatchListing otherAgency =
          flat(3)
              .source("bazos")
              .agencyRef("N120518")
              .agencyName("Beta Domy")
              .usableArea(m2("80"))
              .build();
      assertThat(rules.conflict(a, otherAgency, true)).isEqualTo("area");
    }

    @Test
    void aTitleNamingAnotherStreetThanTheLocalityIsAConflict() {
      MatchListing idnes =
          flat(1).titleAndLocality("Prodej bytu 2+1 56 m²", "Fiktivní, Karviná - Ráj").build();
      MatchListing sameStreet =
          flat(2)
              .source("bazos")
              .location(null, null)
              .titleAndLocality("Prodej bytu 2+1, ul. Fiktivní, Karviná", "Karviná")
              .build();
      MatchListing otherStreet =
          flat(3)
              .source("bazos")
              .location(null, null)
              .titleAndLocality("Prodej bytu 2+1, ul. Majakovského, Karviná", "Karviná")
              .build();
      assertThat(rules.conflict(idnes, sameStreet, true)).isNull();
      assertThat(rules.conflict(idnes, otherStreet, true)).isEqualTo("street");
      assertThat(rules.conflict(otherStreet, idnes, true)).isEqualTo("street");
      // the same reference of the same agency is stronger than a street in a free text
      MatchListing byRef =
          flat(4)
              .source("bazos")
              .agencyRef("N120518")
              .agencyName("Alfa Reality")
              .titleAndLocality("Prodej bytu 2+1, ul. Majakovského, Karviná", "Karviná")
              .build();
      MatchListing byRefIdnes =
          flat(5)
              .agencyRef("N120518")
              .agencyName("Alfa Reality")
              .titleAndLocality("Prodej bytu 2+1 56 m²", "Fiktivní, Karviná - Ráj")
              .build();
      assertThat(rules.conflict(byRef, byRefIdnes, true)).isNull();
    }

    @Test
    void garsonieraIsOneKkAndOneZero() {
      MatchListing a = flat(1).disposition("1+kk").build();
      assertThat(rule(a, flat(2).source("bazos").disposition("garsoniera").build(), 5.0))
          .isEqualTo(MatchRule.GPS_AREA);
      assertThat(rules.conflict(a, flat(3).source("bazos").disposition("1+0").build(), false))
          .isNull();
      assertThat(rules.conflict(a, flat(4).source("bazos").disposition("1+1").build(), false))
          .isEqualTo("disposition");
    }

    @Test
    void houseCityMatchesHaveTheirOwnConfidence() {
      MatchListing a = house(1).build();
      MatchListing.Builder b = house(2).source("bazos").location(null, null);
      assertThat(match(a, b.price(6_000_000L, false).build(), null).orElseThrow().confidence())
          .isEqualTo(0.60);
      assertThat(match(a, b.price(null, true).build(), null).orElseThrow().confidence())
          .isEqualTo(0.55);
      assertThat(match(a, b.price(5_900_000L, false).build(), null).orElseThrow().confidence())
          .isEqualTo(0.50);
    }
  }
}
