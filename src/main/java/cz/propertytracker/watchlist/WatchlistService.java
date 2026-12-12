package cz.propertytracker.watchlist;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.property.PropertyMatchingService;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.SaleOffer;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The watchlist (docs/PLAN.md §7a): listings picked by hand or from a Claude session, from any site
 * an adapter recognises, crawled or not.
 *
 * <p>{@link #add}: every adapter (enabled or not) is asked to {@code recognize} the URL; the {@code
 * listing} is reused if a crawl already stored it, else inserted as a watchlist-only row ({@code
 * partition_key} null, never marked MISSING); the {@code watchlist} row is inserted or reactivated.
 * Then the detail is fetched right away if {@link WatchlistPolicy#fetchesOnAdd} allows it,
 * otherwise nothing is requested. Finally (P2-A) the new or changed listing is matched to a
 * property ({@link PropertyMatchingService#afterChange}; {@code
 * tracker.property.match-after-watchlist-add}).
 */
@Service
public class WatchlistService {

  /** {@code watchlist.added_via} of the REST API. */
  public static final String VIA_API = "api";

  /** Longest {@code watchlist.note} (a CHECK constraint of V1). */
  public static final int MAX_NOTE = 2000;

  private static final Pattern ADDED_VIA = Pattern.compile("^[a-z][a-z0-9-]{0,31}$");

  private static final Logger log = LoggerFactory.getLogger(WatchlistService.class);

  /** The URL is not a listing of any supported site (HTTP 422). */
  public static class UnrecognizedUrlException extends RuntimeException {
    public UnrecognizedUrlException(String message) {
      super(message);
    }
  }

  /**
   * The URL is a listing of a supported site, but not a sale (a rental, a "wanted" ad): HTTP 422,
   * nothing stored (FIX-B).
   */
  public static class NotASaleListingException extends UnrecognizedUrlException {
    public NotASaleListingException(String message) {
      super(message);
    }
  }

  /** {@code tracker.watchlist.max-active} listings are watched already (HTTP 409). */
  public static class WatchlistFullException extends RuntimeException {
    private final int maxActive;

    public WatchlistFullException(int maxActive) {
      super("the watchlist is full: at most " + maxActive + " listings can be watched");
      this.maxActive = maxActive;
    }

    public int maxActive() {
      return maxActive;
    }
  }

  /** {@link #detailFetch} text when the daily budget of watchlist fetches is used up. */
  public static final String BUDGET_EXHAUSTED = "stored_not_refreshed: daily budget";

  /** The listing is already actively watched (HTTP 409). */
  public static class AlreadyWatchedException extends RuntimeException {
    private final long listingId;

    public AlreadyWatchedException(long listingId) {
      super("listing " + listingId + " is already on the watchlist");
      this.listingId = listingId;
    }

    public long listingId() {
      return listingId;
    }
  }

  private final SourceRegistry registry;
  private final WatchlistRepository repository;
  private final WatchlistFetcher fetcher;
  private final WatchlistPolicy policy;
  private final ListingLifecycleService lifecycle;
  private final TransactionTemplate tx;
  private final ObjectProvider<PropertyMatchingService> propertyMatching;
  private final int maxFetchesPerDay;
  private final int maxActive;
  private final ZoneId zone;

  public WatchlistService(
      SourceRegistry registry,
      WatchlistRepository repository,
      WatchlistFetcher fetcher,
      WatchlistPolicy policy,
      ListingLifecycleService lifecycle,
      TransactionTemplate tx,
      ObjectProvider<PropertyMatchingService> propertyMatching,
      TrackerProperties properties) {
    this.maxFetchesPerDay =
        properties.watchlist() == null ? 30 : properties.watchlist().maxFetchesPerDay();
    this.maxActive = properties.watchlist() == null ? 200 : properties.watchlist().maxActive();
    this.zone = properties.crawl() == null ? ZoneId.of("Europe/Prague") : properties.crawl().zone();
    this.registry = registry;
    this.repository = repository;
    this.fetcher = fetcher;
    this.policy = policy;
    this.lifecycle = lifecycle;
    this.tx = tx;
    this.propertyMatching = propertyMatching;
  }

  /**
   * Adds a listing URL to the watchlist and returns its state after the immediate detail fetch.
   *
   * @param url a listing URL of a supported site
   * @param note free text, at most {@value #MAX_NOTE} characters, or null; e-mail addresses, phone
   *     numbers and personal names in it are replaced ({@link #cleanNote})
   * @param addedVia {@code watchlist.added_via} (lower-case slug), null = {@value #VIA_API}
   * @throws UnrecognizedUrlException if no adapter recognises the URL
   * @throws NotASaleListingException if the URL or the fetched page is not a sale (nothing is
   *     stored)
   * @throws AlreadyWatchedException if the listing is already actively watched
   * @throws WatchlistFullException if {@code tracker.watchlist.max-active} listings are watched
   *     (nothing is stored)
   * @throws IllegalArgumentException for a missing URL, a too long note or a bad {@code addedVia}
   */
  public WatchedListing add(String url, String note, String addedVia) {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("url is required");
    }
    String text = cleanNote(note);
    String via = addedVia == null || addedVia.isBlank() ? VIA_API : addedVia.strip();
    if (!ADDED_VIA.matcher(via).matches()) {
      throw new IllegalArgumentException(
          "addedVia must be a lower-case slug such as api or claude-session");
    }
    Recognized r = recognize(url.strip());
    String code = r.adapter().code();
    UrlMatch m = r.match();
    PropertyType hint = m.typeHint() == null ? PropertyType.UNKNOWN : m.typeHint();
    Instant now = lifecycle.now();
    String storedUrl = PiiRedactor.redactUrl(m.canonicalUrl(), m.externalId());
    long listingId =
        tx.execute(status -> {
          long id = repository.upsertListing(code, m.externalId(), storedUrl, hint, now);
          if (!repository.watch(id, now, via, text)) {
            throw new AlreadyWatchedException(id);
          }
          // counted after the insert, so that an already watched URL still answers "already
          // watched"; the exception rolls the new listing and watch back
          if (repository.activeCount() > maxActive) {
            throw new WatchlistFullException(maxActive);
          }
          return id;
        });
    log.info(
        "watchlist added listing={} source={} externalId={} via={}",
        listingId,
        code,
        m.externalId(),
        via);

    String detailFetch;
    if (policy.fetchesOnAdd(code) && !repository.takeFetch(today(), maxFetchesPerDay)) {
      detailFetch = BUDGET_EXHAUSTED;
      log.info(
          "watchlist listing={} stored without a fetch: daily budget of {} used up",
          listingId,
          maxFetchesPerDay);
    } else if (policy.fetchesOnAdd(code)) {
      ListingRef ref =
          repository
              .ref(listingId)
              .orElseThrow(() -> new IllegalStateException("listing vanished: " + listingId));
      WatchlistFetcher.Report report;
      try {
        report = fetcher.fetch(r.adapter(), List.of(ref));
        detailFetch = report.outcome(listingId);
      } catch (RuntimeException e) {
        // the watch is already stored: report the failed fetch instead of answering 500
        log.warn("watchlist listing={} detail fetch failed: {}", listingId, e.toString());
        detailFetch = failureCode(e);
        report = null;
      }
      if (report != null && report.notASale(listingId)) {
        refuse(listingId);
        throw new NotASaleListingException(
            "only sale listings are tracked: "
                + detailFetch.substring(WatchlistFetcher.ERROR.length())
                + " ("
                + m.canonicalUrl()
                + ")");
      }
    } else {
      detailFetch = "skipped: " + policy.noFetchReason(code);
      log.info("watchlist listing={} stored without a fetch: {}", listingId, detailFetch);
    }
    PropertyMatchingService matching = propertyMatching.getIfAvailable();
    if (matching != null) {
      matching.afterChange("watchlist", matching.settings().matchAfterWatchlistAdd());
    }
    return repository
        .watched(listingId)
        .orElseThrow(() -> new IllegalStateException("listing not watched: " + listingId))
        .withDetailFetch(detailFetch);
  }

  /**
   * The note as stored: stripped, at most {@value #MAX_NOTE} characters before redaction, and with
   * e-mail addresses, phone numbers and personal names replaced by {@link PiiRedactor} (the notes
   * go to the web page, to Metabase and to every API reader). Blank = null. Every write path (web
   * form, REST, MCP) calls this.
   *
   * @throws IllegalArgumentException if the note is longer than {@value #MAX_NOTE} characters
   */
  public static String cleanNote(String note) {
    String text = note == null || note.isBlank() ? null : note.strip();
    if (text == null) {
      return null;
    }
    if (text.length() > MAX_NOTE) {
      throw new IllegalArgumentException("note is longer than " + MAX_NOTE + " characters");
    }
    String redacted = PiiRedactor.redact(text);
    if (redacted == null || redacted.isBlank()) {
      return null;
    }
    // a placeholder can be longer than what it replaced; the column allows MAX_NOTE
    return redacted.length() > MAX_NOTE ? redacted.substring(0, MAX_NOTE) : redacted;
  }

  /** A fixed text for a failed immediate fetch: never the exception's own text. */
  static String failureCode(RuntimeException e) {
    return switch (e) {
      case SourceBlockedException b -> "failed: HTTP " + b.status();
      case FetchFailedException f when f.lastStatus() != null -> "failed: HTTP " + f.lastStatus();
      case FetchFailedException f -> "failed: network";
      default -> "failed: internal error";
    };
  }

  /** Today's date in {@code tracker.crawl.zone} (Europe/Prague): the day of the fetch budget. */
  private LocalDate today() {
    return lifecycle.now().atZone(zone).toLocalDate();
  }

  /** Every actively watched listing, newest first, with its price history. */
  public List<WatchedListing> list() {
    return repository.watched();
  }

  /** One actively watched listing, with its price history. */
  public Optional<WatchedListing> get(long listingId) {
    return repository.watched(listingId);
  }

  /**
   * Stops watching a listing ({@code active = false}).
   *
   * @return false if it was not actively watched
   */
  public boolean remove(long listingId) {
    boolean removed = repository.unwatch(listingId);
    if (removed) {
      log.info("watchlist removed listing={}", listingId);
    }
    return removed;
  }

  /** Undoes an add whose page is not a sale: the bare listing goes, else the watch ends. */
  private void refuse(long listingId) {
    boolean deleted = repository.deleteUnobservedWatchOnly(listingId);
    if (!deleted) {
      repository.unwatch(listingId);
    }
    log.info("watchlist refused listing={} (not a sale), deleted={}", listingId, deleted);
  }

  // ---------------------------------------------------------------------------------------------

  record Recognized(SourceAdapter adapter, UrlMatch match) {}

  /** The first adapter (by code) that recognises the URL; adapters of disabled sources count. */
  Recognized recognize(String url) {
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw new UnrecognizedUrlException("not a valid URL: " + e.getMessage());
    }
    if (!uri.isAbsolute() || uri.getHost() == null) {
      throw new UnrecognizedUrlException("not an absolute http(s) URL: " + url);
    }
    for (SourceAdapter adapter : registry.all()) {
      Optional<UrlMatch> match;
      try {
        match = adapter.recognize(uri);
      } catch (RuntimeException e) {
        log.warn(
            "watchlist adapter {} failed to recognise {}: {}", adapter.code(), uri, e.toString());
        continue;
      }
      if (match != null
          && match.isPresent()
          && match.get().externalId() != null
          && !match.get().externalId().isBlank()
          && match.get().canonicalUrl() != null
          && !match.get().canonicalUrl().isBlank()) {
        return new Recognized(adapter, match.get());
      }
    }
    String host = bareHost(uri.getHost());
    boolean knownHost =
        registry.all().stream()
            .anyMatch(a -> a.hosts().stream().anyMatch(h -> bareHost(h).equals(host)));
    // FIX-D: only a rental offer segment ("/detail/pronajem/", "<id>-nabidka-pronajem-…"), not a
    // rental word somewhere in a slug
    if (knownHost && SaleOffer.pathNamesRentalOffer(uri.getRawPath())) {
      throw new NotASaleListingException(
          "only sale listings are tracked; this is a rental (pronájem) URL: " + uri);
    }
    throw new UnrecognizedUrlException("no supported site recognises this URL: " + uri.getHost());
  }

  private static String bareHost(String host) {
    String h = host.toLowerCase(Locale.ROOT);
    return h.startsWith("www.") ? h.substring(4) : h;
  }
}
