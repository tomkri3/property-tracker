package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * V12: the lifecycle writes a {@code listing_event} row at the point where status, reservation or
 * relist count change, and none where nothing changes or the listing is first seen.
 */
@CrawlIntegrationTest
class ListingEventIT {

  static final String SRC = "evt";
  static final Partition FLAT = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run restart identity cascade")
        .update();
    clock.set(Instant.parse("2026-12-10T08:00:00Z"));
  }

  RunSink run(boolean activeClearsReserved) {
    clock.advance(Duration.ofMinutes(10));
    return lifecycle.openSink(
        new CrawlScope(SRC, FLAT, CrawlMode.FULL, 1, lifecycle.now(), activeClearsReserved));
  }

  static ListingSummary.Builder card(String id, long price) {
    return ListingSummary.builder(id, "https://example.test/detail/" + id, PropertyType.FLAT)
        .price(Price.of(price));
  }

  long id(String externalId) {
    return jdbc.sql("select id from listing where external_id = :e")
        .param("e", externalId)
        .query(Long.class)
        .single();
  }

  ListingRef ref(String externalId) {
    return new ListingRef(
        id(externalId), externalId, "https://example.test/detail/" + externalId, PropertyType.FLAT);
  }

  /** kind[:old>new] of the listing's events, oldest first. */
  List<String> events(String externalId) {
    return jdbc.sql(
            """
            select kind || coalesce(':' || old_value, '') || coalesce('>' || new_value, '')
            from listing_event where listing_id = :id order by id
            """)
        .param("id", id(externalId))
        .query(String.class)
        .list();
  }

  @Test
  void aNewListingAndAnUnchangedOneWriteNothing() {
    run(true).accept(card("a", 1).build());
    run(true).accept(card("a", 1).build());
    run(true).accept(card("a", 2).build()); // a price change is listing_price, not an event

    assertThat(events("a")).isEmpty();
  }

  @Test
  void aListingFirstSeenReservedOrSoldWritesNothing() {
    RunSink r = run(true);
    r.accept(card("res", 1).state(ListingState.RESERVED).build());
    r.accept(card("sold", 1).state(ListingState.SOLD).build());

    assertThat(events("res")).isEmpty();
    assertThat(events("sold")).isEmpty();
  }

  @Test
  void reservedOnAndOffAreEvents() {
    run(true).accept(card("a", 1).build());
    run(true).accept(card("a", 1).state(ListingState.RESERVED).build());
    run(true).accept(card("a", 1).state(ListingState.RESERVED).build()); // still reserved
    run(true).accept(card("a", 1).build());

    assertThat(events("a")).containsExactly("RESERVED", "UNRESERVED");
  }

  @Test
  void goneFromMissingIsRemovedWithItsEvidence() {
    run(true).accept(card("a", 1).build());
    lifecycle.markMissing(SRC, FLAT, run(true).scope().runStartedAt());
    lifecycle.applyDetail(
        ref("a"),
        new DetailResult.Inactive(LocalDate.of(2026, 12, 9), RemovalEvidence.IDNES_INACTIVE_PAGE));

    assertThat(events("a"))
        .containsExactly("REMOVED:MISSING>" + RemovalEvidence.IDNES_INACTIVE_PAGE);
    Instant at =
        jdbc.sql("select occurred_at from listing_event")
            .query(OffsetDateTime.class)
            .single()
            .toInstant();
    assertThat(at)
        .as("the detection time, from the service clock")
        .isBetween(Instant.parse("2026-12-10T08:20:00Z"), Instant.parse("2026-12-10T08:21:00Z"));
  }

  @Test
  void goneTwoRunsInARowIsRemovedOnceWhenTheDetailErrors() {
    run(true).accept(card("a", 1).build());
    for (int i = 0; i < 2; i++) {
      lifecycle.markMissing(SRC, FLAT, run(true).scope().runStartedAt());
    }
    lifecycle.applyDetail(ref("a"), new DetailResult.Error("timeout", null));
    lifecycle.applyDetail(ref("a"), new DetailResult.Error("timeout", null));

    assertThat(events("a")).containsExactly("REMOVED:MISSING>absent_2_runs");
  }

  @Test
  void aSoldDetailIsSoldConfirmed() {
    run(true).accept(card("a", 1).build());
    lifecycle.applyDetail(ref("a"), new DetailResult.Sold(null, RemovalEvidence.REMAX_SOLD_BADGE));

    assertThat(events("a")).containsExactly("SOLD_CONFIRMED:ACTIVE>remax_sold_badge");
  }

  @Test
  void aListingSeenAgainAfterARemovalIsRelisted() {
    run(true).accept(card("a", 1).build());
    lifecycle.applyDetail(ref("a"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
    run(true).accept(card("a", 1).build());

    assertThat(events("a")).containsExactly("REMOVED:ACTIVE>http_404", "RELISTED:REMOVED>ACTIVE");
  }

  @Test
  void reconcileWritesReservedAndUnreservedInBulk() {
    RunSink full = run(false);
    full.accept(card("kept", 1).build());
    full.accept(card("hidden", 1).build());
    jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, finished_at, status)
            values (:s, :p, 'FULL', 'FULL', :t, :t, 'COMPLETE')
            """)
        .param("s", SRC)
        .param("p", FLAT.key())
        .param("t", OffsetDateTime.ofInstant(full.scope().runStartedAt(), ZoneOffset.UTC))
        .update();
    jdbc.sql("update listing set reserved = true where external_id = 'kept'").update();

    RunSink reconcile = run(false);
    reconcile.accept(card("kept", 1).build());
    lifecycle.reconcileReserved(SRC, FLAT, reconcile.scope().runStartedAt());

    assertThat(events("hidden")).containsExactly("RESERVED");
    assertThat(events("kept")).containsExactly("UNRESERVED");
  }
}
