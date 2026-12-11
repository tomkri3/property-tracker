package cz.propertytracker.watchlist;

import java.sql.Types;
import java.time.Instant;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code crawl_run} rows of kind WATCHLIST: one per source and fetch batch (the refresher, or the
 * immediate fetch of a {@code POST /api/watchlist}). {@code partition} and {@code mode} are null.
 * Counters as for DETAIL runs: {@code seen} = results applied, {@code items_scanned} = details
 * attempted, {@code changed} = listings whose values changed.
 */
@Repository
public class WatchlistRunRepository {

  /** Longest {@code error_message} / {@code incomplete_reason} stored. */
  static final int MAX_TEXT = 2000;

  /**
   * What a finished WATCHLIST run writes.
   *
   * @param status COMPLETE, PARTIAL or FAILED
   */
  record Counters(
      String status,
      int seen,
      int changed,
      int itemsScanned,
      int requests,
      int errors,
      String incompleteReason,
      String errorMessage) {}

  private final JdbcClient jdbc;

  public WatchlistRunRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Inserts a RUNNING WATCHLIST run and returns its id. */
  long create(String source, Instant startedAt) {
    return jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, status)
            values (:source, null, 'WATCHLIST', null, :startedAt, 'RUNNING')
            returning id
            """)
        .param("source", source)
        .param("startedAt", WatchlistRepository.ts(startedAt))
        .query(Long.class)
        .single();
  }

  /** Writes the final status and counters. */
  void finish(long id, Instant finishedAt, Counters c) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    p.addValue("id", id, Types.BIGINT);
    p.addValue("finishedAt", WatchlistRepository.ts(finishedAt), Types.TIMESTAMP_WITH_TIMEZONE);
    p.addValue("status", c.status(), Types.VARCHAR);
    p.addValue("seen", c.seen(), Types.INTEGER);
    p.addValue("changed", c.changed(), Types.INTEGER);
    p.addValue("itemsScanned", c.itemsScanned(), Types.INTEGER);
    p.addValue("requests", c.requests(), Types.INTEGER);
    p.addValue("errors", c.errors(), Types.INTEGER);
    p.addValue("incompleteReason", cut(c.incompleteReason()), Types.VARCHAR);
    p.addValue("errorMessage", cut(c.errorMessage()), Types.VARCHAR);
    jdbc.sql(
            """
            update crawl_run set status = :status,
              finished_at = greatest(:finishedAt, started_at), seen = :seen, changed = :changed,
              items_scanned = :itemsScanned, requests = :requests, errors = :errors,
              incomplete_reason = :incompleteReason, error_message = :errorMessage
            where id = :id
            """)
        .paramSource(p)
        .update();
  }

  private static String cut(String s) {
    return s == null || s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
  }
}
