package cz.propertytracker.web;

import cz.propertytracker.source.BuildingFeatures;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * The filters, sort and page of the properties page ({@code /}), parsed leniently from the query
 * string: an unknown or malformed value is dropped, never an error.
 *
 * @param scope {@code interest} ({@code v_interest_properties}, default) or {@code all} ({@code
 *     v_property})
 * @param type FLAT, HOUSE, LAND or null (any)
 * @param minPrice lowest best price, or null
 * @param maxPrice highest best price, or null (no limit); when the parameter is absent the interest
 *     profile's maximum is filled in by the controller
 * @param dispositions canonical dispositions (any of them); empty = any
 * @param place city or district text, compared without accents and case
 * @param topFloor {@code any}, {@code yes} (flats on the top floor) or {@code notno} (top floor or
 *     unknown); houses always pass
 * @param heating heating kinds (any of them); empty = any
 * @param insulation YES, NO, UNKNOWN or null (any)
 * @param reconstructed YES, NO, UNKNOWN or null (any)
 * @param energyClasses PENB classes A–G (any of them); empty = any
 * @param source a source code or null (any)
 * @param includeRemoved also properties whose status is not ACTIVE
 * @param sort {@code newest} (default), {@code ppm} (price per m², cheapest first) or {@code drop}
 *     (biggest price drop first)
 * @param page 1-based page number
 */
public record PropertyFilter(
    String scope,
    String type,
    Long minPrice,
    Long maxPrice,
    List<String> dispositions,
    String place,
    String topFloor,
    List<String> heating,
    String insulation,
    String reconstructed,
    List<String> energyClasses,
    String source,
    boolean includeRemoved,
    String sort,
    int page) {

  /** Rows per page. */
  public static final int PAGE_SIZE = 50;

  public static final String SCOPE_INTEREST = "interest";
  public static final String SCOPE_ALL = "all";
  public static final List<String> SORTS = List.of("newest", "ppm", "drop");
  public static final List<String> TOP_FLOOR = List.of("any", "yes", "notno");
  public static final List<String> ANSWERS = List.of("YES", "NO", "UNKNOWN");
  public static final List<String> ENERGY_CLASSES = List.of("A", "B", "C", "D", "E", "F", "G");
  public static final List<String> HEATING =
      Arrays.stream(BuildingFeatures.Heating.values()).map(Enum::name).toList();

  private static final Pattern DISPOSITION =
      Pattern.compile("^([1-9][0-9]?\\+(kk|[1-9][0-9]?)|atyp|garsoniera)$");
  private static final Pattern SOURCE = Pattern.compile("^[a-z][a-z0-9]{1,31}$");
  private static final int MAX_PLACE = 100;
  private static final int MAX_PAGE = 10_000;

  public PropertyFilter {
    dispositions = List.copyOf(dispositions);
    heating = List.copyOf(heating);
    energyClasses = List.copyOf(energyClasses);
  }

  /** The default view: interest scope, newest first, page 1, no other filter. */
  public static PropertyFilter defaults() {
    return parse(new LinkedMultiValueMap<>());
  }

  /** Parses the query string; {@code maxPrice} stays null here when absent (see the controller). */
  public static PropertyFilter parse(MultiValueMap<String, String> params) {
    return new PropertyFilter(
        SCOPE_ALL.equals(first(params, "scope")) ? SCOPE_ALL : SCOPE_INTEREST,
        oneOf(first(params, "type"), List.of("FLAT", "HOUSE", "LAND")),
        amount(first(params, "minPrice")),
        amount(first(params, "maxPrice")),
        all(params, "disposition", v -> DISPOSITION.matcher(v).matches()),
        place(first(params, "place")),
        orDefault(oneOf(first(params, "topFloor"), TOP_FLOOR), "any"),
        all(params, "heating", HEATING::contains),
        oneOf(first(params, "insulation"), ANSWERS),
        oneOf(first(params, "reconstructed"), ANSWERS),
        all(params, "energy", ENERGY_CLASSES::contains),
        sourceCode(first(params, "source")),
        "true".equals(first(params, "includeRemoved")),
        orDefault(oneOf(first(params, "sort"), SORTS), "newest"),
        page(first(params, "page")));
  }

  /** True if the query string names {@code maxPrice} at all (an empty value = no limit). */
  public static boolean hasMaxPrice(MultiValueMap<String, String> params) {
    return params.containsKey("maxPrice");
  }

  /** A copy with this maximum price. */
  public PropertyFilter withMaxPrice(Long max) {
    return new PropertyFilter(
        scope,
        type,
        minPrice,
        max,
        dispositions,
        place,
        topFloor,
        heating,
        insulation,
        reconstructed,
        energyClasses,
        source,
        includeRemoved,
        sort,
        page);
  }

  /** True for the {@code all} scope ({@code v_property}). */
  public boolean allProperties() {
    return SCOPE_ALL.equals(scope);
  }

  /**
   * The {@code place} text folded for comparison: lower case, without accents, so "frydek" matches
   * "Frýdek-Místek".
   */
  public String foldedPlace() {
    return place == null ? null : fold(place);
  }

  /** {@code s} in lower case without diacritics (NFD, marks removed). */
  public static String fold(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFD)
        .replaceAll("\\p{M}+", "")
        .toLowerCase(Locale.ROOT);
  }

  /**
   * The link to {@code page} of this filter, e.g. {@code /?scope=all&maxPrice=&page=2}. {@code
   * maxPrice} is always present (empty = no limit), so a cleared limit stays cleared.
   */
  public String link(int targetPage) {
    List<String[]> q = new ArrayList<>();
    q.add(new String[] {"scope", scope});
    if (type != null) {
      q.add(new String[] {"type", type});
    }
    if (minPrice != null) {
      q.add(new String[] {"minPrice", minPrice.toString()});
    }
    q.add(new String[] {"maxPrice", maxPrice == null ? "" : maxPrice.toString()});
    dispositions.forEach(d -> q.add(new String[] {"disposition", d}));
    if (place != null) {
      q.add(new String[] {"place", place});
    }
    if (!"any".equals(topFloor)) {
      q.add(new String[] {"topFloor", topFloor});
    }
    heating.forEach(h -> q.add(new String[] {"heating", h}));
    if (insulation != null) {
      q.add(new String[] {"insulation", insulation});
    }
    if (reconstructed != null) {
      q.add(new String[] {"reconstructed", reconstructed});
    }
    energyClasses.forEach(e -> q.add(new String[] {"energy", e}));
    if (source != null) {
      q.add(new String[] {"source", source});
    }
    if (includeRemoved) {
      q.add(new String[] {"includeRemoved", "true"});
    }
    q.add(new String[] {"sort", sort});
    if (targetPage > 1) {
      q.add(new String[] {"page", Integer.toString(targetPage)});
    }
    StringBuilder b = new StringBuilder("/");
    for (String[] kv : q) {
      b.append(b.length() == 1 ? '?' : '&')
          .append(kv[0])
          .append('=')
          .append(URLEncoder.encode(kv[1], StandardCharsets.UTF_8));
    }
    return b.toString();
  }

  // ---------------------------------------------------------------------------------------------

  private static String first(MultiValueMap<String, String> params, String name) {
    List<String> values = params.get(name);
    if (values == null) {
      return null;
    }
    for (String v : values) {
      if (v != null && !v.isBlank()) {
        return v.strip();
      }
    }
    return null;
  }

  private static List<String> all(
      MultiValueMap<String, String> params, String name, Predicate<String> valid) {
    List<String> values = params.get(name);
    if (values == null) {
      return List.of();
    }
    Set<String> out = new LinkedHashSet<>();
    for (String v : values) {
      if (v == null) {
        continue;
      }
      for (String part : v.split(",")) {
        String p = part.strip();
        if (!p.isEmpty() && valid.test(p)) {
          out.add(p);
        }
      }
    }
    return new ArrayList<>(out);
  }

  private static String oneOf(String value, List<String> allowed) {
    return value != null && allowed.contains(value) ? value : null;
  }

  private static String orDefault(String value, String fallback) {
    return value == null ? fallback : value;
  }

  /** A non-negative whole amount; spaces and "Kč" are tolerated ("6 510 000"). */
  private static Long amount(String value) {
    if (value == null) {
      return null;
    }
    String digits = value.replaceAll("[\\s\\u00a0]|Kč|kč|CZK", "");
    if (!digits.matches("[0-9]{1,13}")) {
      return null;
    }
    return Long.parseLong(digits);
  }

  private static String place(String value) {
    if (value == null) {
      return null;
    }
    String p = value.replaceAll("\\s+", " ").strip();
    if (p.isEmpty()) {
      return null;
    }
    return p.length() > MAX_PLACE ? p.substring(0, MAX_PLACE) : p;
  }

  private static String sourceCode(String value) {
    return value != null && SOURCE.matcher(value).matches() ? value : null;
  }

  private static int page(String value) {
    if (value == null || !value.matches("[0-9]{1,6}")) {
      return 1;
    }
    int p = Integer.parseInt(value);
    return Math.min(Math.max(p, 1), MAX_PAGE);
  }
}
