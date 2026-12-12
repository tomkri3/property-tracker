package cz.propertytracker.crawl;

import java.time.Instant;

/**
 * One {@code crawl_run} row, as the admin API returns it.
 *
 * @param newListings the {@code new} column
 */
public record CrawlRunView(
    long id,
    String source,
    String partition,
    String kind,
    String mode,
    Instant startedAt,
    Instant finishedAt,
    String status,
    Integer siteTotal,
    int seen,
    int newListings,
    int changed,
    int itemsScanned,
    int pages,
    int requests,
    int errors,
    int parseErrors,
    String incompleteReason,
    String errorMessage) {}
