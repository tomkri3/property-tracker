package cz.propertytracker.listing;

import cz.propertytracker.listing.topfloor.TopFloor;
import cz.propertytracker.listing.topfloor.TopFloorClassifier;
import cz.propertytracker.listing.topfloor.TopFloorInput;
import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.UpsertOutcome;
import cz.propertytracker.source.common.SaleOffer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Applies the listing lifecycle (docs/CONTRACTS.md §3) to what adapters report. Adapters never see
 * this class: the runner hands them a {@link RunSink} and applies detail results here.
 *
 * <p>Every write runs in its own transaction with the row locked. Timestamps come from the {@link
 * Clock} bean, truncated to microseconds (the precision of {@code timestamptz}).
 */
@Service
public class ListingLifecycleService {

  /** Zone of "Europe/Prague dates" (lifecycle rule 2). */
  public static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");

  static final String ACTIVE = "ACTIVE";
  static final String MISSING = "MISSING";
  static final String REMOVED = "REMOVED";
  static final String SOLD_CONFIRMED = "SOLD_CONFIRMED";

  /** {@code last_detail_status} of a page that is no sale ({@link SaleOffer}; FIX-D, V6). */
  public static final String NOT_SALE = "NOT_SALE";

  private static final Logger log = LoggerFactory.getLogger(ListingLifecycleService.class);

  private final ListingRepository repository;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final TopFloorClassifier topFloor;

  public ListingLifecycleService(
      ListingRepository repository,
      TransactionTemplate tx,
      ObjectProvider<Clock> clock,
      ObjectProvider<TopFloorClassifier> topFloor) {
    this.repository = repository;
    this.tx = tx;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
    this.topFloor = topFloor.getIfAvailable(TopFloorClassifier::fieldsOnly);
  }

  /**
   * What a crawl sink writes for.
   *
   * @param source adapter code ({@code listing.source})
   * @param partition the crawled partition; becomes {@code listing.partition_key}
   * @param mode crawl mode
   * @param runId {@code crawl_run.id}, for logs
   * @param runStartedAt start of the partition run
   * @param activeClearsReserved whether a list card in state ACTIVE clears {@code reserved}: true
   *     for sources whose cards show reservations, false for sources whose reservations come from
   *     RECONCILE runs (adapters with {@link CrawlMode#RECONCILE})
   */
  public record CrawlScope(
      String source,
      Partition partition,
      CrawlMode mode,
      long runId,
      Instant runStartedAt,
      boolean activeClearsReserved) {
    public CrawlScope {
      Objects.requireNonNull(source, "source");
      Objects.requireNonNull(partition, "partition");
      Objects.requireNonNull(mode, "mode");
      Objects.requireNonNull(runStartedAt, "runStartedAt");
    }
  }

  /**
   * Result of applying one detail.
   *
   * @param listingId the listing
   * @param statusBefore status before
   * @param statusAfter status after (null if the listing no longer exists)
   * @param changed any observed value changed
   */
  public record DetailOutcome(
      long listingId, String statusBefore, String statusAfter, boolean changed) {}

  /**
   * Reads the building features of a stored detail (no I/O): the stored payload, the listing's
   * title and the stored description. See {@code SourceAdapter.buildingFeatures}.
   */
  @FunctionalInterface
  public interface FeatureReader {
    BuildingFeatures read(String payloadJson, String title, String descriptionText);
  }

  /**
   * Result of reprocessing the stored details of one source.
   *
   * @param source the source code
   * @param listings listings with a stored detail that were read
   * @param changed listings whose stored values changed
   * @param featuresChanged of those, listings whose building features changed
   * @param topFloorChanged of those, listings whose top floor changed
   * @param errors listings that could not be reprocessed (logged)
   */
  public record ReprocessCounts(
      String source,
      int listings,
      int changed,
      int featuresChanged,
      int topFloorChanged,
      int errors) {}

  /** A new sink for one crawl run (deduplicates within the run). */
  public RunSink openSink(CrawlScope scope) {
    return new RunSink(this, scope);
  }

  /** The current time as stored ({@code timestamptz} precision). */
  public Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  // --- rule 1 and 8: crawl upsert ------------------------------------------------------------

  UpsertOutcome upsertFromCrawl(CrawlScope scope, ListingSummary s) {
    return tx.execute(status -> upsert(scope, s));
  }

  private UpsertOutcome upsert(CrawlScope scope, ListingSummary s) {
    Instant now = now();
    Optional<StoredListing> existing = repository.lock(scope.source(), s.externalId());
    if (existing.isEmpty()) {
      StoredListing l = new StoredListing();
      l.source = scope.source();
      l.externalId = s.externalId();
      l.url = PiiRedactor.redactUrl(s.url(), s.externalId());
      l.propertyType = s.type().name();
      l.status = ACTIVE;
      l.firstSeenAt = now;
      mergeSummary(l, s, now, true, false);
      applyListState(l, s.state(), now, scope.activeClearsReserved());
      // FIX-B: first seen already sold (a RE/MAX sold card): removed_at is not a sale date
      l.soldBeforeTracking = SOLD_CONFIRMED.equals(l.status);
      l.partitionKey = scope.partition().key();
      l.lastSeenAt = now;
      l.missingCompleteRuns = 0;
      Optional<Long> id = repository.insertIfAbsent(l);
      if (id.isPresent()) {
        if (s.price() != null) {
          repository.insertPrice(id.get(), now, l.priceCzk, l.priceOnRequest);
        }
        return UpsertOutcome.NEW;
      }
      existing = repository.lock(scope.source(), s.externalId());
      if (existing.isEmpty()) {
        throw new IllegalStateException("listing vanished during upsert: " + s.externalId());
      }
    }
    StoredListing l = existing.get();
    StoredListing before = l.copy();
    l.url = PiiRedactor.redactUrl(s.url(), s.externalId());
    mergeSummary(l, s, now, false, false);
    applyListState(l, s.state(), now, scope.activeClearsReserved());
    l.partitionKey = scope.partition().key();
    l.lastSeenAt = now;
    l.missingCompleteRuns = 0;
    repository.update(l, now());
    return before.observedValues().equals(l.observedValues())
        ? UpsertOutcome.UNCHANGED
        : UpsertOutcome.CHANGED;
  }

  /** Rule 1 state mapping and rule 8 (seen again) for a list card. */
  private void applyListState(
      StoredListing l, ListingState state, Instant now, boolean activeClearsReserved) {
    if (state == ListingState.SOLD) {
      markSold(l, null, RemovalEvidence.REMAX_SOLD_BADGE, now);
      return;
    }
    revive(l);
    if (state == ListingState.RESERVED) {
      l.reserved = true;
    } else if (activeClearsReserved) {
      l.reserved = false;
    }
  }

  /** Rule 8: MISSING → ACTIVE; REMOVED / SOLD_CONFIRMED → ACTIVE with relist_count + 1. */
  private static void revive(StoredListing l) {
    switch (l.status) {
      case MISSING -> {
        l.status = ACTIVE;
        l.missingSince = null;
      }
      case REMOVED, SOLD_CONFIRMED -> {
        l.status = ACTIVE;
        l.relistCount++;
        l.removedAt = null;
        l.removalEvidence = null;
        l.missingSince = null;
        l.soldBeforeTracking = false; // on the market now, while tracked
      }
      default -> {}
    }
  }

  /**
   * Rule 1: merges the observed (non-null) values; null never overwrites. A price row is added when
   * (price_czk, price_on_request) changes or on the first observed price; free text is redacted.
   * The seller kind follows the list-card rule of {@link #sellerKind}; a detail applies its own
   * first ({@link #mergeDetail}). For a plot, a list card never overwrites a stored subtype.
   */
  private void mergeSummary(
      StoredListing l, ListingSummary s, Instant now, boolean isNew, boolean fromDetail) {
    if (s.type() != PropertyType.UNKNOWN) {
      l.propertyType = s.type().name();
    }
    // a plot's list-card kind (a title guess) only fills an empty subtype; a detail may overwrite
    boolean cardKindOfPlot =
        !fromDetail && "LAND".equals(l.propertyType) && l.propertySubtype != null;
    if (!cardKindOfPlot) {
      l.propertySubtype = keep(l.propertySubtype, s.subtype());
    }
    l.title = keep(l.title, PiiRedactor.redact(s.title()));
    l.disposition = keep(l.disposition, s.disposition());
    l.usableAreaM2 = keep(l.usableAreaM2, scale2(s.usableAreaM2()));
    l.landAreaM2 = keep(l.landAreaM2, scale2(s.landAreaM2()));
    Locality loc = s.locality();
    if (loc != null) {
      l.localityText = keep(l.localityText, PiiRedactor.redactContacts(loc.text()));
      l.city = keep(l.city, loc.city());
      l.district = keep(l.district, loc.district());
      l.region = keep(l.region, loc.region());
      l.postcode = keep(l.postcode, loc.postcode());
    }
    GeoPoint p = s.location();
    if (p != null) {
      l.lat = p.lat();
      l.lon = p.lon();
    }
    l.agencyName = keep(l.agencyName, s.agencyName());
    l.agencyRef = keep(l.agencyRef, s.agencyRef());
    l.sellerKind = sellerKind(l.sellerKind, s.sellerKind(), false);
    l.sellerGroupHash = keep(l.sellerGroupHash, s.sellerGroupHash());
    l.sourceCreatedAt = keep(l.sourceCreatedAt, micros(s.sourceCreatedAt()));
    l.expiresAt = keep(l.expiresAt, micros(s.expiresAt()));
    Price price = s.price();
    if (price != null) {
      boolean neverObserved = l.priceCzk == null && !l.priceOnRequest;
      boolean differs =
          !Objects.equals(l.priceCzk, price.czk()) || l.priceOnRequest != price.onRequest();
      if (differs || neverObserved) {
        l.priceNote = price.note();
        if (!isNew) {
          repository.insertPrice(l.id, now, price.czk(), price.onRequest());
        }
      } else if (price.note() != null) {
        l.priceNote = price.note();
      }
      l.priceCzk = price.czk();
      l.priceOnRequest = price.onRequest();
    }
  }

  /**
   * The seller kind after an observation: UNKNOWN never replaces a known kind; a detail's known
   * kind replaces any; a list card's known kind only fills null or UNKNOWN, so a guess from the
   * card snippet never overwrites what the detail page said.
   */
  static String sellerKind(String stored, SellerKind observed, boolean fromDetail) {
    if (observed == null) {
      return stored;
    }
    if (observed == SellerKind.UNKNOWN) {
      return stored == null ? observed.name() : stored;
    }
    boolean storedUnknown = stored == null || SellerKind.UNKNOWN.name().equals(stored);
    return fromDetail || storedUnknown ? observed.name() : stored;
  }

  // --- rule 5 and 9: after a COMPLETE run ----------------------------------------------------

  /**
   * Rule 5, after a COMPLETE FULL run of {@code partition}: unseen ACTIVE listings become MISSING
   * and every unseen ACTIVE or MISSING listing gets {@code missing_complete_runs + 1}.
   * Watchlist-only listings ({@code partition_key} null) are never touched (rule 10).
   *
   * @return {newly MISSING, counters incremented}
   */
  public int[] markMissing(String source, Partition partition, Instant runStartedAt) {
    int[] counts =
        tx.execute(status -> repository.markMissing(source, partition.key(), runStartedAt, now()));
    log.info(
        "lifecycle source={} partition={} missing={} missingRunsIncremented={}",
        source,
        partition.key(),
        counts[0],
        counts[1]);
    return counts;
  }

  /**
   * Rule 9, after a COMPLETE RECONCILE run: ACTIVE listings of the partition it did not see get
   * {@code reserved = true}, those it saw {@code false}. Never marks anything MISSING.
   *
   * @return {set reserved, cleared}
   */
  public int[] reconcileReserved(String source, Partition partition, Instant runStartedAt) {
    int[] counts =
        tx.execute(
            status -> repository.reconcileReserved(source, partition.key(), runStartedAt, now()));
    log.info(
        "lifecycle source={} partition={} reserved={} unreserved={}",
        source,
        partition.key(),
        counts[0],
        counts[1]);
    return counts;
  }

  /** ACTIVE listings of {@code source} in {@code partition} (the collapse guard, FIX-B). */
  public int activeCount(String source, Partition partition) {
    return repository.activeCount(source, partition.key());
  }

  // --- rule 6 and 7: details ---------------------------------------------------------------

  /**
   * Rule 6: the detail queue of a source after a run that started at {@code sourceRunStartedAt}:
   * MISSING first (oldest {@code missing_since}); then never detail-fetched listings that match the
   * interest profile of their type (price at most its maximum or on request; FEAT), houses before
   * flats, newest first; then the other never detail-fetched listings round-robin across partitions
   * (FLAT, HOUSE, FLAT, …), newest {@code source_created_at} first within a partition (nulls last,
   * then newest {@code first_seen_at}). NEW listings (first seen since {@code sourceRunStartedAt})
   * and backfill share that order, so the order does not depend on {@code sourceRunStartedAt}; the
   * parameter stays for callers. Last, once each, listings whose {@code expires_at} has passed but
   * that a crawl still saw (a bazos renewal), so the detail refreshes {@code expires_at}. The cap
   * counts all of them.
   *
   * @param limit the most listings to return (the detail cap)
   */
  public List<ListingRef> detailQueue(String source, Instant sourceRunStartedAt, int limit) {
    if (limit <= 0) {
      return List.of();
    }
    return repository.detailQueue(source, now(), limit);
  }

  /** Rule 7: applies a {@link DetailResult} to the listing {@code ref} names. */
  public DetailOutcome applyDetail(ListingRef ref, DetailResult result) {
    Objects.requireNonNull(ref, "ref");
    Objects.requireNonNull(result, "result");
    return tx.execute(status -> apply(ref, result));
  }

  private DetailOutcome apply(ListingRef ref, DetailResult result) {
    Optional<StoredListing> found = repository.lock(ref.listingId());
    if (found.isEmpty()) {
      log.warn("lifecycle detail for unknown listing id={}", ref.listingId());
      return new DetailOutcome(ref.listingId(), null, null, false);
    }
    StoredListing l = found.get();
    StoredListing before = l.copy();
    Instant now = now();
    // a watched URL no crawl and no detail has seen yet: its first observation is this one. An
    // Error observed nothing (detail_fetched_at stays null), so it does not count (FIX-D)
    boolean neverObserved = l.partitionKey == null && l.detailFetchedAt == null;
    switch (result) {
      case DetailResult.Active a -> {
        ListingDetail d = a.detail();
        if (!d.fields().externalId().equals(l.externalId)) {
          return applyError(l, before, "detail of a different listing: " + d.fields().externalId());
        }
        mergeDetail(l, d, now);
        ListingState state = d.fields().state();
        if (state == ListingState.SOLD) {
          markSold(l, null, RemovalEvidence.REMAX_SOLD_BADGE, now);
          l.soldBeforeTracking |= neverObserved;
          l.lastDetailStatus = "SOLD";
        } else {
          revive(l);
          l.reserved = state == ListingState.RESERVED;
          l.missingCompleteRuns = 0;
          l.lastDetailStatus = ACTIVE;
        }
        l.detailFetchedAt = now;
      }
      case DetailResult.Inactive i -> {
        Instant since = i.since() == null ? null : i.since().atStartOfDay(PRAGUE).toInstant();
        markRemoved(l, since, i.evidence(), now);
        // FIX-D: gone at the first observation: never on the market while tracked
        l.soldBeforeTracking |= neverObserved && REMOVED.equals(l.status);
        l.lastDetailStatus = "INACTIVE";
        l.detailFetchedAt = now;
      }
      case DetailResult.NotFound n -> {
        markRemoved(l, null, n.evidence(), now);
        l.soldBeforeTracking |= neverObserved && REMOVED.equals(l.status);
        l.lastDetailStatus = "NOT_FOUND";
        l.detailFetchedAt = now;
      }
      case DetailResult.Sold s -> {
        if (s.detail() != null && s.detail().fields().externalId().equals(l.externalId)) {
          mergeDetail(l, s.detail(), now);
        }
        markSold(l, null, s.evidence(), now);
        l.soldBeforeTracking |= neverObserved;
        l.lastDetailStatus = "SOLD";
        l.detailFetchedAt = now;
      }
      case DetailResult.Error e -> {
        if (SaleOffer.isNotASale(e)) {
          // FIX-D: a definite answer, recorded, so the detail queue does not take it again
          l.detailFetchedAt = now;
          return applyError(l, before, e.message(), NOT_SALE);
        }
        return applyError(l, before, e.message());
      }
    }
    repository.update(l, now());
    return new DetailOutcome(
        l.id, before.status, l.status, !before.observedValues().equals(l.observedValues()));
  }

  /**
   * Rule 7, Error: no state change, except that a listing still MISSING after two COMPLETE runs
   * becomes REMOVED with {@code absent_2_runs} ({@code removed_at = missing_since}).
   */
  private DetailOutcome applyError(StoredListing l, StoredListing before, String message) {
    return applyError(l, before, message, "ERROR");
  }

  /**
   * Rule 7, Error, with {@code last_detail_status = status}: {@code ERROR}, or {@value #NOT_SALE}
   * for a page that is no sale (FIX-D; the caller also sets {@code detail_fetched_at}, so the
   * listing is not queued again and the interest view leaves it out).
   */
  private DetailOutcome applyError(
      StoredListing l, StoredListing before, String message, String status) {
    log.info("lifecycle detail error listing={} message=\"{}\"", l.id, message);
    l.lastDetailStatus = status;
    if (MISSING.equals(l.status) && l.missingCompleteRuns >= 2) {
      l.status = REMOVED;
      l.removedAt = l.missingSince != null ? l.missingSince : now();
      l.removalEvidence = expiredOr(l, l.removedAt, RemovalEvidence.ABSENT_2_RUNS);
    }
    repository.update(l, now());
    return new DetailOutcome(
        l.id, before.status, l.status, !before.observedValues().equals(l.observedValues()));
  }

  /** Rule 7, Inactive / NotFound. A SOLD_CONFIRMED listing stays sold. */
  private void markRemoved(StoredListing l, Instant sourceDate, String evidence, Instant now) {
    if (SOLD_CONFIRMED.equals(l.status)) {
      return;
    }
    if (REMOVED.equals(l.status)
        && l.removedAt != null
        && !RemovalEvidence.ABSENT_2_RUNS.equals(l.removalEvidence)) {
      return;
    }
    Instant removedAt = removalTime(l, sourceDate, now);
    l.status = REMOVED;
    l.removedAt = removedAt;
    l.removalEvidence = expiredOr(l, removedAt, evidence);
  }

  /** Rule 7, Sold or a SOLD card: SOLD_CONFIRMED; an earlier removal time is kept. */
  private void markSold(StoredListing l, Instant sourceDate, String evidence, Instant now) {
    if (SOLD_CONFIRMED.equals(l.status)) {
      if (l.removalEvidence == null) {
        l.removalEvidence = evidence;
      }
      return;
    }
    Instant removedAt =
        REMOVED.equals(l.status) && l.removedAt != null
            ? l.removedAt
            : removalTime(l, sourceDate, now);
    l.status = SOLD_CONFIRMED;
    l.removedAt = removedAt;
    l.removalEvidence = evidence;
  }

  /**
   * {@code removed_at}: the source date, else {@code missing_since}, else now; never before the
   * last sighting {@code last_seen_at} (FIX-B: an idnes "inactive since" older than our first visit
   * gave a negative time on the market; FIX-D: nor older than the last crawl that still listed it,
   * so the later of the source date and {@code last_seen_at}). {@code missing_since} and now are
   * always after the last sighting.
   */
  private static Instant removalTime(StoredListing l, Instant sourceDate, Instant now) {
    if (sourceDate != null) {
      Instant lastSighting = l.lastSeenAt != null ? l.lastSeenAt : l.firstSeenAt;
      return lastSighting != null && sourceDate.isBefore(lastSighting) ? lastSighting : sourceDate;
    }
    return l.missingSince != null ? l.missingSince : now;
  }

  /** {@code expired} if the listing had expired by {@code removedAt}, else {@code evidence}. */
  private static String expiredOr(StoredListing l, Instant removedAt, String evidence) {
    if (l.expiresAt != null && !l.expiresAt.isAfter(removedAt)) {
      return RemovalEvidence.EXPIRED;
    }
    return evidence;
  }

  /**
   * Merges a detail page: its summary fields (rule 1, but no {@code partition_key} and no {@code
   * last_seen_at}), floors, canonical URL, {@code listing_detail} (redacted payload and
   * description) and the top floor (rule 11).
   */
  private void mergeDetail(StoredListing l, ListingDetail d, Instant now) {
    // FIX-B: the detail page's seller kind may replace what a list card guessed
    l.sellerKind = sellerKind(l.sellerKind, d.fields().sellerKind(), true);
    mergeSummary(l, d.fields(), now, false, true);
    if (d.canonicalUrl() != null) {
      l.url = PiiRedactor.redactUrl(d.canonicalUrl(), l.externalId);
    }
    // FIX-B: a negative floor is a misreading (idnes "2.-3. patro" was -2), never stored
    l.floorNp = keep(l.floorNp, d.floorNp() == null || d.floorNp() < 0 ? null : d.floorNp());
    l.floorsTotal = keep(l.floorsTotal, d.floorsTotal());
    l.undergroundFloors = keep(l.undergroundFloors, d.undergroundFloors());
    String description = PiiRedactor.redact(d.descriptionText());
    String payload = null;
    if (d.payloadJson() != null) {
      payload = PiiRedactor.redactJsonObject(d.payloadJson());
      if (payload == null) {
        log.warn("lifecycle listing={} payloadJson is not a JSON object; stored as {{}}", l.id);
        payload = "{}";
      }
    }
    repository.upsertDetail(l.id, now, payload, description);
    FeatureMerge.apply(l, d.features(), false);
    String text = description != null ? description : repository.description(l.id).orElse(null);
    recomputeTopFloor(l, text);
  }

  /** Rule 11: the top floor from the floors and the (stored) description. */
  private void recomputeTopFloor(StoredListing l, String text) {
    Optional<TopFloor> decision =
        topFloor.classify(
            PropertyType.valueOf(l.propertyType),
            new TopFloorInput(l.floorNp, l.floorsTotal, text));
    if (decision.isEmpty()) {
      l.topFloor = null;
      l.topFloorEvidence = null;
    } else {
      if (TopFloor.INCONSISTENT.equals(decision.get().evidence())) {
        log.info(
            "lifecycle listing={} top floor inconsistent: floor_np={} > floors_total={}",
            l.id,
            l.floorNp,
            l.floorsTotal);
      }
      l.topFloor = decision.get().value().name();
      l.topFloorEvidence = decision.get().storedEvidence();
    }
  }

  // --- reprocessing stored details (FEAT) -----------------------------------------------------

  /**
   * Re-derives the building features (rule 12) and the top floor (rule 11) of every listing of
   * {@code source} that has a stored detail, from the stored payload and description: no network.
   * Each listing is its own transaction; a failure is logged and counted, the rest go on. Values
   * read from text are re-read (see {@link FeatureMerge}); field values follow rule 12.
   */
  public ReprocessCounts reprocessDetails(String source, FeatureReader reader) {
    Objects.requireNonNull(reader, "reader");
    List<Long> ids = repository.listingsWithDetail(source);
    int changed = 0;
    int features = 0;
    int topFloors = 0;
    int errors = 0;
    for (long id : ids) {
      try {
        int flags = tx.execute(status -> reprocessOne(id, reader));
        if (flags != 0) {
          changed++;
        }
        if ((flags & 2) != 0) {
          features++;
        }
        if ((flags & 4) != 0) {
          topFloors++;
        }
      } catch (RuntimeException e) {
        errors++;
        log.warn("lifecycle reprocess listing={} failed: {}", id, e.toString());
      }
    }
    ReprocessCounts counts =
        new ReprocessCounts(source, ids.size(), changed, features, topFloors, errors);
    log.info(
        "lifecycle reprocess source={} listings={} changed={} featuresChanged={}"
            + " topFloorChanged={} errors={}",
        source,
        counts.listings(),
        counts.changed(),
        counts.featuresChanged(),
        counts.topFloorChanged(),
        counts.errors());
    return counts;
  }

  /** One listing: 0 unchanged, else 1 | 2 (features changed) | 4 (top floor changed). */
  private int reprocessOne(long id, FeatureReader reader) {
    Optional<StoredListing> found = repository.lock(id);
    Optional<ListingRepository.StoredDetail> detail = repository.storedDetail(id);
    if (found.isEmpty() || detail.isEmpty()) {
      return 0;
    }
    StoredListing l = found.get();
    StoredListing before = l.copy();
    String description = detail.get().description();
    FeatureMerge.apply(l, reader.read(detail.get().payload(), l.title, description), true);
    recomputeTopFloor(l, description);
    if (before.observedValues().equals(l.observedValues())) {
      return 0;
    }
    repository.update(l, now());
    int flags = 1;
    if (!before.featureValues().equals(l.featureValues())) {
      flags |= 2;
    }
    if (!Objects.equals(before.topFloor, l.topFloor)
        || !Objects.equals(before.topFloorEvidence, l.topFloorEvidence)) {
      flags |= 4;
    }
    return flags;
  }

  // ---------------------------------------------------------------------------------------------

  private static <T> T keep(T stored, T observed) {
    return observed != null ? observed : stored;
  }

  private static BigDecimal scale2(BigDecimal v) {
    return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
  }

  private static Instant micros(Instant i) {
    return i == null ? null : i.truncatedTo(ChronoUnit.MICROS);
  }
}
