package cz.propertytracker.source.remax;

import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.common.AgencyRefNormalizer;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.PriceParser;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Field parsing shared by the RE/MAX list cards and detail pages, so that both give the same values
 * for the same listing (a re-crawl after a detail must not flip a value back and forth).
 */
final class RemaxFields {

  /** Public origin of every stored RE/MAX URL, whatever base URL the adapter fetches from. */
  static final String PUBLIC_BASE = "https://www.remax-czech.cz";

  /** {@code /reality/detail/<numeric id>[/<slug>][/]}. */
  static final Pattern DETAIL_PATH =
      Pattern.compile("/reality/detail/(\\d{1,12})(?:/([^/?#]*))?/?");

  /** The RE/MAX agency reference ("číslo zakázky") after normalisation, e.g. "923-NP00023". */
  static final Pattern AGENCY_REF = Pattern.compile("^\\d{3}-NP?\\d{5}$");

  /** "Prodáno": the sold badge and the price text of a sold listing. */
  static final String SOLD_TEXT = "Prodáno";

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  private static final String NUMBER = "(\\d{1,3}(?: \\d{3})+|\\d+)(?:[,.](\\d{1,2}))?";
  private static final Pattern AREA =
      Pattern.compile("(?<![\\d+,.])" + NUMBER + " ?m(?:²|2)(?!\\w)", FLAGS);
  private static final Pattern REF_IN_TEXT = Pattern.compile("\\(\\s*(ID\\s*:?\\s*[^)]+?)\\s*\\)");
  private static final Pattern FIRST_INT = Pattern.compile("(?<![\\d-])(-?\\d{1,3})(?!\\d)");
  private static final Pattern KRAJ = Pattern.compile("\\bkraj$", FLAGS);
  private static final Pattern OKRES = Pattern.compile("^okres\\s+", FLAGS);
  private static final Pattern NOT_A_PRICE = Pattern.compile("prodáno|rezerv", FLAGS);
  private static final Pattern CURRENCY = Pattern.compile("Kč|CZK", FLAGS);

  /**
   * One DMS coordinate: degrees, optional minutes and seconds (decimals allowed in each), then the
   * hemisphere letter ({@code 49°59'34.80"N}).
   */
  private static final Pattern DMS =
      Pattern.compile(
          "(\\d{1,3}(?:[.,]\\d+)?)\\s*°\\s*"
              + "(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*['′’]\\s*)?"
              + "(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*(?:\"|″|”|'')\\s*)?"
              + "([NSEW])");

  private static final Pattern DECIMAL_PAIR =
      Pattern.compile("^\\s*(-?\\d{1,3}\\.\\d+)\\s*[,;]\\s*(-?\\d{1,3}\\.\\d+)\\s*$");

  /** Slug words of a flat or a house ("prodej-bytu-4-1-…", "prodej-domu-105-m2-ostrava"). */
  private static final Set<String> FLAT_WORDS = Set.of("byt", "bytu", "byty");

  private static final Set<String> LAND_WORDS = Set.of("pozemek", "pozemku", "pozemky", "parcela");

  private static final Set<String> HOUSE_WORDS =
      Set.of("dum", "domu", "domy", "vila", "vily", "rodinneho", "chata", "chaty", "chalupa");

  private RemaxFields() {}

  // --- IDs and URLs -----------------------------------------------------------------------------

  /** The numeric listing ID in a detail URL or path; null if there is none. */
  static String idFromDetailPath(String path) {
    if (path == null) {
      return null;
    }
    Matcher m = DETAIL_PATH.matcher(path);
    return m.find() ? m.group(1) : null;
  }

  /** The public URL ({@link #PUBLIC_BASE}) for the path of {@code uri}, without query. */
  static String publicUrl(URI uri) {
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    return PUBLIC_BASE + path;
  }

  /**
   * The type a detail slug names ({@code prodej-bytu-…} → FLAT, {@code prodej-domu-…} → HOUSE,
   * {@code prodej-pozemku-…} → LAND).
   */
  static PropertyType typeFromSlug(String slug) {
    if (slug == null || slug.isBlank()) {
      return PropertyType.UNKNOWN;
    }
    List<String> words = List.of(slug.toLowerCase(Locale.ROOT).split("-"));
    // "prodej-<estate>-…": the word after "prodej" decides ("prodej-pozemku-pro-rodinny-dum" is
    // land)
    int sale = words.indexOf("prodej");
    if (sale >= 0 && sale + 1 < words.size()) {
      String estate = words.get(sale + 1);
      if (FLAT_WORDS.contains(estate)) {
        return PropertyType.FLAT;
      }
      if (HOUSE_WORDS.contains(estate)) {
        return PropertyType.HOUSE;
      }
      if (LAND_WORDS.contains(estate)) {
        return PropertyType.LAND;
      }
    }
    if (words.stream().anyMatch(FLAT_WORDS::contains)) {
      return PropertyType.FLAT;
    }
    if (words.stream().anyMatch(HOUSE_WORDS::contains)) {
      return PropertyType.HOUSE;
    }
    if (words.stream().anyMatch(LAND_WORDS::contains)) {
      return PropertyType.LAND;
    }
    return PropertyType.UNKNOWN;
  }

  // --- titles -----------------------------------------------------------------------------------

  /** The municipality: the part of a title after its last comma ("…81 m², Bruntál" → Bruntál). */
  static String city(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    if (s == null || s.lastIndexOf(',') < 0) {
      return null;
    }
    return TextNormalizer.normalizeToNull(s.substring(s.lastIndexOf(',') + 1));
  }

  /** The usable area from a title: the first "N m²" ("Prodej domu 105 m², Ostrava" → 105). */
  static BigDecimal usableArea(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    if (s == null) {
      return null;
    }
    Matcher m = AREA.matcher(s);
    return m.find() ? positive(number(m.group(1), m.group(2))) : null;
  }

  /** An area value from the parameter table ("81 m²", "1 250 m²", "67,16 m²"); null if none. */
  static BigDecimal area(String value) {
    return usableArea(value);
  }

  private static BigDecimal positive(BigDecimal value) {
    return value == null || value.signum() <= 0 ? null : value;
  }

  private static BigDecimal number(String digits, String decimals) {
    String whole = digits.replace(" ", "");
    return new BigDecimal(decimals == null ? whole : whole + "." + decimals);
  }

  /** The first whole number of a value ("4", "8 podlaží", "-1"); null if there is none. */
  static Integer integer(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    Matcher m = FIRST_INT.matcher(s);
    return m.find() ? Integer.parseInt(m.group(1)) : null;
  }

  // --- agency reference -------------------------------------------------------------------------

  /**
   * The agency reference in a text such as "Prodej bytu … (ID 923-NP00023)" or "ID 923-NP00023",
   * normalised by {@link AgencyRefNormalizer} (leading zeros kept); null if there is none.
   */
  static String agencyRef(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    Matcher m = REF_IN_TEXT.matcher(s);
    String ref = AgencyRefNormalizer.normalize(m.find() ? m.group(1) : s);
    return ref == null || ref.contains(" ") ? null : ref;
  }

  // --- prices -----------------------------------------------------------------------------------

  /**
   * A shown price: digits when the text names the currency ("3 810 000 Kč (za nemovitost)"),
   * otherwise a price on request with the text as note ("Cena na vyžádání v kanceláři"); null for
   * no text and for a status shown instead of a price ("Prodáno": not observed).
   */
  static Price price(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null || NOT_A_PRICE.matcher(s).find()) {
      return null;
    }
    if (CURRENCY.matcher(s).find()) {
      OptionalLong czk = PriceParser.amount(s);
      if (czk.isPresent()) {
        return Price.of(czk.getAsLong());
      }
    }
    return Price.onRequest(note(s));
  }

  static String note(String s) {
    return s.length() <= PriceParser.MAX_NOTE_LENGTH
        ? s
        : s.substring(0, PriceParser.MAX_NOTE_LENGTH).strip();
  }

  // --- locality ---------------------------------------------------------------------------------

  /**
   * The okres of a card's {@code data-display-address}: "Zkušební 1 / 1, Ostrava-město, Pustkovec,
   * Moravskoslezský kraj" (street, okres, part, kraj), "Testovací, Bruntál, Moravskoslezský kraj"
   * or "Frýdek-Místek, Moravskoslezský kraj" (no street). The okres follows the street, so the
   * second part is tried first, then the first, then the rest.
   */
  static String districtFromDisplayAddress(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    List<String> parts = new ArrayList<>();
    for (String part : s.split(",")) {
      String p = TextNormalizer.normalizeToNull(part);
      if (p != null) {
        parts.add(p);
      }
    }
    if (!parts.isEmpty() && KRAJ.matcher(parts.getLast()).find()) {
      parts.removeLast();
    }
    List<String> order = new ArrayList<>();
    if (parts.size() > 1) {
      order.add(parts.get(1));
    }
    if (!parts.isEmpty()) {
      order.add(parts.get(0));
    }
    if (parts.size() > 2) {
      order.addAll(parts.subList(2, parts.size()));
    }
    for (String candidate : order) {
      String district = Districts.canonical(candidate).orElse(null);
      if (district != null) {
        return district;
      }
    }
    return null;
  }

  /** The okres of a detail's map address "Vzorová, Podlesí, Havířov, okres Karviná"; else null. */
  static String districtFromOkresPart(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    for (String part : s.split(",")) {
      String p = TextNormalizer.normalizeToNull(part);
      if (p != null && OKRES.matcher(p).find()) {
        return Districts.canonical(p).orElse(null);
      }
    }
    return null;
  }

  // --- GPS --------------------------------------------------------------------------------------

  /**
   * A {@code data-gps} value in degrees, minutes and seconds ({@code 49°59'34.80"N,17°27'46.80"E})
   * as decimal degrees (d + m/60 + s/3600; S and W negative). A plain decimal pair is accepted too.
   * Null if it cannot be read or is not a valid point.
   */
  static GeoPoint gps(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    Double lat = null;
    Double lon = null;
    Matcher m = DMS.matcher(s);
    while (m.find()) {
      double value =
          decimal(m.group(1)) + decimal(m.group(2)) / 60.0 + decimal(m.group(3)) / 3600.0;
      switch (m.group(4)) {
        case "N" -> lat = lat == null ? value : lat;
        case "S" -> lat = lat == null ? -value : lat;
        case "E" -> lon = lon == null ? value : lon;
        default -> lon = lon == null ? -value : lon;
      }
    }
    if (lat == null || lon == null) {
      Matcher pair = DECIMAL_PAIR.matcher(s);
      if (!pair.matches()) {
        return null;
      }
      lat = Double.parseDouble(pair.group(1));
      lon = Double.parseDouble(pair.group(2));
    }
    try {
      return new GeoPoint(lat, lon);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static double decimal(String s) {
    return s == null ? 0.0 : Double.parseDouble(s.replace(',', '.'));
  }
}
