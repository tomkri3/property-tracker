package cz.propertytracker.source;

/**
 * What an adapter reports after crawling one partition. The runner, not the adapter, decides
 * whether the run is COMPLETE (see docs/CONTRACTS.md, lifecycle rule 4).
 *
 * @param siteTotal the total the site reports for the whole listing scanned (bazos: the
 *     country-wide category total); null if the site shows none
 * @param pagesFetched list pages fetched (HTTP 200 pages parsed)
 * @param itemsScanned distinct listing cards scanned on list pages, in scope or not, without
 *     repeats within the run (a featured card repeating a regular one counts once); comparable to
 *     {@code siteTotal}
 * @param reachedEnd paging stopped because the last page was reached (missing "next" link, 0 cards,
 *     offset beyond total), not because of a cap, an error or {@code maxPages}
 * @param parseErrors cards or pages that could not be parsed and were skipped
 * @param incompleteReason why the crawl is known to be incomplete (e.g. {@code "max-pages"}, {@code
 *     "fetch-failed: <uri>"}); null if the adapter knows of no reason
 */
public record CrawlResult(
    Integer siteTotal,
    int pagesFetched,
    int itemsScanned,
    boolean reachedEnd,
    int parseErrors,
    String incompleteReason) {

  public CrawlResult {
    if (pagesFetched < 0 || itemsScanned < 0 || parseErrors < 0) {
      throw new IllegalArgumentException("counts must be >= 0");
    }
    if (incompleteReason != null && incompleteReason.isBlank()) {
      incompleteReason = null;
    }
  }
}
