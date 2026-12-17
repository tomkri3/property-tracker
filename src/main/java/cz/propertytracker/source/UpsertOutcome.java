package cz.propertytracker.source;

/** What {@link ListingSink#accept} did with a summary. */
public enum UpsertOutcome {
  /** First time this (source, externalId) was seen; inserted as ACTIVE. */
  NEW,
  /** Known listing; at least one stored value or the price changed. */
  CHANGED,
  /** Known listing; only {@code last_seen_at} moved. */
  UNCHANGED,
  /** The same externalId was already accepted earlier in this run (featured or moved card). */
  DUPLICATE_IN_RUN
}
