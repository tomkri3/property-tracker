package cz.propertytracker.crawl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.listing.RunSink;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link CrawlRunner} when the database fails during a run (R2 item 9): a run is aborted as FAILED
 * after {@value RunSink#MAX_CONSECUTIVE_STORE_FAILURES} store failures in a row, and no {@code
 * crawl_run} row stays RUNNING when an {@link Error} escapes an adapter. The outage is simulated
 * with a trigger that makes every write to one table fail.
 */
@CrawlIntegrationTest
class CrawlRunnerStoreFailureIT {

  @Autowired CrawlRunner runner;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run"
                + " restart identity cascade")
        .update();
    fake.reset();
  }

  @AfterEach
  void endTheOutage() {
    jdbc.sql("drop trigger if exists fix_a_outage on listing").update();
    jdbc.sql("drop trigger if exists fix_a_outage on listing_detail").update();
    jdbc.sql("drop function if exists fix_a_outage()").update();
  }

  /** Every insert or update of {@code table} fails from now on. */
  void outage(String table) {
    jdbc.sql(
            """
            create or replace function fix_a_outage() returns trigger language plpgsql as $$
            begin raise exception 'simulated database outage'; end $$
            """)
        .update();
    jdbc.sql(
            "create trigger fix_a_outage before insert or update on "
                + table
                + " for each row execute function fix_a_outage()")
        .update();
  }

  CrawlRunner.SourceRunReport run(Integer detailCap) throws Exception {
    clock.advance(Duration.ofMinutes(30));
    return runner.start("fake", CrawlMode.FULL, detailCap).completion().get(30, TimeUnit.SECONDS);
  }

  static ListingSummary summary(Partition p, String id) {
    return ListingSummary.builder(id, "https://example.test/" + id, p.type())
        .price(Price.of(9_000_000))
        .build();
  }

  Map<String, Object> runRow(long id) {
    return jdbc.sql("select * from crawl_run where id = :id").param("id", id).query().singleRow();
  }

  int running() {
    return jdbc.sql("select count(*) from crawl_run where status = 'RUNNING'")
        .query(Integer.class)
        .single();
  }

  @Test
  void theCrawlStopsAfterFiveStoreFailuresInARow() throws Exception {
    outage("listing");
    AtomicInteger offered = new AtomicInteger();
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        for (int i = 0; i < 20; i++) {
          offered.incrementAndGet();
          sink.accept(summary(p, "f" + i));
        }
        return new CrawlResult(20, 1, 20, true, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });

    CrawlRunner.SourceRunReport report = run(10);

    assertThat(offered.get()).isEqualTo(RunSink.MAX_CONSECUTIVE_STORE_FAILURES);
    CrawlRunner.PartitionReport flats = report.partitions().get(0);
    assertThat(flats.status()).isEqualTo(RunStatus.FAILED);
    assertThat(flats.incompleteReason()).isEqualTo("store-failed: database unavailable");
    Map<String, Object> row = runRow(flats.runId());
    assertThat(row).containsEntry("status", "FAILED").containsEntry("errors", 5);
    assertThat((String) row.get("error_message"))
        .startsWith("store-failed: 5 consecutive database errors, last: ");
    CrawlRunner.PartitionReport houses = report.partitions().get(1);
    assertThat(houses.status()).isEqualTo(RunStatus.FAILED);
    assertThat(houses.incompleteReason()).startsWith("skipped: the database failed");
    assertThat(report.detail()).isNull();
    assertThat(running()).isZero();
  }

  @Test
  void anAdapterThatSwallowsTheAbortStillEndsFailedAndTheSinkStaysClosed() throws Exception {
    outage("listing");
    AtomicInteger thrown = new AtomicInteger();
    fake.onCrawl((p, m, ctx, sink) -> {
      for (int i = 0; i < 8; i++) {
        try {
          sink.accept(summary(p, p.type() + "-" + i));
        } catch (RuntimeException e) {
          thrown.incrementAndGet();
        }
      }
      return new CrawlResult(8, 1, 8, true, 0, null);
    });

    CrawlRunner.SourceRunReport report = run(0);

    // the 5th failure and every later summary throw; the houses partition is skipped
    assertThat(thrown.get()).isEqualTo(4);
    assertThat(report.partitions())
        .extracting(CrawlRunner.PartitionReport::status)
        .containsExactly(RunStatus.FAILED, RunStatus.FAILED);
    assertThat(report.partitions().get(0).incompleteReason())
        .isEqualTo("store-failed: database unavailable");
  }

  @Test
  void aFailureThatIsNotInARowOnlyMakesThePartitionPartial() throws Exception {
    outage("listing");
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        for (int i = 0; i < 3; i++) {
          sink.accept(summary(p, "f" + i));
        }
        endTheOutage();
        sink.accept(summary(p, "ok"));
        return new CrawlResult(4, 1, 4, true, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });

    CrawlRunner.SourceRunReport report = run(0);

    assertThat(report.partitions().get(0).status()).isEqualTo(RunStatus.PARTIAL);
    assertThat(report.partitions().get(0).incompleteReason()).isEqualTo("sink-errors: 3");
    assertThat(report.partitions().get(1).status()).isEqualTo(RunStatus.COMPLETE);
  }

  @Test
  void theDetailQueueStopsAfterFiveFailuresToApplyADetail() throws Exception {
    List<String> ids = List.of("a", "b", "c", "d", "e", "f", "g", "h");
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        ids.forEach(id -> sink.accept(summary(p, id)));
        return new CrawlResult(ids.size(), 1, ids.size(), true, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    fake.onDetail((ref, ctx) -> {
      if (fake.detailCalls().size() == 1) {
        outage("listing_detail");
      }
      return new DetailResult.Active(
          new ListingDetail(
              summary(FakeAdapter.FLAT, ref.externalId()), 2, 4, 0, "Popis.", null, null));
    });

    CrawlRunner.SourceRunReport report = run(10);

    assertThat(fake.detailCalls()).hasSize(RunSink.MAX_CONSECUTIVE_STORE_FAILURES);
    CrawlRunner.DetailReport detail = report.detail();
    assertThat(detail.status()).isEqualTo(RunStatus.FAILED);
    assertThat(detail.attempted()).isEqualTo(5);
    assertThat(detail.errors()).isEqualTo(5);
    assertThat(runRow(detail.runId()))
        .containsEntry("incomplete_reason", "store-failed: database unavailable");
    assertThat(running()).isZero();
  }

  @Test
  void anErrorInACrawlLeavesNoRunRunning() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      throw new StackOverflowError("simulated");
    });

    CrawlRunner.StartedRun started = runner.start("fake", CrawlMode.FULL, 10);

    assertThatThrownBy(() -> started.completion().get(30, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasRootCauseInstanceOf(StackOverflowError.class);
    for (long id : started.runIds()) {
      Map<String, Object> row = runRow(id);
      assertThat(row).containsEntry("status", "FAILED");
      assertThat(row.get("finished_at")).isNotNull();
    }
    assertThat((String) runRow(started.runIds().get(0)).get("incomplete_reason"))
        .contains("StackOverflowError");
    assertThat(running()).isZero();
    assertThat(runner.isBusy("fake")).isFalse();
  }

  @Test
  void anErrorInTheDetailQueueLeavesNoRunRunning() throws Exception {
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        sink.accept(summary(p, "a"));
        return new CrawlResult(1, 1, 1, true, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    fake.onDetail((ref, ctx) -> {
      throw new AssertionError("simulated");
    });

    CrawlRunner.StartedRun started = runner.start("fake", CrawlMode.FULL, 10);

    assertThatThrownBy(() -> started.completion().get(30, TimeUnit.SECONDS))
        .hasRootCauseInstanceOf(AssertionError.class);
    Map<String, Object> detail =
        jdbc.sql("select * from crawl_run where kind = 'DETAIL'").query().singleRow();
    assertThat(detail).containsEntry("status", "FAILED");
    assertThat((String) detail.get("incomplete_reason")).contains("AssertionError");
    assertThat(running()).isZero();
  }
}
