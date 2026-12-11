package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The refresher fetches only watched listings no enabled crawl covers, through the lifecycle, and
 * records one WATCHLIST run per source.
 */
@WatchlistIntegrationTest
class WatchlistRefresherIT {

  @Autowired JdbcClient jdbc;
  @Autowired WatchlistRefresher refresher;
  @Autowired SourceRegistry registry;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @Autowired
  @Qualifier("fakeDisabledAdapter")
  FakeAdapter fakeOff;

  TestListings db;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    fake.reset();
    fakeOff.reset();
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      s.reset();
    }
    WatchlistWireMock.server().resetAll();
  }

  /** A watched listing of {@code source} that only the watchlist covers. */
  long watchedOnly(String source, String externalId, Object... overrides) {
    Object[] base = {
      "source",
      source,
      "partition_key",
      null,
      "top_floor",
      null,
      "top_floor_evidence",
      null,
      "floor_np",
      null,
      "floors_total",
      null
    };
    Object[] all = new Object[base.length + overrides.length];
    System.arraycopy(base, 0, all, 0, base.length);
    System.arraycopy(overrides, 0, all, base.length, overrides.length);
    long id = db.listing(externalId, all);
    db.watch(id, true, null);
    return id;
  }

  static DetailResult attic(ListingRef ref, long price) {
    ListingSummary fields =
        ListingSummary.builder(ref.externalId(), ref.url(), PropertyType.FLAT)
            .price(Price.of(price))
            .build();
    return new DetailResult.Active(
        new ListingDetail(fields, 4, null, null, "Prodej podkrovního bytu.", null, null));
  }

  Map<String, Object> listing(long id) {
    return jdbc.sql("select * from listing where id = :id").param("id", id).query().singleRow();
  }

  List<Map<String, Object>> runs() {
    return jdbc.sql("select * from crawl_run order by id").query().listOfRows();
  }

  @Test
  void onlyUncoveredListingsAreFetchedAndAWatchlistRunIsRecorded() {
    long stale = watchedOnly("fake", "stale", "detail_fetched_at", "2026-12-01T10:00:00Z");
    long fresh = watchedOnly("fake", "fresh");
    long covered = db.listing("covered", "source", "fake");
    db.watch(covered, true, null);
    watchedOnly("fakeoff", "disabled");
    watchedOnly("sreality", "9000000006", "property_type", "UNKNOWN");
    long unwatched = db.listing("unwatched", "source", "fake", "partition_key", null);
    db.watch(unwatched, false, null);
    db.listing("notwatched", "source", "fake", "partition_key", null);
    watchedOnly(
        "fake",
        "removed",
        "status",
        "REMOVED",
        "removed_at",
        "2026-12-02T10:00:00Z",
        "removal_evidence",
        "http_404");
    fake.onDetail((ref, ctx) -> attic(ref, 4_800_000L));

    WatchlistRefresher.Report report = refresher.refresh();

    // never fetched first, then the least recently fetched
    assertThat(fake.detailCalls()).extracting(ListingRef::listingId).containsExactly(fresh, stale);
    assertThat(fakeOff.detailCalls()).isEmpty();
    if (registry.find("sreality").orElseThrow() instanceof TestSrealityAdapter s) {
      assertThat(s.detailCalls()).isEmpty();
    }
    assertThat(WatchlistWireMock.server().getAllServeEvents()).isEmpty();
    assertThat(report.ran()).isTrue();
    assertThat(report.skipped()).isEqualTo(3); // covered, disabled, sreality
    assertThat(report.runs()).hasSize(1);
    WatchlistFetcher.Report run = report.runs().getFirst();
    assertThat(run.source()).isEqualTo("fake");
    assertThat(run.status()).isEqualTo("COMPLETE");
    assertThat(run.attempted()).isEqualTo(2);
    assertThat(run.outcome(fresh)).isEqualTo("fetched");

    List<Map<String, Object>> runs = runs();
    assertThat(runs).hasSize(1);
    Map<String, Object> r = runs.getFirst();
    assertThat(r.get("id")).isEqualTo(run.runId());
    assertThat(r.get("source")).isEqualTo("fake");
    assertThat(r.get("kind")).isEqualTo("WATCHLIST");
    assertThat(r.get("partition")).isNull();
    assertThat(r.get("mode")).isNull();
    assertThat(r.get("status")).isEqualTo("COMPLETE");
    assertThat(r.get("finished_at")).isNotNull();
    assertThat(r.get("seen")).isEqualTo(2);
    assertThat(r.get("items_scanned")).isEqualTo(2);
    assertThat(r.get("changed")).isEqualTo(2);
    assertThat(r.get("errors")).isEqualTo(0);
    assertThat(r.get("requests")).isEqualTo(0);

    Map<String, Object> l = listing(fresh);
    assertThat(l.get("price_czk")).isEqualTo(4_800_000L);
    assertThat(l.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat(l.get("detail_fetched_at")).isNotNull();
    assertThat(l.get("partition_key")).isNull();
    // rule 11 through the application's classifier: floor 4 of ?, attic phrase -> YES/text
    assertThat(l.get("top_floor")).isEqualTo("YES");
    assertThat(l.get("top_floor_evidence")).isEqualTo("text");
    assertThat(
            jdbc.sql("select count(*) from listing_price where listing_id = :id")
                .param("id", fresh)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(listing(covered).get("last_detail_status")).isNull();
  }

  @Test
  void aNotFoundDetailRemovesTheListingAndErrorsMakeTheRunPartial() {
    long gone = watchedOnly("fake", "gone");
    long broken = watchedOnly("fake", "broken");
    fake.onDetail((ref, ctx) ->
        ref.listingId() == gone
            ? new DetailResult.NotFound(404, "http_404")
            : new DetailResult.Error("parse failed", 200));

    WatchlistFetcher.Report run = refresher.refresh().runs().getFirst();

    assertThat(run.status()).isEqualTo("PARTIAL");
    assertThat(run.errors()).isEqualTo(1);
    assertThat(run.outcome(broken)).isEqualTo("error: parse failed");
    assertThat(listing(gone).get("status")).isEqualTo("REMOVED");
    assertThat(listing(gone).get("removal_evidence")).isEqualTo("http_404");
    assertThat(listing(broken).get("status")).isEqualTo("ACTIVE");
    assertThat(listing(broken).get("last_detail_status")).isEqualTo("ERROR");
    assertThat(runs().getFirst().get("incomplete_reason")).isEqualTo("detail-errors: 1");

    // a REMOVED listing is not fetched again
    fake.reset();
    fake.onDetail((ref, ctx) -> attic(ref, 1L));
    refresher.refresh();
    assertThat(fake.detailCalls()).extracting(ListingRef::listingId).containsExactly(broken);
  }

  @Test
  void aBlockedSourceStopsItsRunAsFailed() {
    long first = watchedOnly("fake", "a");
    long second = watchedOnly("fake", "b");
    fake.onDetail((ref, ctx) -> {
      throw new SourceBlockedException("localhost", 429, URI.create("http://localhost/x"));
    });

    WatchlistFetcher.Report run = refresher.refresh().runs().getFirst();

    assertThat(run.status()).isEqualTo("FAILED");
    assertThat(fake.detailCalls()).hasSize(1);
    assertThat(run.outcome(first)).isEqualTo("failed: source-blocked: HTTP 429");
    assertThat(run.outcome(second)).startsWith("not fetched");
    Map<String, Object> r = runs().getFirst();
    assertThat(r.get("status")).isEqualTo("FAILED");
    assertThat(r.get("incomplete_reason")).isEqualTo("source-blocked: HTTP 429");
    assertThat(listing(first).get("last_detail_status")).isNull();
  }
}
