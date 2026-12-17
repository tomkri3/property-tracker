package cz.propertytracker.property;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Groups listings into properties (pure, deterministic). Listings are taken one at a time in the
 * order they were first seen (then by id). A listing joins the property of a listing it matches
 * ({@link MatchRules#match}) only if it conflicts with none of that property's listings ({@link
 * MatchRules#conflict}; prices only between two active listings): the chaining guard. When several
 * properties qualify, the strongest match wins; if the best two are equally strong (the same
 * confidence and no price gap tells them apart), the listing is ambiguous and gets a property of
 * its own. A listing nothing qualifies for founds a new property ({@link MatchRule#ANCHOR}).
 *
 * <p>When the best two properties are equally strong, a known price gap decides: the partner with
 * the closer price wins. Every run assigns every listing; the result depends on the listings only.
 */
final class PropertyGrouper {

  /** At most this many refused or ambiguous candidates are kept in the evidence. */
  static final int MAX_EVIDENCE_ITEMS = 10;

  /** Spatial candidates of a listing: listing id to geography distance (m) within its radius. */
  @FunctionalInterface
  interface Spatial {
    Map<Long, Double> neighbours(long listingId);
  }

  /**
   * The outcome for one assigned listing.
   *
   * @param group the new group (negative), numbered in assignment order
   * @param partnerId the listing it matched, null for an anchor
   */
  record Assignment(
      long listingId,
      long group,
      MatchRule rule,
      double confidence,
      Long partnerId,
      Map<String, Object> evidence) {}

  /**
   * The grouping.
   *
   * @param assignments the assigned listings, in assignment order
   * @param groups every group with its listing ids in order
   */
  record Result(Map<Long, Assignment> assignments, Map<Long, List<Long>> groups) {}

  /** Order in which listings are assigned (and new groups numbered). */
  static final Comparator<MatchListing> ORDER =
      Comparator.comparing((MatchListing l) -> l.firstSeenAt).thenComparingLong(l -> l.id);

  private record Candidate(MatchListing partner, MatchRules.Match match, Long priceGap) {
    /** Equally good: the same confidence, and no known price gap that tells them apart. */
    boolean tiesWith(Candidate o) {
      return match.confidence() == o.match.confidence()
          && (priceGap == null || o.priceGap == null || priceGap.equals(o.priceGap));
    }
  }

  private static final Comparator<Candidate> STRONGEST =
      Comparator.comparingDouble((Candidate c) -> -c.match().confidence())
          .thenComparing(Candidate::priceGap, Comparator.nullsLast(Comparator.<Long>naturalOrder()))
          .thenComparing(
              c -> c.match().distanceM(), Comparator.nullsLast(Comparator.<Double>naturalOrder()))
          .thenComparing(c -> c.partner().firstSeenAt)
          .thenComparingLong(c -> c.partner().id);

  private final MatchRules rules;
  private final Map<Long, MatchListing> all;
  private final Spatial spatial;
  private final Map<String, List<MatchListing>> byRef = new HashMap<>();
  private final Map<String, List<MatchListing>> byCityArea = new HashMap<>();

  PropertyGrouper(MatchRules rules, Collection<MatchListing> listings, Spatial spatial) {
    this.rules = rules;
    this.spatial = spatial;
    Map<Long, MatchListing> m = new LinkedHashMap<>();
    listings.stream().sorted(ORDER).forEach(l -> m.put(l.id, l));
    this.all = m;
    int minRef = rules.settings().minRefLength();
    for (MatchListing l : all.values()) {
      if (!l.matchable()) {
        continue;
      }
      String ref = l.significantRef(minRef);
      if (ref != null) {
        byRef.computeIfAbsent(ref, k -> new ArrayList<>()).add(l);
      }
      if (l.cityKey != null && l.usableArea != null && !"LAND".equals(l.type)) {
        byCityArea
            .computeIfAbsent(cityAreaKey(l, bucket(l.usableArea)), k -> new ArrayList<>())
            .add(l);
      }
    }
  }

  /** Every listing that could match {@code l} by some rule (conflicts not checked), by id. */
  Set<Long> candidates(MatchListing l) {
    Set<Long> out = new TreeSet<>();
    if (!l.matchable()) {
      return out;
    }
    String ref = l.significantRef(rules.settings().minRefLength());
    if (ref != null) {
      byRef.getOrDefault(ref, List.of()).forEach(m -> out.add(m.id));
    }
    if (l.cityKey != null && l.usableArea != null && !"LAND".equals(l.type)) {
      long b = bucket(l.usableArea);
      for (long k = b - 1; k <= b + 1; k++) {
        byCityArea.getOrDefault(cityAreaKey(l, k), List.of()).forEach(m -> out.add(m.id));
      }
    }
    out.addAll(spatial.neighbours(l.id).keySet());
    out.remove(l.id);
    return out;
  }

  /**
   * Assigns every listing, in {@link #ORDER}. The result depends on the listings alone, never on
   * the properties stored for them.
   */
  Result rebuild() {
    Map<Long, Long> groupOf = new HashMap<>();
    Map<Long, List<Long>> groups = new TreeMap<>();
    Map<Long, Assignment> out = new LinkedHashMap<>();
    long nextGroup = -1;
    for (MatchListing l : all.values()) {
      Assignment a = place(l, groupOf, groups);
      if (a == null) {
        a = anchor(l, nextGroup--, List.of(), List.of());
      } else if (a.group() == 0) {
        a =
            new Assignment(
                a.listingId(), nextGroup--, a.rule(), a.confidence(), null, a.evidence());
      }
      groupOf.put(l.id, a.group());
      groups.computeIfAbsent(a.group(), k -> new ArrayList<>()).add(l.id);
      out.put(l.id, a);
    }
    return new Result(out, groups);
  }

  /** The assignment of {@code l} to an existing group, an anchor with evidence, or null. */
  private Assignment place(MatchListing l, Map<Long, Long> groupOf, Map<Long, List<Long>> groups) {
    if (!l.matchable()) {
      return null;
    }
    List<Map<String, Object>> refused = new ArrayList<>();
    Map<Long, Candidate> bestByGroup = new TreeMap<>();
    Map<Long, Double> near = spatial.neighbours(l.id);
    for (Long id : candidates(l)) {
      Long g = groupOf.get(id);
      MatchListing m = all.get(id);
      if (g == null || m == null) {
        continue;
      }
      Optional<MatchRules.Match> match = rules.match(l, m, near.get(id));
      if (match.isEmpty()) {
        continue;
      }
      String conflict = rules.conflict(l, m, l.active() && m.active());
      if (conflict != null) {
        refused.add(refusal(m.id, match.get().rule(), conflict, m.id));
        continue;
      }
      Long gap =
          l.priceCzk == null || m.priceCzk == null ? null : Math.abs(l.priceCzk - m.priceCzk);
      Candidate c = new Candidate(m, match.get(), gap);
      bestByGroup.merge(g, c, (x, y) -> STRONGEST.compare(x, y) <= 0 ? x : y);
    }
    List<Map.Entry<Long, Candidate>> viable = new ArrayList<>();
    for (Map.Entry<Long, Candidate> e : bestByGroup.entrySet()) {
      Map<String, Object> why = guard(l, e.getValue(), groups.get(e.getKey()));
      if (why == null) {
        viable.add(e);
      } else {
        refused.add(why);
      }
    }
    viable.sort(Map.Entry.comparingByValue(STRONGEST));
    if (viable.isEmpty()) {
      return refused.isEmpty() ? null : anchor(l, 0, refused, List.of());
    }
    Candidate best = viable.getFirst().getValue();
    if (viable.size() > 1 && viable.get(1).getValue().tiesWith(best)) {
      List<Map<String, Object>> ambiguous = new ArrayList<>();
      for (Map.Entry<Long, Candidate> e : viable) {
        if (e.getValue().tiesWith(best)) {
          Map<String, Object> a = new LinkedHashMap<>();
          a.put("listing_id", e.getValue().partner().id);
          a.put("rule", e.getValue().match().rule().name());
          ambiguous.add(a);
        }
      }
      return anchor(l, 0, refused, ambiguous);
    }
    Map<String, Object> evidence = new LinkedHashMap<>(best.match().evidence());
    if (!refused.isEmpty()) {
      evidence.put("refused", limit(refused));
    }
    return new Assignment(
        l.id,
        viable.getFirst().getKey(),
        best.match().rule(),
        best.match().confidence(),
        best.partner().id,
        evidence);
  }

  /**
   * The chaining guard: {@code l} may join the group only if it conflicts with none of its
   * listings. Null if it may, else the refusal.
   */
  private Map<String, Object> guard(MatchListing l, Candidate c, List<Long> members) {
    for (Long id : members) {
      MatchListing m = all.get(id);
      String conflict = rules.conflict(l, m, l.active() && m.active());
      if (conflict != null) {
        return refusal(c.partner().id, c.match().rule(), conflict, m.id);
      }
    }
    return null;
  }

  private static Map<String, Object> refusal(
      long partnerId, MatchRule rule, String conflict, long conflictingId) {
    Map<String, Object> r = new LinkedHashMap<>();
    r.put("listing_id", partnerId);
    r.put("rule", rule.name());
    r.put("conflict", conflict);
    if (conflictingId != partnerId) {
      r.put("conflicting_listing_id", conflictingId);
    }
    return r;
  }

  /** An anchor; group 0 means "the caller numbers it". */
  private static Assignment anchor(
      MatchListing l,
      long group,
      List<Map<String, Object>> refused,
      List<Map<String, Object>> ambiguous) {
    Map<String, Object> e = new LinkedHashMap<>();
    if (!l.matchable()) {
      e.put(
          "not_matched",
          "FLAT".equals(l.type) || "HOUSE".equals(l.type) || "LAND".equals(l.type)
              ? "not_sale"
              : "type");
    }
    if (!ambiguous.isEmpty()) {
      e.put("ambiguous", limit(ambiguous));
    }
    if (!refused.isEmpty()) {
      e.put("refused", limit(refused));
    }
    return new Assignment(l.id, group, MatchRule.ANCHOR, MatchRule.ANCHOR_CONFIDENCE, null, e);
  }

  private static List<Map<String, Object>> limit(List<Map<String, Object>> items) {
    List<Map<String, Object>> sorted = new ArrayList<>(items);
    sorted.sort(
        Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("listing_id"))
            .thenComparing(m -> String.valueOf(m.get("conflict"))));
    return sorted.size() <= MAX_EVIDENCE_ITEMS
        ? sorted
        : List.copyOf(sorted.subList(0, MAX_EVIDENCE_ITEMS));
  }

  private static String cityAreaKey(MatchListing l, long bucket) {
    return l.type + "|" + l.cityKey + "|" + bucket;
  }

  private static long bucket(BigDecimal area) {
    return (long) Math.floor(area.doubleValue());
  }
}
