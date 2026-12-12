package cz.propertytracker.crawl;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code crawl_run} ({@link JdbcClient}). */
@Repository
public class CrawlRunRepository {

  /** Longest {@code error_message} / {@code incomplete_reason} stored. */
  static final int MAX_TEXT = 2000;

  private final JdbcClient jdbc;

  public CrawlRunRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Inserts a RUNNING run and returns its id. */
  long create(String source, String partition, String kind, String mode, Instant startedAt) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("source", source, Types.VARCHAR);
    p.addValue("partition", partition, Types.VARCHAR);
    p.addValue("kind", kind, Types.VARCHAR);
    p.addValue("mode", mode, Types.VARCHAR);
    p.addValue("startedAt", ts(startedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    return jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, status)
            values (:source, :partition, :kind, :mode, :startedAt, 'RUNNING')
            returning id
            """)
        .paramSource(p)
        .query(Long.class)
        .single();
  }

  /** Sets {@code started_at} when a queued partition run actually begins. */
  void markStarted(long id, Instant startedAt) {
    jdbc.sql("update crawl_run set started_at = :startedAt where id = :id and status = 'RUNNING'")
        .param("startedAt", ts(startedAt))
        .param("id", id)
        .update();
  }

  /** Writes the final status and counters. */
  void finish(long id, Instant finishedAt, RunCounters c) {
    finish(id, finishedAt, c, false);
  }

  /**
   * {@link #finish} only if the run is still RUNNING, so an abort path never overwrites a status
   * that was already written.
   */
  void finishIfRunning(long id, Instant finishedAt, RunCounters c) {
    finish(id, finishedAt, c, true);
  }

  private void finish(long id, Instant finishedAt, RunCounters c, boolean onlyIfRunning) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("id", id, Types.BIGINT);
    p.addValue("finishedAt", ts(finishedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("status", c.status().name(), Types.VARCHAR);
    p.addValue("siteTotal", c.siteTotal(), Types.INTEGER);
    p.addValue("seen", c.seen(), Types.INTEGER);
    p.addValue("created", c.created(), Types.INTEGER);
    p.addValue("changed", c.changed(), Types.INTEGER);
    p.addValue("itemsScanned", c.itemsScanned(), Types.INTEGER);
    p.addValue("pages", c.pages(), Types.INTEGER);
    p.addValue("requests", c.requests(), Types.INTEGER);
    p.addValue("errors", c.errors(), Types.INTEGER);
    p.addValue("parseErrors", c.parseErrors(), Types.INTEGER);
    p.addValue("incompleteReason", cut(c.incompleteReason()), Types.VARCHAR);
    p.addValue("errorMessage", cut(c.errorMessage()), Types.VARCHAR);
    p.addValue("onlyIfRunning", onlyIfRunning, Types.BOOLEAN);
    jdbc.sql(
            """
            update crawl_run set status = :status,
              finished_at = greatest(:finishedAt, started_at), site_total = :siteTotal,
              seen = :seen, new = :created, changed = :changed, items_scanned = :itemsScanned,
              pages = :pages, requests = :requests, errors = :errors, parse_errors = :parseErrors,
              incomplete_reason = :incompleteReason, error_message = :errorMessage
            where id = :id and (not :onlyIfRunning or status = 'RUNNING')
            """)
        .paramSource(p)
        .update();
  }

  /** One run. */
  public Optional<CrawlRunView> find(long id) {
    return jdbc.sql("select * from crawl_run where id = :id")
        .param("id", id)
        .query(CrawlRunRepository::map)
        .optional();
  }

  /** The most recent runs, newest first. */
  public List<CrawlRunView> recent(int limit) {
    return jdbc.sql("select * from crawl_run order by started_at desc, id desc limit :limit")
        .param("limit", limit)
        .query(CrawlRunRepository::map)
        .list();
  }

  /** {@code site_total} of the latest COMPLETE run of this source and partition. */
  OptionalInt previousSiteTotal(String source, String partition) {
    return jdbc.sql(
            """
            select site_total from crawl_run
            where source = :source and partition = :partition and status = 'COMPLETE'
              and site_total is not null
            order by started_at desc, id desc limit 1
            """)
        .param("source", source)
        .param("partition", partition)
        .query(Integer.class)
        .optional()
        .map(OptionalInt::of)
        .orElse(OptionalInt.empty());
  }

  /**
   * {@code seen} of the latest COMPLETE run of this source, partition and kind (collapse guard,
   * FIX-B).
   */
  OptionalInt lastCompleteSeen(String source, String partition, String kind) {
    return jdbc.sql(
            """
            select seen from crawl_run
            where source = :source and partition = :partition and kind = :kind
              and status = 'COMPLETE' and seen is not null
            order by started_at desc, id desc limit 1
            """)
        .param("source", source)
        .param("partition", partition)
        .param("kind", kind)
        .query(Integer.class)
        .optional()
        .map(OptionalInt::of)
        .orElse(OptionalInt.empty());
  }

  /**
   * {@code incomplete_reason} (null for COMPLETE) and {@code seen} of the finished runs of this
   * source, partition and kind before run {@code runId}, newest first, at most {@code limit}
   * (collapse guard, FIX-B; {@code seen} FIX-D).
   */
  List<CollapseGuard.PreviousRun> previousRuns(
      String source, String partition, String kind, long runId, int limit) {
    return jdbc.sql(
            """
            select incomplete_reason, seen from crawl_run
            where source = :source and partition = :partition and kind = :kind
              and id <> :id and status <> 'RUNNING'
            order by started_at desc, id desc limit :limit
            """)
        .param("source", source)
        .param("partition", partition)
        .param("kind", kind)
        .param("id", runId)
        .param("limit", limit)
        .query((rs, n) ->
            new CollapseGuard.PreviousRun(rs.getString(1), rs.getObject(2, Integer.class)))
        .list();
  }

  /** Marks runs left RUNNING by a previous process as FAILED; returns how many. */
  int failOrphans(Instant now) {
    return jdbc.sql(
            """
            update crawl_run set status = 'FAILED', finished_at = greatest(:now, started_at),
              error_message = 'aborted: the application stopped during the run'
            where status = 'RUNNING'
            """)
        .param("now", ts(now))
        .update();
  }

  private static CrawlRunView map(ResultSet rs, int n) throws SQLException {
    return new CrawlRunView(
        rs.getLong("id"),
        rs.getString("source"),
        rs.getString("partition"),
        rs.getString("kind"),
        rs.getString("mode"),
        instant(rs, "started_at"),
        instant(rs, "finished_at"),
        rs.getString("status"),
        rs.getObject("site_total", Integer.class),
        rs.getInt("seen"),
        rs.getInt("new"),
        rs.getInt("changed"),
        rs.getInt("items_scanned"),
        rs.getInt("pages"),
        rs.getInt("requests"),
        rs.getInt("errors"),
        rs.getInt("parse_errors"),
        rs.getString("incomplete_reason"),
        rs.getString("error_message"));
  }

  private static String cut(String s) {
    return s == null || s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
  }

  private static OffsetDateTime ts(Instant i) {
    return i == null ? null : i.atOffset(ZoneOffset.UTC);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }
}
