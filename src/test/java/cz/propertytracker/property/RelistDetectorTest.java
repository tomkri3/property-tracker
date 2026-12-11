package cz.propertytracker.property;

import static cz.propertytracker.property.Listings.at;
import static cz.propertytracker.property.Listings.flat;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link RelistDetector}: the 60-day window, the grace, unknown appearances, sold listings. */
class RelistDetectorTest {

  final RelistDetector detector = new RelistDetector(Duration.ofDays(60), Duration.ofDays(3));

  static final MatchListing REMOVED =
      flat(1)
          .status("REMOVED")
          .firstSeenAt(at("2026-09-01T10:00:00Z"))
          .removedAt(at("2026-11-01T10:00:00Z"))
          .build();

  RelistDetector.Relist relist(MatchListing r, MatchListing... others) {
    List<MatchListing> members = new java.util.ArrayList<>(List.of(others));
    members.add(r);
    return detector.relist(r, members);
  }

  static MatchListing newer(long id, String firstSeen) {
    return flat(id).source("bezrealitky").firstSeenAt(at(firstSeen)).build();
  }

  @Test
  void aListingWithinSixtyDaysAfterTheRemovalRelistsIt() {
    MatchListing n = newer(2, "2026-11-20T10:00:00Z");
    assertThat(relist(REMOVED, n))
        .isEqualTo(new RelistDetector.Relist(at("2026-11-20T10:00:00Z"), 2L));
    assertThat(relist(REMOVED, newer(3, "2026-12-31T10:00:00Z")).relistedAsListingId())
        .isEqualTo(3L);
  }

  @Test
  void aListingMoreThanSixtyDaysLaterDoesNot() {
    assertThat(relist(REMOVED, newer(2, "2026-12-31T10:00:01Z")))
        .isEqualTo(RelistDetector.Relist.NONE);
  }

  @Test
  void aListingUpToThreeDaysBeforeTheRemovalCountsButNotEarlier() {
    // the removal is detected late, a re-post may overlap a little
    assertThat(relist(REMOVED, newer(2, "2026-10-29T10:00:00Z")).relistedAsListingId())
        .isEqualTo(2L);
    assertThat(relist(REMOVED, newer(2, "2026-10-29T09:59:59Z")))
        .isEqualTo(RelistDetector.Relist.NONE);
  }

  @Test
  void theEarliestLaterListingWins() {
    assertThat(relist(REMOVED, newer(5, "2026-12-01T10:00:00Z"), newer(4, "2026-11-10T10:00:00Z")))
        .isEqualTo(new RelistDetector.Relist(at("2026-11-10T10:00:00Z"), 4L));
  }

  @Test
  void theListingDateOfThePortalCountsAsTheAppearance() {
    MatchListing n =
        flat(2)
            .source("bezrealitky")
            .firstSeenAt(at("2026-11-20T10:00:00Z"))
            .sourceCreatedAt(at("2026-10-15T10:00:00Z"))
            .build();
    // it was listed before the removal (and before the grace): a parallel listing, no relist
    assertThat(relist(REMOVED, n)).isEqualTo(RelistDetector.Relist.NONE);
  }

  @Test
  void aListingOfTheFirstCrawlOfItsSourceRelistsNothing() {
    MatchListing n =
        flat(2)
            .source("bazos")
            .firstSeenAt(at("2026-11-02T10:00:00Z"))
            .appearanceKnown(false)
            .build();
    assertThat(relist(REMOVED, n)).isEqualTo(RelistDetector.Relist.NONE);
  }

  @Test
  void aSoldListingIsFlaggedToo() {
    MatchListing sold =
        flat(1)
            .source("remax")
            .status("SOLD_CONFIRMED")
            .removedAt(at("2026-11-01T10:00:00Z"))
            .build();
    assertThat(relist(sold, newer(2, "2026-11-05T10:00:00Z")).relistedAsListingId()).isEqualTo(2L);
  }

  @Test
  void activeListingsAndOlderListingsAreNeverRelisted() {
    MatchListing active = flat(1).build();
    assertThat(relist(active, newer(2, "2026-11-05T10:00:00Z")))
        .isEqualTo(RelistDetector.Relist.NONE);
    MatchListing older = newer(3, "2026-08-01T10:00:00Z");
    assertThat(relist(REMOVED, older)).isEqualTo(RelistDetector.Relist.NONE);
  }
}
