package cz.propertytracker.crawl.testing;

import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.UpsertOutcome;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A {@link ListingSink} for adapter unit tests: keeps every accepted summary in order and, like the
 * real sink, answers {@link UpsertOutcome#DUPLICATE_IN_RUN} for an external ID seen before in this
 * sink (else NEW). No database.
 *
 * <pre>{@code
 * CollectingSink sink = new CollectingSink();
 * CrawlResult r = adapter.crawl(partition, CrawlMode.FULL, ctx, sink);
 * assertThat(sink.summaries()).hasSize(24);
 * assertThat(sink.duplicates()).isEqualTo(1); // the "Tip regionu" card
 * }</pre>
 */
public final class CollectingSink implements ListingSink {

  private final List<ListingSummary> summaries = new ArrayList<>();
  private final Set<String> ids = new HashSet<>();
  private int duplicates;

  @Override
  public synchronized UpsertOutcome accept(ListingSummary s) {
    if (!ids.add(s.externalId())) {
      duplicates++;
      return UpsertOutcome.DUPLICATE_IN_RUN;
    }
    summaries.add(s);
    return UpsertOutcome.NEW;
  }

  /** Accepted summaries (duplicates excluded), in order. */
  public synchronized List<ListingSummary> summaries() {
    return List.copyOf(summaries);
  }

  /** How many summaries repeated an already accepted external ID. */
  public synchronized int duplicates() {
    return duplicates;
  }
}
