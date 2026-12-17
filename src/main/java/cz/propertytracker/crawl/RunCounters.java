package cz.propertytracker.crawl;

/**
 * What a finished run writes into {@code crawl_run}.
 *
 * @param status final status
 * @param siteTotal total the site reported, or null
 * @param seen distinct listings stored
 * @param created NEW outcomes ({@code new})
 * @param changed CHANGED outcomes (DETAIL runs: listings whose values changed)
 * @param itemsScanned cards scanned (DETAIL runs: details attempted)
 * @param pages list pages fetched
 * @param requests HTTP requests sent during the run
 * @param errors failed fetches plus listings that could not be stored
 * @param parseErrors cards or pages skipped by the adapter
 * @param incompleteReason why the run is not COMPLETE, or null
 * @param errorMessage the exception that ended the run, or null
 */
record RunCounters(
    RunStatus status,
    Integer siteTotal,
    int seen,
    int created,
    int changed,
    int itemsScanned,
    int pages,
    int requests,
    int errors,
    int parseErrors,
    String incompleteReason,
    String errorMessage) {}
