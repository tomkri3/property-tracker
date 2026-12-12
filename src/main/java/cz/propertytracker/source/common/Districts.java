package cz.propertytracker.source.common;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Canonical district (okres) names in Česká pošta spelling, from {@link OkresTable}. Accepts the
 * variants the sites show: "Frýdek - Místek", "okres Frýdek-Místek", "Okres Ostrava - město",
 * "frydek-mistek", "Ostrava" (→ "Ostrava-město"), "Praha 4" (→ "Hlavní město Praha"). Matching
 * ignores case, diacritics and spaces around hyphens.
 */
public final class Districts {

  private static final Pattern PREFIX =
      Pattern.compile("^(?:okres|okr\\.)\\s*", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Pattern HYPHEN = Pattern.compile("\\s*[-‐‑‒–—]\\s*");
  private static final Pattern MARKS = Pattern.compile("\\p{M}+");
  private static final Pattern PRAGUE = Pattern.compile("^(?:hlavni mesto )?praha(?: \\d{1,2})?$");
  private static final String PRAGUE_OKRES = "Hlavní město Praha";

  private static volatile Map<String, String> byKey;

  private Districts() {}

  /** The Česká pošta okres name for {@code raw}; empty if it names no okres. */
  public static Optional<String> canonical(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return Optional.empty();
    }
    s = PREFIX.matcher(s).replaceFirst("");
    String key = key(s);
    if (key.isEmpty()) {
      return Optional.empty();
    }
    Map<String, String> names = names();
    String name = names.get(key);
    if (name == null) {
      name = names.get(key + "-mesto");
    }
    if (name == null && PRAGUE.matcher(key).matches()) {
      name = PRAGUE_OKRES;
    }
    return Optional.ofNullable(name);
  }

  /** True if {@code district} is an okres of Moravskoslezský kraj (canonical or a variant). */
  public static boolean isMsk(String district) {
    return canonical(district)
        .flatMap(name -> OkresTable.get().byName(name))
        .map(o -> o.krajCode() == OkresTable.MSK_KRAJ_CODE)
        .orElse(false);
  }

  private static Map<String, String> names() {
    Map<String, String> m = byKey;
    if (m == null) {
      Map<String, String> built = new HashMap<>();
      for (OkresTable.Okres o : OkresTable.get().all()) {
        built.put(key(o.name()), o.name());
      }
      m = Map.copyOf(built);
      byKey = m;
    }
    return m;
  }

  /** Lower case, no diacritics, single spaces, no spaces around hyphens. */
  static String key(String name) {
    String s = Normalizer.normalize(name, Normalizer.Form.NFD);
    s = MARKS.matcher(s).replaceAll("");
    s = HYPHEN.matcher(s).replaceAll("-");
    return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
  }
}
