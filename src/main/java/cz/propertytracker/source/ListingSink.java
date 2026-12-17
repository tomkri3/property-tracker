package cz.propertytracker.source;

/**
 * Receives summaries from {@link SourceAdapter#crawl}. Implemented by the lifecycle service
 * (package 0B), which deduplicates per run, upserts and writes price rows. Adapters never persist
 * anything themselves.
 */
@FunctionalInterface
public interface ListingSink {

  /**
   * Upserts one summary.
   *
   * @return NEW, CHANGED, UNCHANGED, or DUPLICATE_IN_RUN if this externalId was already accepted in
   *     this run
   */
  UpsertOutcome accept(ListingSummary s);
}
