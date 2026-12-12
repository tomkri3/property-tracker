package cz.propertytracker.crawl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.RequestBudgetExceededException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.interest.InterestProfileSeeder;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.support.WireMockSupport;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;

/** {@link CrawlRunner} with fake adapters on PostGIS. */
@CrawlIntegrationTest
class CrawlRunnerIT {

  static WireMockServer wm;

  @Autowired CrawlRunner runner;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;
  @Autowired InterestProfileSeeder interestProfiles;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @BeforeAll
  static void startWireMock() {
    wm = WireMockSupport.start();
  }

  @AfterAll
  static void stopWireMock() {
    wm.stop();
  }

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run restart identity cascade")
        .update();
    fake.reset();
    wm.resetAll();
    // the configured profiles (7,000,000 Kč for both types); other test classes change them
    interestProfiles.seed();
  }

  // --- helpers -------------------------------------------------------------------------------

  CrawlRunner.SourceRunReport run(CrawlMode mode, Integer detailCap) throws Exception {
    clock.advance(Duration.ofMinutes(30));
    return runner.start("fake", mode, detailCap).completion().get(30, TimeUnit.SECONDS);
  }

  static ListingSummary summary(Partition p, String id) {
    return ListingSummary.builder(id, "https://example.test/" + id, p.type())
        .price(Price.of(2_000_000))
        .build();
  }

  /** Emits {@code ids} into the flats partition, nothing into houses, and reports totals. */
  static FakeAdapter.Crawl emitting(
      List<String> flats, Integer siteTotal, int scanned, boolean end) {
    return (p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        flats.forEach(id -> sink.accept(summary(p, id)));
        return new CrawlResult(siteTotal, 3, scanned, end, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    };
  }

  Map<String, Object> runRow(long id) {
    return jdbc.sql("select * from crawl_run where id = :id").param("id", id).query().singleRow();
  }

  String status(String externalId) {
    return jdbc.sql("select status from listing where external_id = :e")
        .param("e", externalId)
        .query(String.class)
        .single();
  }

  // --- completeness --------------------------------------------------------------------------

  @Test
  void completeRunWritesEveryCounter() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        sink.accept(summary(p, "a"));
        sink.accept(summary(p, "b"));
        sink.accept(summary(p, "a"));
        // 2 parse errors of 249 scanned cards: within 1% (FIX-D)
        return new CrawlResult(250, 5, 249, true, 2, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 0);

    assertThat(report.partitions())
        .extracting(CrawlRunner.PartitionReport::status)
        .containsExactly(RunStatus.COMPLETE, RunStatus.COMPLETE);
    Map<String, Object> flats = runRow(report.partitions().getFirst().runId());
    assertThat(flats)
        .containsEntry("source", "fake")
        .containsEntry("partition", "SALE/FLAT/MSK")
        .containsEntry("kind", "FULL")
        .containsEntry("mode", "FULL")
        .containsEntry("status", "COMPLETE")
        .containsEntry("site_total", 250)
        .containsEntry("seen", 2)
        .containsEntry("new", 2)
        .containsEntry("changed", 0)
        .containsEntry("items_scanned", 249)
        .containsEntry("pages", 5)
        .containsEntry("requests", 0)
        .containsEntry("errors", 0)
        .containsEntry("parse_errors", 2);
    assertThat(flats.get("finished_at")).isNotNull();
    assertThat(flats.get("incomplete_reason")).isNull();
    assertThat(report.detail()).isNull();
  }

  @Test
  void notReachingTheEndIsPartialAndMarksNothingMissing() throws Exception {
    fake.onCrawl(emitting(List.of("a", "b"), 2, 2, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(List.of("a"), 2, 1, false));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 0);

    CrawlRunner.PartitionReport flats = report.partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason()).isEqualTo("not-reached-end");
    assertThat(status("b")).isEqualTo("ACTIVE");
  }

  @Test
  void outOfToleranceIsPartialWithinIsComplete() throws Exception {
    fake.onCrawl(emitting(List.of("a"), 100, 97, true));
    CrawlRunner.PartitionReport out = run(CrawlMode.FULL, 0).partitions().getFirst();
    assertThat(out.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(out.incompleteReason()).startsWith("out-of-tolerance: scanned 97 of 100");

    fake.onCrawl(emitting(List.of("a"), 100, 102, true));
    assertThat(run(CrawlMode.FULL, 0).partitions().getFirst().status())
        .isEqualTo(RunStatus.COMPLETE);
  }

  @Test
  void anIncompleteReasonOrAMissingTotalIsPartial() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> new CrawlResult(10, 7, 10, true, 0, "max-pages"));
    assertThat(run(CrawlMode.FULL, 0).partitions().getFirst().incompleteReason())
        .isEqualTo("max-pages");

    fake.onCrawl((p, m, ctx, sink) -> new CrawlResult(null, 1, 10, true, 0, null));
    CrawlRunner.PartitionReport noTotal = run(CrawlMode.FULL, 0).partitions().getFirst();
    assertThat(noTotal.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(noTotal.incompleteReason()).isEqualTo("no-site-total");
  }

  @Test
  void aFailedFetchIsPartial() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      sink.accept(summary(p, p.type() + "-x"));
      throw new FetchFailedException(URI.create("http://localhost/x"), 503, "gave up", null);
    });
    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 0);
    CrawlRunner.PartitionReport flats = report.partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason()).isEqualTo("fetch-failed: http://localhost/x");
    assertThat(flats.seen()).isEqualTo(1);
    assertThat(runRow(flats.runId())).containsEntry("errors", 1);
  }

  @Test
  void blockedIsFailedSkipsTheRestAndTheDetails() throws Exception {
    fake.onCrawl(emitting(List.of("a"), 1, 1, true));
    run(CrawlMode.FULL, 0); // "a" now waits for its first detail
    fake.onCrawl((p, m, ctx, sink) -> {
      throw new SourceBlockedException("localhost", 429, URI.create("http://localhost/p"));
    });

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 5);

    assertThat(report.partitions())
        .extracting(CrawlRunner.PartitionReport::status)
        .containsExactly(RunStatus.FAILED, RunStatus.FAILED);
    assertThat(report.partitions().get(0).incompleteReason()).isEqualTo("source-blocked: HTTP 429");
    assertThat(report.partitions().get(1).incompleteReason()).startsWith("skipped: source blocked");
    assertThat(runRow(report.partitions().get(0).runId()).get("error_message").toString())
        .contains("blocked by localhost: HTTP 429");
    assertThat(fake.contexts()).hasSize(3); // 2 in the first run, 1 in the blocked run
    assertThat(report.detail()).isNull();
    assertThat(fake.detailCalls()).isEmpty();
  }

  @Test
  void theRequestCapStopsTheSourceAsPartial() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      throw new RequestBudgetExceededException("fake", 50);
    });
    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 5);
    assertThat(report.partitions())
        .extracting(CrawlRunner.PartitionReport::status)
        .containsExactly(RunStatus.PARTIAL, RunStatus.PARTIAL);
    assertThat(report.partitions().get(1).incompleteReason()).startsWith("skipped: request cap");
    assertThat(report.detail()).isNull();
  }

  @Test
  void anUnexpectedExceptionIsFailed() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      throw new IllegalStateException("parser bug");
    });
    CrawlRunner.PartitionReport flats = run(CrawlMode.FULL, 0).partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.FAILED);
    assertThat(runRow(flats.runId()).get("error_message").toString()).contains("parser bug");
  }

  @Test
  void aStorageErrorMakesTheRunPartial() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        sink.accept(
            ListingSummary.builder("huge", "https://example.test/huge", PropertyType.FLAT)
                .usableAreaM2(new BigDecimal("999999999999"))
                .build());
      }
      return new CrawlResult(1, 1, 1, true, 0, null);
    });
    CrawlRunner.PartitionReport flats = run(CrawlMode.FULL, 0).partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason()).isEqualTo("sink-errors: 1");
  }

  // --- lifecycle after the crawl -------------------------------------------------------------

  @Test
  void aCompleteFullRunMarksMissingANewestRunDoesNot() throws Exception {
    fake.onCrawl(emitting(List.of("a", "b"), 2, 2, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(List.of("a"), 1, 1, true));

    run(CrawlMode.NEWEST, 0);
    assertThat(status("b")).isEqualTo("ACTIVE");

    run(CrawlMode.FULL, 0);
    assertThat(status("b")).isEqualTo("MISSING");
  }

  @Test
  void aCompleteReconcileRunSetsReservedAndNeverMarksMissing() throws Exception {
    fake.onCrawl(emitting(List.of("a", "b"), 2, 2, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(List.of("a"), 1, 1, true));
    run(CrawlMode.RECONCILE, 0);
    Map<String, Object> b =
        jdbc.sql("select status, reserved from listing where external_id = 'b'")
            .query()
            .singleRow();
    assertThat(b).containsEntry("status", "ACTIVE").containsEntry("reserved", true);
    assertThat(
            jdbc.sql("select reserved from listing where external_id = 'a'")
                .query(Boolean.class)
                .single())
        .isFalse();
  }

  // --- collapse guard (FIX-B) ----------------------------------------------------------------

  static List<String> ids(String prefix, int n) {
    return IntStream.range(0, n).mapToObj(i -> prefix + i).toList();
  }

  int count(String sql) {
    return jdbc.sql(sql).query(Integer.class).single();
  }

  /** R1: a site answering "0 results" (no cards, no next page) passes rule 4 on its own. */
  @Test
  void aCollapsedSiteTotalDoesNotMarkThePartitionMissing() throws Exception {
    fake.onCrawl(emitting(ids("L", 50), 50, 50, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl((p, m, ctx, sink) -> new CrawlResult(0, 1, 0, true, 0, null));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 0);

    CrawlRunner.PartitionReport flats = report.partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason())
        .isEqualTo("collapse-empty: 0 listings seen, the partition has 50 active");
    // houses had no listings: an empty partition that stays empty is COMPLETE
    assertThat(report.partitions().get(1).status()).isEqualTo(RunStatus.COMPLETE);
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isZero();
  }

  @Test
  void aLargeDropIsRefusedUntilItHoldsForThreeRuns() throws Exception {
    fake.onCrawl(emitting(ids("L", 50), 50, 50, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(ids("L", 20), 20, 20, true)); // a markup change: 60% fewer

    for (int i = 0; i < CollapseGuard.CONFIRM_RUNS; i++) {
      CrawlRunner.PartitionReport refused = run(CrawlMode.FULL, 0).partitions().getFirst();
      assertThat(refused.status()).isEqualTo(RunStatus.PARTIAL);
      assertThat(refused.incompleteReason())
          .isEqualTo("collapse-drop: seen 20, the last complete run saw 50 (-60.0%, max 30.0%)");
      assertThat(count("select count(*) from listing where status = 'MISSING'")).isZero();
    }

    // the third run in a row at the new level: it is real
    assertThat(run(CrawlMode.FULL, 0).partitions().getFirst().status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isEqualTo(30);
  }

  @Test
  void aDropWithinTheThresholdIsComplete() throws Exception {
    fake.onCrawl(emitting(ids("L", 50), 50, 50, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(ids("L", 36), 36, 36, true)); // -28%
    assertThat(run(CrawlMode.FULL, 0).partitions().getFirst().status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isEqualTo(14);
  }

  @Test
  void aReconcileRunThatSeesNothingReservesNothing() throws Exception {
    fake.onCrawl(emitting(ids("L", 10), 10, 10, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl((p, m, ctx, sink) -> new CrawlResult(0, 1, 0, true, 0, null));
    CrawlRunner.PartitionReport flats = run(CrawlMode.RECONCILE, 0).partitions().getFirst();
    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason()).startsWith("collapse-empty:");
    assertThat(count("select count(*) from listing where reserved")).isZero();
  }

  static CollapseGuard.PreviousRun refusedDrop(int seen) {
    return new CollapseGuard.PreviousRun(
        "collapse-drop: seen " + seen + ", the last complete run saw 100", seen);
  }

  static CollapseGuard.PreviousRun refusedEmpty() {
    return new CollapseGuard.PreviousRun(
        "collapse-empty: 0 listings seen, the partition has 50 active", 0);
  }

  @Test
  void theCollapseRuleIsPure() {
    OptionalInt none = OptionalInt.empty();
    OptionalInt hundred = OptionalInt.of(100);
    // 0 seen: refused while active listings exist, also without any history
    assertThat(CollapseGuard.reason(0, 3, none, List.of(), 30)).startsWith("collapse-empty:");
    assertThat(CollapseGuard.reason(0, 0, none, List.of(), 30)).isNull();
    // a drop: more than the threshold and at least MIN_DROP listings
    assertThat(CollapseGuard.reason(70, 0, hundred, List.of(), 30)).isNull();
    assertThat(CollapseGuard.reason(69, 0, hundred, List.of(), 30)).startsWith("collapse-drop:");
    assertThat(CollapseGuard.reason(69, 0, hundred, List.of(), 50)).isNull();
    assertThat(CollapseGuard.reason(1, 0, OptionalInt.of(5), List.of(), 30)).isNull();
    assertThat(CollapseGuard.reason(0, 0, OptionalInt.of(5), List.of(), 30))
        .startsWith("collapse-drop:");
    // accepted after two refused runs in a row, not after one or an interrupted series
    CollapseGuard.PreviousRun refused = refusedDrop(40);
    assertThat(CollapseGuard.reason(40, 0, hundred, List.of(refused, refused), 30)).isNull();
    assertThat(CollapseGuard.reason(40, 0, hundred, List.of(refused), 30)).isNotNull();
    assertThat(
            CollapseGuard.reason(
                40,
                0,
                hundred,
                Arrays.asList(refused, new CollapseGuard.PreviousRun(null, 100)),
                30))
        .isNotNull();
    assertThat(
            CollapseGuard.reason(
                40,
                0,
                hundred,
                List.of(refused, new CollapseGuard.PreviousRun("fetch-failed: x", 40)),
                30))
        .isNotNull();
  }

  /** Re-review (FIX-D): the confirming runs must have seen the same level, within 10%. */
  @Test
  void onlyRunsAtTheSameLevelConfirmACollapse() {
    OptionalInt hundred = OptionalInt.of(100);
    // 100 -> 60 -> 60 -> 3: the two refused runs saw 60, not 3
    assertThat(CollapseGuard.reason(3, 0, hundred, List.of(refusedDrop(60), refusedDrop(60)), 30))
        .startsWith("collapse-drop: seen 3,");
    assertThat(CollapseGuard.reason(3, 0, hundred, List.of(refusedDrop(3), refusedDrop(60)), 30))
        .isNotNull();
    assertThat(CollapseGuard.reason(3, 0, hundred, List.of(refusedDrop(3), refusedDrop(3)), 30))
        .isNull();
    // within 10% of the largest (or one listing) is the same level; more is not
    assertThat(CollapseGuard.reason(40, 0, hundred, List.of(refusedDrop(44), refusedDrop(41)), 30))
        .isNull();
    assertThat(CollapseGuard.reason(40, 0, hundred, List.of(refusedDrop(45), refusedDrop(41)), 30))
        .isNotNull();
    assertThat(CollapseGuard.reason(4, 0, hundred, List.of(refusedDrop(3), refusedDrop(4)), 30))
        .isNull();
    assertThat(
            CollapseGuard.reason(
                40,
                0,
                hundred,
                List.of(
                    refusedDrop(40), new CollapseGuard.PreviousRun("collapse-drop: seen 40", null)),
                30))
        .isNotNull();
    assertThat(CollapseGuard.confirmed(10, List.of(refusedDrop(10)))).isFalse();
  }

  /** Re-review (FIX-D): an empty partition was never accepted, also when it really emptied. */
  @Test
  void anEmptyPartitionIsAcceptedOnceItHeldForThreeRuns() {
    OptionalInt fifty = OptionalInt.of(50);
    assertThat(CollapseGuard.reason(0, 50, fifty, List.of(), 30)).startsWith("collapse-empty:");
    assertThat(CollapseGuard.reason(0, 50, fifty, List.of(refusedEmpty()), 30))
        .startsWith("collapse-empty:");
    assertThat(CollapseGuard.reason(0, 50, fifty, List.of(refusedEmpty(), refusedEmpty()), 30))
        .isNull();
    // a run that still saw listings does not confirm an empty one
    assertThat(CollapseGuard.reason(0, 50, fifty, List.of(refusedEmpty(), refusedDrop(30)), 30))
        .startsWith("collapse-empty:");
  }

  @Test
  void anEmptyPartitionRefusedThreeTimesInARowMarksItsListingsMissing() throws Exception {
    fake.onCrawl(emitting(ids("L", 50), 50, 50, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl((p, m, ctx, sink) -> new CrawlResult(0, 1, 0, true, 0, null));

    for (int i = 0; i < CollapseGuard.CONFIRM_RUNS; i++) {
      CrawlRunner.PartitionReport refused = run(CrawlMode.FULL, 0).partitions().getFirst();
      assertThat(refused.status()).isEqualTo(RunStatus.PARTIAL);
      assertThat(refused.incompleteReason()).startsWith("collapse-empty:");
      assertThat(count("select count(*) from listing where status = 'MISSING'")).isZero();
    }

    assertThat(run(CrawlMode.FULL, 0).partitions().getFirst().status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isEqualTo(50);
  }

  @Test
  void aDropIsNotConfirmedByRunsAtAnotherLevel() throws Exception {
    fake.onCrawl(emitting(ids("L", 100), 100, 100, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(ids("L", 60), 60, 60, true));
    run(CrawlMode.FULL, 0);
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(ids("L", 3), 3, 3, true));

    CrawlRunner.PartitionReport three = run(CrawlMode.FULL, 0).partitions().getFirst();

    assertThat(three.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(three.incompleteReason())
        .startsWith("collapse-drop: seen 3, the last complete run saw 100");
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isZero();
  }

  /** Re-review (FIX-D): parse errors bypassed rule 4 for every source but bazos. */
  @Test
  void moreThanOnePercentParseErrorsIsPartial() {
    CrawlRunner.Decision two =
        CrawlRunner.decide(new CrawlResult(100, 5, 100, true, 2, null), null, 2.0, 0);
    assertThat(two.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(two.incompleteReason()).isEqualTo("parse-errors: 2 of 100 cards (max 1.0%)");
    assertThat(
            CrawlRunner.decide(new CrawlResult(100, 5, 100, true, 1, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(
            CrawlRunner.decide(new CrawlResult(144, 7, 144, true, 1, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(CrawlRunner.decide(new CrawlResult(50, 3, 50, true, 1, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.PARTIAL);
    assertThat(CrawlRunner.tooManyParseErrors(1, 0)).isTrue();
    assertThat(CrawlRunner.tooManyParseErrors(0, 0)).isFalse();
  }

  @Test
  void aFullRunWithTooManyParseErrorsMarksNothingMissing() throws Exception {
    fake.onCrawl(emitting(ids("L", 50), 50, 50, true));
    run(CrawlMode.FULL, 0);
    // a markup change: 10 cards counted as scanned but not parsed (RE/MAX since FIX-B)
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        ids("L", 40).forEach(id -> sink.accept(summary(p, id)));
        return new CrawlResult(50, 3, 50, true, 10, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });

    CrawlRunner.PartitionReport flats = run(CrawlMode.FULL, 0).partitions().getFirst();

    assertThat(flats.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(flats.incompleteReason()).isEqualTo("parse-errors: 10 of 50 cards (max 1.0%)");
    assertThat(count("select count(*) from listing where status = 'MISSING'")).isZero();
  }

  @Test
  void theDropThresholdComesFromTheSourceElseTheCrawlKeyElse30() {
    MockEnvironment env = new MockEnvironment();
    CollapseGuard guard = new CollapseGuard(env, null, null);
    assertThat(guard.maxDropPct("bazos")).isEqualTo(30.0);
    env.setProperty("tracker.crawl.collapse-max-drop-pct", "40");
    assertThat(guard.maxDropPct("bazos")).isEqualTo(40.0);
    env.setProperty("tracker.sources.bazos.collapse-max-drop-pct", "25.5");
    assertThat(guard.maxDropPct("bazos")).isEqualTo(25.5);
    assertThat(guard.maxDropPct("idnes")).isEqualTo(40.0);
  }

  // --- detail queue --------------------------------------------------------------------------

  @Test
  void theDetailQueueRunsMissingFirstThenNewUpToTheCap() throws Exception {
    fake.onCrawl(emitting(List.of("old1", "old2", "gone"), 3, 3, true));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emitting(List.of("old1", "old2"), 2, 2, true));
    run(CrawlMode.FULL, 0); // "gone" is MISSING now
    fake.onCrawl(emitting(List.of("old1", "old2", "new1", "new2"), 4, 4, true));
    fake.onDetail((ref, ctx) ->
        ref.externalId().equals("gone")
            ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
            : new DetailResult.Active(
                new ListingDetail(
                    ListingSummary.builder(ref.externalId(), ref.url(), ref.type()).build(),
                    2,
                    4,
                    null,
                    null,
                    null,
                    null)));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 4);

    assertThat(fake.detailCalls())
        .extracting(ListingRef::externalId)
        .containsExactly("gone", "new2", "new1", "old2");
    assertThat(report.detail().attempted()).isEqualTo(4);
    assertThat(report.detail().status()).isEqualTo(RunStatus.COMPLETE);
    Map<String, Object> detailRun = runRow(report.detail().runId());
    assertThat(detailRun)
        .containsEntry("kind", "DETAIL")
        .containsEntry("mode", "FULL")
        .containsEntry("status", "COMPLETE")
        .containsEntry("items_scanned", 4);
    assertThat(detailRun.get("partition")).isNull();
    assertThat(status("gone")).isEqualTo("REMOVED");
  }

  /**
   * Emits {@code flats} into the flats partition and {@code houses} into houses, complete, all
   * above the interest profile's maximum (so the queue takes them round-robin).
   */
  static FakeAdapter.Crawl emittingBoth(List<String> flats, List<String> houses) {
    return emittingBoth(flats, houses, 9_000_000);
  }

  static FakeAdapter.Crawl emittingBoth(List<String> flats, List<String> houses, long price) {
    return (p, m, ctx, sink) -> {
      List<String> ids = p.type() == PropertyType.FLAT ? flats : houses;
      ids.forEach(id ->
          sink.accept(
              ListingSummary.builder(id, "https://example.test/" + id, p.type())
                  .price(Price.of(price))
                  .build()));
      return new CrawlResult(ids.size(), 1, ids.size(), true, 0, null);
    };
  }

  /** Every detail is live, except {@code gone}, which is a 404. */
  static FakeAdapter.Detail activeExcept(String gone) {
    return (ref, ctx) ->
        ref.externalId().equals(gone)
            ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
            : new DetailResult.Active(
                new ListingDetail(
                    ListingSummary.builder(ref.externalId(), ref.url(), ref.type()).build(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
  }

  @Test
  void theDetailQueueAlternatesFlatsAndHousesUpToTheCap() throws Exception {
    // houses are crawled second (FakeAdapter: FLAT, HOUSE), so they are first seen later; the
    // first live idnes run fetched nothing but houses
    fake.onCrawl(emittingBoth(List.of("f1", "f2", "f3"), List.of("h1", "h2", "h3")));
    fake.onDetail(activeExcept(null));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 4);

    assertThat(fake.detailCalls())
        .extracting(ListingRef::type)
        .containsExactly(
            PropertyType.FLAT, PropertyType.HOUSE, PropertyType.FLAT, PropertyType.HOUSE);
    assertThat(fake.detailCalls())
        .extracting(ListingRef::externalId)
        .containsExactly("f3", "h3", "f2", "h2");
    assertThat(report.detail().attempted()).isEqualTo(4);
    assertThat(report.detail().status()).isEqualTo(RunStatus.COMPLETE);
  }

  /** FEAT: listings of the interest set first, houses before flats; the cap counts them all. */
  @Test
  void theDetailQueueTakesTheInterestSetFirstHousesFirst() throws Exception {
    FakeAdapter.Crawl cheap = emittingBoth(List.of("f1", "f2"), List.of("h1", "h2"), 2_000_000);
    FakeAdapter.Crawl dear = emittingBoth(List.of("f3"), List.of("h3"), 9_000_000);
    fake.onCrawl((p, m, ctx, sink) -> {
      CrawlResult a = cheap.crawl(p, m, ctx, sink);
      CrawlResult b = dear.crawl(p, m, ctx, sink);
      int n = a.itemsScanned() + b.itemsScanned();
      return new CrawlResult(n, 1, n, true, 0, null);
    });
    fake.onDetail(activeExcept(null));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 5);

    assertThat(fake.detailCalls())
        .extracting(ListingRef::externalId)
        .containsExactly("h2", "h1", "f2", "f1", "f3");
    assertThat(report.detail().attempted()).isEqualTo(5);
  }

  @Test
  void missingGoesFirstThenFlatsAndHousesAlternate() throws Exception {
    fake.onCrawl(emittingBoth(List.of("f1", "f2"), List.of("h1", "h2", "h-gone")));
    run(CrawlMode.FULL, 0);
    fake.onCrawl(emittingBoth(List.of("f1", "f2"), List.of("h1", "h2")));
    run(CrawlMode.FULL, 0); // "h-gone" is MISSING now
    fake.onCrawl(emittingBoth(List.of("f1", "f2", "f3", "f4"), List.of("h1", "h2", "h3", "h4")));
    fake.onDetail(activeExcept("h-gone"));

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 4);

    assertThat(fake.detailCalls())
        .extracting(ListingRef::externalId)
        .containsExactly("h-gone", "f4", "h4", "f3");
    assertThat(report.detail().attempted()).isEqualTo(4);
    assertThat(status("h-gone")).isEqualTo("REMOVED");
  }

  @Test
  void detailErrorsAndExceptionsAreErrorResults() throws Exception {
    fake.onCrawl(emitting(List.of("a", "b"), 2, 2, true));
    fake.onDetail((ref, ctx) -> {
      if (ref.externalId().equals("a")) {
        throw new FetchFailedException(URI.create(ref.url()), 500, "gave up", null);
      }
      return null;
    });
    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 10);
    assertThat(report.detail().errors()).isEqualTo(2);
    assertThat(report.detail().status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(
            jdbc.sql("select count(*) from listing where last_detail_status = 'ERROR'")
                .query(Integer.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void aBlockDuringDetailsStopsThem() throws Exception {
    fake.onCrawl(emitting(List.of("a", "b", "c"), 3, 3, true));
    fake.onDetail((ref, ctx) -> {
      throw new SourceBlockedException("localhost", 403, URI.create(ref.url()));
    });
    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 10);
    assertThat(fake.detailCalls()).hasSize(1);
    assertThat(report.detail().status()).isEqualTo(RunStatus.FAILED);
  }

  // --- context, session, lock, validation ----------------------------------------------------

  @Test
  void theContextCarriesSessionPagesPreviousTotalAndPseudonyms() throws Exception {
    WireMockSupport.stubAllowAllRobots(wm);
    wm.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get("/list")
            .willReturn(com.github.tomakehurst.wiremock.client.WireMock.ok("x")));
    fake.onCrawl(emitting(List.of("a"), 1, 1, true));
    run(CrawlMode.FULL, 0);
    List<OptionalInt> previous = new java.util.ArrayList<>();
    fake.onCrawl((p, m, ctx, sink) -> {
      previous.add(ctx.previousSiteTotal(p));
      ctx.http().get(URI.create(WireMockSupport.baseUrl(wm) + "/list"));
      ctx.http().get(URI.create(WireMockSupport.baseUrl(wm) + "/list"));
      return new CrawlResult(1, 2, 1, true, 0, null);
    });

    CrawlRunner.SourceRunReport report = run(CrawlMode.FULL, 0);

    CrawlContext ctx = fake.contexts().getLast();
    assertThat(ctx.maxPages()).isEqualTo(7);
    assertThat(ctx.pseudonymize("98000123")).matches("[0-9a-f]{64}");
    assertThat(previous).containsExactly(OptionalInt.of(1), OptionalInt.of(0));
    assertThat(report.partitions())
        .extracting(CrawlRunner.PartitionReport::requests)
        .containsExactly(2, 2);
    assertThat(runRow(report.partitions().getFirst().runId())).containsEntry("requests", 2);
    assertThat(ctx.runStartedAt()).isAfter(Instant.parse("2026-01-01T00:00:00Z"));
  }

  @Test
  void aSecondRunOfTheSameSourceIsBusy() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    fake.onCrawl((p, m, ctx, sink) -> {
      entered.countDown();
      try {
        release.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    CrawlRunner.StartedRun first = runner.start("fake", CrawlMode.FULL, 0);
    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(runner.isBusy("fake")).isTrue();

    assertThatThrownBy(() -> runner.start("fake", CrawlMode.NEWEST, 0))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.BUSY));
    // another source runs in parallel
    CrawlRunner.StartedRun other = runner.start("fakefull", CrawlMode.FULL, 0);
    other.completion().get(10, TimeUnit.SECONDS);

    release.countDown();
    first.completion().get(10, TimeUnit.SECONDS);
    assertThat(runner.isBusy("fake")).isFalse();
    runner.start("fake", CrawlMode.FULL, 0).completion().get(10, TimeUnit.SECONDS);
  }

  @Test
  void unknownDisabledAndUnsupportedAreRejected() {
    assertThatThrownBy(() -> runner.start("nope", CrawlMode.FULL, null))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.UNKNOWN_SOURCE));
    assertThatThrownBy(() -> runner.start("fakeoff", CrawlMode.FULL, null))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.SOURCE_DISABLED));
    assertThatThrownBy(() -> runner.start("sreality", CrawlMode.FULL, null))
        .isInstanceOf(CrawlRejectedException.class);
    assertThatThrownBy(() -> runner.start("fakefull", CrawlMode.RECONCILE, null))
        .isInstanceOfSatisfying(
            CrawlRejectedException.class,
            e -> assertThat(e.reason()).isEqualTo(CrawlRejectedException.Reason.UNSUPPORTED_MODE));
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();
  }

  @Test
  void theDefaultDetailCapComesFromConfig() {
    CrawlRunner.StartedRun started = runner.start("fake", CrawlMode.FULL, null);
    started.completion().join();
    assertThat(started.detailCap()).isEqualTo(10);
    assertThat(started.runIds()).hasSize(2);
  }

  // --- the pure decision ---------------------------------------------------------------------

  @Test
  void decideFollowsRule4() {
    assertThat(
            CrawlRunner.decide(new CrawlResult(100, 4, 98, true, 0, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(
            CrawlRunner.decide(new CrawlResult(100, 4, 97, true, 0, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.PARTIAL);
    assertThat(
            CrawlRunner.decide(new CrawlResult(100, 4, 97, true, 0, null), null, 5.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    // rule 4 alone: an empty result is COMPLETE (the CollapseGuard refuses it when listings exist)
    assertThat(CrawlRunner.decide(new CrawlResult(0, 1, 0, true, 0, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    assertThat(CrawlRunner.decide(null, null, 2.0, 0).status()).isEqualTo(RunStatus.FAILED);
    assertThat(
            CrawlRunner.decide(
                    null,
                    new cz.propertytracker.crawl.http.RobotsDisallowedException(
                        URI.create("http://x/")),
                    2.0,
                    0)
                .status())
        .isEqualTo(RunStatus.FAILED);
    assertThat(
            CrawlRunner.decide(
                    null,
                    new cz.propertytracker.crawl.http.HostNotAllowedException(
                        "x", URI.create("http://x/")),
                    2.0,
                    0)
                .status())
        .isEqualTo(RunStatus.FAILED);
  }

  @Test
  void aSmallPartitionToleratesOneMissingListing() {
    // 2% of 23 is 0.46: at least one listing may be missing (INT fix)
    assertThat(CrawlRunner.decide(new CrawlResult(23, 2, 22, true, 0, null), null, 2.0, 0).status())
        .isEqualTo(RunStatus.COMPLETE);
    CrawlRunner.Decision two =
        CrawlRunner.decide(new CrawlResult(23, 2, 21, true, 0, null), null, 2.0, 0);
    assertThat(two.status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(two.incompleteReason())
        .isEqualTo("out-of-tolerance: scanned 21 of 23 (tolerance 2.0%, allowed 1)");
    assertThat(CrawlRunner.allowedDifference(23, 2.0)).isEqualTo(1);
    assertThat(CrawlRunner.allowedDifference(100, 2.0)).isEqualTo(2);
    assertThat(CrawlRunner.allowedDifference(101, 2.0)).isEqualTo(3);
    assertThat(CrawlRunner.allowedDifference(0, 2.0)).isEqualTo(1);
  }

  @Test
  void anAdapterSinkIsOnlyAListingSink() throws Exception {
    // adapters only ever see the ListingSink contract
    List<Class<?>> seen = new java.util.ArrayList<>();
    fake.onCrawl((p, m, ctx, sink) -> {
      seen.add(sink.getClass());
      ListingSink plain = sink;
      plain.accept(summary(p, p.type() + "-1"));
      return new CrawlResult(1, 1, 1, true, 0, null);
    });
    run(CrawlMode.FULL, 0);
    assertThat(seen).hasSize(2);
  }
}
