package cz.propertytracker.property;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Matches listings to properties ({@link MatchRules}, {@link PropertyGrouper}) and detects relists
 * ({@link RelistDetector}). No network: it reads and writes the database only.
 *
 * <p>Matching is always a <b>full rebuild</b> (about a second on the live data): the grouping is a
 * function of the listings alone, never of the history, so an incremental run could not differ from
 * it except by being wrong. {@link #afterChange} is the hook of crawls, re-fetches and watchlist
 * runs: the last run to finish (no other {@code crawl_run} still RUNNING) rebuilds.
 *
 * <p>A rebuild is one transaction holding an advisory lock, so rebuilds never overlap. It writes in
 * a fixed order (listing id) and sets {@code lock_timeout}: when it waits too long for a row a
 * crawl holds, it gives way (rolls back), pauses and runs again, so a crawl's own writes never lose
 * a deadlock to it. Property ids are kept where possible: a group re-uses the stored property of
 * its first listing that has one not taken by another group. Properties left without listings are
 * deleted.
 */
@Service
public class PropertyMatchingService {

  private static final Logger log = LoggerFactory.getLogger(PropertyMatchingService.class);

  /**
   * Counts of one run.
   *
   * @param mode always FULL
   * @param trigger who asked (admin, crawl:&lt;source&gt;, watchlist)
   * @param listings listings in the database
   * @param dirty listings assigned (all of them)
   * @param assigned listings assigned in this run
   * @param properties properties after the run
   * @param multiListingProperties of those, properties with two or more listings
   * @param listingsInMultiListingProperties listings in such properties
   * @param listingsMoved listings whose property changed
   * @param matchesChanged {@code property_match} rows inserted or changed
   * @param propertiesCreated new property rows
   * @param propertiesDeleted properties deleted because no listing points at them any more
   * @param relisted listings flagged as relisted after the run
   * @param relistsChanged listings whose relist values changed
   * @param ambiguous assigned listings left alone because two properties matched equally well
   * @param rules assigned listings per rule
   * @param millis duration
   */
  public record Report(
      String mode,
      String trigger,
      int listings,
      int dirty,
      int assigned,
      int properties,
      int multiListingProperties,
      int listingsInMultiListingProperties,
      int listingsMoved,
      int matchesChanged,
      int propertiesCreated,
      int propertiesDeleted,
      int relisted,
      int relistsChanged,
      int ambiguous,
      Map<String, Integer> rules,
      long millis) {}

  private final PropertyRepository repository;
  private final PropertyMatchingProperties settings;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final MatchRules rules;
  private final RelistDetector relists;
  private final JsonMapper json = JsonMapper.shared();

  public PropertyMatchingService(
      PropertyRepository repository,
      PropertyMatchingProperties settings,
      TransactionTemplate tx,
      ObjectProvider<Clock> clock) {
    this.repository = repository;
    this.settings = settings;
    this.tx = tx;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
    this.rules = new MatchRules(settings);
    this.relists = new RelistDetector(settings.relistWindow(), settings.relistGrace());
  }

  /** The settings in use. */
  public PropertyMatchingProperties settings() {
    return settings;
  }

  /** Rebuilds every property (admin {@code ?full=true}). */
  public Report rebuild() {
    return rebuild("admin");
  }

  /** Rebuilds every property for {@code trigger}; retried when it gives way to a crawl. */
  public Report rebuild(String trigger) {
    int attempt = 0;
    long backoff = settings.rebuildRetryBackoff().toMillis();
    while (true) {
      try {
        return run(trigger);
      } catch (RuntimeException e) {
        if (!yields(e) || attempt >= settings.rebuildRetries()) {
          throw e;
        }
        attempt++;
        log.info(
            "property rebuild trigger={} gave way ({}), attempt {} of {} in {} ms",
            trigger,
            e.getClass().getSimpleName(),
            attempt,
            settings.rebuildRetries(),
            backoff);
        try {
          Thread.sleep(backoff);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw e;
        }
        backoff *= 2;
      }
    }
  }

  /** Same as {@link #rebuild(String)} (kept for the callers of the former incremental run). */
  public Report matchChanged(String trigger) {
    return rebuild(trigger);
  }

  /**
   * The hook after a crawl, a re-fetch or a watchlist run (and after a watchlist add): rebuilds
   * when enabled and no other run is still active ({@link PropertyRepository#activeRuns}); the last
   * run to finish does it. Never throws: a failure is logged and the next run catches up.
   *
   * @return the report, or null if disabled, deferred to another run, or failed
   */
  public Report afterChange(String trigger, boolean enabled) {
    if (!enabled) {
      return null;
    }
    try {
      int active = repository.activeRuns();
      if (active > 0) {
        log.info(
            "property matching after {} deferred: {} other run(s) still active", trigger, active);
        return null;
      }
      return rebuild(trigger);
    } catch (RuntimeException e) {
      log.warn("property matching after {} failed: {}", trigger, e.toString());
      return null;
    }
  }

  /** A lock timeout, a deadlock or a serialisation failure: the rebuild may simply run again. */
  static boolean yields(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof org.springframework.dao.PessimisticLockingFailureException) {
        return true;
      }
      if (t instanceof java.sql.SQLException sql
          && sql.getSQLState() != null
          && Set.of("55P03", "40P01", "40001").contains(sql.getSQLState())) {
        return true;
      }
      if (t.getCause() == t) {
        break;
      }
    }
    return false;
  }

  private Report run(String trigger) {
    long start = System.nanoTime();
    Report r = tx.execute(status -> runLocked(trigger, start));
    Objects.requireNonNull(r);
    log.info(
        "property matching {} trigger={} listings={} properties={} multi={} moved={}"
            + " matchesChanged={} created={} deleted={} relisted={} relistsChanged={}"
            + " ambiguous={} rules={} ms={}",
        r.mode(),
        r.trigger(),
        r.listings(),
        r.properties(),
        r.multiListingProperties(),
        r.listingsMoved(),
        r.matchesChanged(),
        r.propertiesCreated(),
        r.propertiesDeleted(),
        r.relisted(),
        r.relistsChanged(),
        r.ambiguous(),
        r.rules(),
        r.millis());
    return r;
  }

  private Report runLocked(String trigger, long start) {
    repository.lock();
    repository.setLockTimeout(settings.rebuildLockTimeout());
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    String mode = "FULL";
    List<MatchListing> listings = repository.listings(settings);
    Map<Long, MatchListing> byId =
        listings.stream().collect(Collectors.toMap(l -> l.id, Function.identity()));
    String fingerprint = settings.fingerprint();
    Map<Long, String> hashes = new HashMap<>();
    for (MatchListing l : listings) {
      hashes.put(l.id, l.inputHash(fingerprint));
    }
    List<Long> dirty = listings.stream().map(l -> l.id).toList();

    Map<Long, Map<Long, Double>> pairs = repository.spatialPairs(settings);
    PropertyGrouper grouper =
        new PropertyGrouper(rules, listings, id -> pairs.getOrDefault(id, Map.of()));
    PropertyGrouper.Result result = grouper.rebuild();

    // property ids: fixed groups keep theirs; a new group re-uses one of its listings' stored ids
    Set<Long> claimed = new HashSet<>();
    for (Long g : result.groups().keySet()) {
      if (g > 0) {
        claimed.add(g);
      }
    }
    Map<Long, Long> propertyOfGroup = new TreeMap<>();
    List<Long> needNew = new ArrayList<>();
    for (long g = -1; result.groups().containsKey(g); g--) {
      Long reuse = null;
      for (Long id : result.groups().get(g)) {
        Long stored = byId.get(id).propertyId;
        if (stored != null && !claimed.contains(stored)) {
          reuse = stored;
          break;
        }
      }
      if (reuse != null) {
        claimed.add(reuse);
        propertyOfGroup.put(g, reuse);
      } else {
        needNew.add(g);
      }
    }
    List<Long> created = repository.createProperties(needNew.size(), now);
    for (int i = 0; i < needNew.size(); i++) {
      propertyOfGroup.put(needNew.get(i), created.get(i));
    }

    Map<Long, Long> newProperty = new TreeMap<>();
    Set<Long> touched = new TreeSet<>();
    List<PropertyRepository.MatchRow> rows = new ArrayList<>();
    Map<String, Integer> ruleCounts = new TreeMap<>();
    int ambiguous = 0;
    List<PropertyGrouper.Assignment> byListing =
        result.assignments().values().stream()
            .sorted(java.util.Comparator.comparingLong(PropertyGrouper.Assignment::listingId))
            .toList();
    for (PropertyGrouper.Assignment a : byListing) {
      long pid = a.group() > 0 ? a.group() : propertyOfGroup.get(a.group());
      MatchListing l = byId.get(a.listingId());
      if (!Objects.equals(l.propertyId, pid)) {
        newProperty.put(l.id, pid);
        touched.add(pid);
        if (l.propertyId != null) {
          touched.add(l.propertyId);
        }
      }
      rows.add(
          new PropertyRepository.MatchRow(
              l.id,
              pid,
              a.rule(),
              a.confidence(),
              json.writeValueAsString(a.evidence()),
              hashes.get(l.id),
              l.approximateLocation));
      ruleCounts.merge(a.rule().name(), 1, Integer::sum);
      if (a.evidence().containsKey("ambiguous")) {
        ambiguous++;
      }
    }
    int moved = repository.setProperties(newProperty);
    int matchesChanged = repository.upsertMatches(rows, now);

    // relists over the final properties
    Map<Long, List<MatchListing>> members = new TreeMap<>();
    for (Map.Entry<Long, List<Long>> e : result.groups().entrySet()) {
      long pid = e.getKey() > 0 ? e.getKey() : propertyOfGroup.get(e.getKey());
      List<MatchListing> list = members.computeIfAbsent(pid, k -> new ArrayList<>());
      e.getValue().forEach(id -> list.add(byId.get(id)));
    }
    Map<Long, RelistDetector.Relist> found = relists.detect(members.values());
    Map<Long, RelistDetector.Relist> changedRelists = new LinkedHashMap<>();
    int relisted = 0;
    for (MatchListing l : listings) {
      RelistDetector.Relist r = found.getOrDefault(l.id, RelistDetector.Relist.NONE);
      if (r.relistedAt() != null) {
        relisted++;
      }
      if (!Objects.equals(r.relistedAt(), l.relistedAt)
          || !Objects.equals(r.relistedAsListingId(), l.relistedAsListingId)) {
        changedRelists.put(l.id, r);
      }
    }
    int relistsChanged = repository.setRelists(changedRelists);
    repository.touch(touched, now);
    int deleted = repository.deleteEmpty();

    int multi = 0;
    int inMulti = 0;
    for (List<MatchListing> list : members.values()) {
      if (list.size() > 1) {
        multi++;
        inMulti += list.size();
      }
    }
    return new Report(
        mode,
        trigger,
        listings.size(),
        dirty.size(),
        result.assignments().size(),
        members.size(),
        multi,
        inMulti,
        moved,
        matchesChanged,
        created.size(),
        deleted,
        relisted,
        relistsChanged,
        ambiguous,
        ruleCounts,
        millis(start));
  }

  private static long millis(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }
}
