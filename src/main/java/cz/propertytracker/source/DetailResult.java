package cz.propertytracker.source;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Outcome of {@link SourceAdapter#fetchDetail}. The lifecycle service applies it:
 *
 * <ul>
 *   <li>{@link Active}: status ACTIVE, fields and floors updated, top floor recomputed.
 *   <li>{@link Inactive} / {@link NotFound}: status REMOVED; {@code removed_at} = {@code since}
 *       (Europe/Prague start of day), else {@code missing_since}, else now.
 *   <li>{@link Sold}: status SOLD_CONFIRMED.
 *   <li>{@link Error}: no state change.
 * </ul>
 *
 * The {@code evidence} strings are {@link RemovalEvidence} constants.
 */
public sealed interface DetailResult {

  /** The listing is live. */
  record Active(ListingDetail detail) implements DetailResult {
    public Active {
      Objects.requireNonNull(detail, "detail");
    }
  }

  /**
   * The source says the listing is no longer active (idnes "Nabídka již není aktivní").
   *
   * @param since the source's date of deactivation, or null
   */
  record Inactive(LocalDate since, String evidence) implements DetailResult {
    public Inactive {
      Objects.requireNonNull(evidence, "evidence");
    }
  }

  /**
   * The listing is gone (404, 410, redirect to a category page).
   *
   * @param httpStatus the status that proved it (e.g. 404, 410, 301)
   */
  record NotFound(int httpStatus, String evidence) implements DetailResult {
    public NotFound {
      Objects.requireNonNull(evidence, "evidence");
    }
  }

  /**
   * The source says the property is sold (RE/MAX "Prodáno").
   *
   * @param detail what the sold page still shows, or null
   */
  record Sold(ListingDetail detail, String evidence) implements DetailResult {
    public Sold {
      Objects.requireNonNull(evidence, "evidence");
    }
  }

  /**
   * The state could not be determined (parse failure, unexpected page, failed fetch).
   *
   * @param httpStatus the last HTTP status, or null if there was none
   */
  record Error(String message, Integer httpStatus) implements DetailResult {
    public Error {
      Objects.requireNonNull(message, "message");
    }
  }
}
