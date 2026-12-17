package cz.propertytracker.geo;

import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.TextNormalizer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Postcode (PSČ) → kraj, okres and municipality, from the bundled Česká pošta table {@code
 * geo/zv_cobce_psc.csv} (cp1250, {@code ;}-separated, columns {@code
 * kodcobce;nazcobce;psc;kodobce;nazobce;kodokresu;nazokresu;kodkraj;nazevkraj;…}). Used by the
 * bazos adapter to keep only Moravskoslezský kraj (MSK) out of its nationwide lists (docs/PLAN.md
 * §10.4).
 *
 * <p>{@link #isMsk(String, String)}, in this order:
 *
 * <ol>
 *   <li>the pseudo-PSČ {@code 98765} (Slovensko) and {@code 98766} (Zahraničí) are not MSK;
 *   <li>a PSČ whose kraje are only {@value #MSK_KRAJ_CODE} is MSK; one without {@value
 *       #MSK_KRAJ_CODE} is not;
 *   <li>a PSČ split between MSK and another kraj (78386, 79305, 79351: Bruntál / Olomouc) is MSK
 *       only if the card's okres label names one of its MSK okresy (Bruntál);
 *   <li>a PSČ the table does not know falls back to the prefix rule {@code 70000–74999 ∪
 *       79200–79599}, with a warning (once per PSČ);
 *   <li>without a PSČ, the okres label decides ({@link Districts#isMsk}).
 * </ol>
 *
 * Immutable and thread-safe. A Spring bean (loaded once at startup); {@link #shared()} gives a
 * cached instance for code outside the application context (tests).
 */
@Component
public final class PostcodeRegistry {

  /** {@code kodkraj} of Moravskoslezský kraj. */
  public static final int MSK_KRAJ_CODE = 132;

  /** Classpath location of the Česká pošta table. */
  public static final String RESOURCE = "geo/zv_cobce_psc.csv";

  /** bazos pseudo-PSČ: 98765 = Slovensko, 98766 = Zahraničí. Never MSK. */
  public static final Set<String> PSEUDO_POSTCODES = Set.of("98765", "98766");

  private static final Charset CP1250 = Charset.forName("windows-1250");
  private static final Pattern NON_DIGIT = Pattern.compile("\\D");

  private static final Logger log = LoggerFactory.getLogger(PostcodeRegistry.class);

  private static volatile PostcodeRegistry shared;

  /** What the table says about one PSČ. */
  private record Entry(Set<Integer> kraje, Map<String, Integer> okresy, Set<String> obce) {}

  private final Map<String, Entry> byPostcode;
  private final Set<String> warned = ConcurrentHashMap.newKeySet();

  /** The registry of the bundled table ({@value #RESOURCE}). */
  public PostcodeRegistry() {
    this(readResource());
  }

  private PostcodeRegistry(Map<String, Entry> byPostcode) {
    this.byPostcode = Map.copyOf(byPostcode);
  }

  /** A cached registry of the bundled table, for code outside the Spring context. */
  public static PostcodeRegistry shared() {
    PostcodeRegistry r = shared;
    if (r == null) {
      synchronized (PostcodeRegistry.class) {
        r = shared;
        if (r == null) {
          r = new PostcodeRegistry();
          shared = r;
        }
      }
    }
    return r;
  }

  /** A registry from a table in the Česká pošta format (already decoded). */
  public static PostcodeRegistry parse(Reader csv) {
    try {
      return new PostcodeRegistry(read(new BufferedReader(csv)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // --- lookups --------------------------------------------------------------------------------

  /** Number of distinct PSČ in the table. */
  public int size() {
    return byPostcode.size();
  }

  /** True if the table lists {@code postcode} (any spelling {@link #normalize} accepts). */
  public boolean isKnown(String postcode) {
    String psc = normalize(postcode);
    return psc != null && byPostcode.containsKey(psc);
  }

  /** The kraj codes ({@code kodkraj}) of a PSČ; empty if unknown. */
  public Set<Integer> krajCodes(String postcode) {
    Entry e = entry(postcode);
    return e == null ? Set.of() : e.kraje();
  }

  /** The okres names ({@code nazokresu}) of a PSČ in table order; empty if unknown. */
  public Set<String> okresy(String postcode) {
    Entry e = entry(postcode);
    return e == null ? Set.of() : e.okresy().keySet();
  }

  /**
   * True if a listing with this PSČ and okres label is in Moravskoslezský kraj (the rules in the
   * class comment).
   *
   * @param postcode the PSČ as shown ("739 61" or "73961"), may be null
   * @param okresLabel the okres label shown next to it ("Frýdek - Místek"), may be null
   */
  public boolean isMsk(String postcode, String okresLabel) {
    String psc = normalize(postcode);
    if (psc == null) {
      return okresLabel != null && Districts.isMsk(okresLabel);
    }
    if (PSEUDO_POSTCODES.contains(psc)) {
      return false;
    }
    Entry e = byPostcode.get(psc);
    if (e == null) {
      if (warned.add(psc)) {
        log.warn("geo postcode={} not in the Česká pošta table; using the prefix rule", psc);
      }
      return prefixRule(psc);
    }
    if (!e.kraje().contains(MSK_KRAJ_CODE)) {
      return false;
    }
    if (e.kraje().size() == 1) {
      return true;
    }
    String labelled = okresFromLabel(okresLabel).orElse(null);
    return labelled != null && Integer.valueOf(MSK_KRAJ_CODE).equals(e.okresy().get(labelled));
  }

  /**
   * The okres (Česká pošta name, as {@code Locality.district}) of a listing: the okres the label
   * names if the PSČ belongs to it (or the PSČ is unknown), else the PSČ's only okres; empty if
   * neither tells.
   */
  public Optional<String> okres(String postcode, String okresLabel) {
    String labelled = okresFromLabel(okresLabel).orElse(null);
    Entry e = entry(postcode);
    if (e == null) {
      return Optional.ofNullable(labelled);
    }
    if (labelled != null && e.okresy().containsKey(labelled)) {
      return Optional.of(labelled);
    }
    if (e.okresy().size() == 1) {
      return Optional.of(e.okresy().keySet().iterator().next());
    }
    return Optional.empty();
  }

  /** The municipality ({@code nazobce}) of a PSČ that covers exactly one; else empty. */
  public Optional<String> municipality(String postcode) {
    Entry e = entry(postcode);
    return e == null || e.obce().size() != 1
        ? Optional.empty()
        : Optional.of(e.obce().iterator().next());
  }

  // --- helpers --------------------------------------------------------------------------------

  /** "739 61", " 73961 " → "73961"; null unless exactly five digits remain. */
  public static String normalize(String postcode) {
    if (postcode == null) {
      return null;
    }
    String digits = NON_DIGIT.matcher(postcode).replaceAll("");
    return digits.length() == 5 ? digits : null;
  }

  /**
   * The okres a card label names, in Česká pošta spelling: "Frýdek - Místek" → "Frýdek-Místek",
   * "Brno venkov" → "Brno-venkov", "Ostrava" → "Ostrava-město", "Praha 9" → "Hlavní město Praha".
   * Empty for "Zahraničí", "Slovensko" and anything else that is no okres.
   */
  public static Optional<String> okresFromLabel(String label) {
    String s = TextNormalizer.normalizeToNull(label);
    if (s == null) {
      return Optional.empty();
    }
    Optional<String> direct = Districts.canonical(s);
    if (direct.isPresent() || !s.contains(" ")) {
      return direct;
    }
    // bazos also writes two-word okresy without the hyphen: "Brno venkov", "Praha východ"
    return Districts.canonical(s.replace(' ', '-'));
  }

  /** The prefix rule for PSČ the table does not know: 70000–74999 and 79200–79599. */
  static boolean prefixRule(String psc) {
    int n = Integer.parseInt(psc);
    return (n >= 70000 && n <= 74999) || (n >= 79200 && n <= 79599);
  }

  private Entry entry(String postcode) {
    String psc = normalize(postcode);
    return psc == null ? null : byPostcode.get(psc);
  }

  private static Map<String, Entry> readResource() {
    try (InputStream in = PostcodeRegistry.class.getClassLoader().getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException(RESOURCE + " is not on the classpath");
      }
      Map<String, Entry> table = read(new BufferedReader(new InputStreamReader(in, CP1250)));
      log.info("geo postcode table loaded: {} postcodes", table.size());
      return table;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Map<String, Entry> read(BufferedReader reader) throws IOException {
    String header = reader.readLine();
    List<String> columns = header == null ? List.of() : List.of(header.strip().split(";", -1));
    int psc = columns.indexOf("psc");
    int obec = columns.indexOf("nazobce");
    int okres = columns.indexOf("nazokresu");
    int kraj = columns.indexOf("kodkraj");
    if (psc < 0 || obec < 0 || okres < 0 || kraj < 0) {
      throw new IllegalStateException(RESOURCE + ": unexpected header " + header);
    }
    int needed = Math.max(Math.max(psc, obec), Math.max(okres, kraj));
    Map<String, Set<Integer>> kraje = new HashMap<>();
    Map<String, Map<String, Integer>> okresy = new HashMap<>();
    Map<String, Set<String>> obce = new HashMap<>();
    String line;
    while ((line = reader.readLine()) != null) {
      if (line.isBlank()) {
        continue;
      }
      String[] f = line.split(";", -1);
      if (f.length <= needed) {
        continue;
      }
      String code = normalize(f[psc]);
      String krajCode = f[kraj].strip();
      if (code == null || krajCode.isEmpty()) {
        continue;
      }
      int k = Integer.parseInt(krajCode);
      kraje.computeIfAbsent(code, c -> new LinkedHashSet<>()).add(k);
      String okresName = f[okres].strip();
      if (!okresName.isEmpty()) {
        okresy.computeIfAbsent(code, c -> new LinkedHashMap<>()).putIfAbsent(okresName, k);
      }
      String obecName = f[obec].strip();
      if (!obecName.isEmpty()) {
        obce.computeIfAbsent(code, c -> new LinkedHashSet<>()).add(obecName);
      }
    }
    Map<String, Entry> table = new HashMap<>();
    kraje.forEach((code, k) ->
        table.put(
            code,
            new Entry(
                Set.copyOf(k),
                unmodifiable(okresy.getOrDefault(code, Map.of())),
                unmodifiableSet(obce.getOrDefault(code, Set.of())))));
    return table;
  }

  private static <K, V> Map<K, V> unmodifiable(Map<K, V> m) {
    return Collections.unmodifiableMap(new LinkedHashMap<>(m));
  }

  private static <T> Set<T> unmodifiableSet(Set<T> s) {
    return Collections.unmodifiableSet(new LinkedHashSet<>(s));
  }
}
