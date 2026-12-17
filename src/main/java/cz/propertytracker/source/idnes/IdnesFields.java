package cz.propertytracker.source.idnes;

import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.PriceParser;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Field parsing shared by the idnes list cards and detail pages, so that both give the same values
 * for the same listing (a re-crawl after a detail must not flip a value back and forth).
 */
final class IdnesFields {

  /** Public origin of every stored idnes URL, whatever base URL the adapter fetches from. */
  static final String PUBLIC_BASE = "https://reality.idnes.cz";

  /** The listing ID: a MongoDB ObjectId, 24 lower-case hex digits. */
  static final Pattern ID = Pattern.compile("[0-9a-f]{24}");

  /** {@code /detail/<offer>/<type>/<slug>/<id>/}; the type segment is optional here. */
  static final Pattern DETAIL_PATH =
      Pattern.compile("/detail/((?:[^/?#]+/)*?)([0-9a-fA-F]{24})/?", Pattern.CASE_INSENSITIVE);

  /** Plot area of a land title: "prodej stavebního pozemku 1 081 m²". */
  static BigDecimal plotArea(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    if (s == null) {
      return null;
    }
    Matcher m = AREA.matcher(s);
    return m.find() ? land(number(m.group(1), m.group(2))) : null;
  }

  /** "Chata nebo chalupa", the idnes sub-type behind "chaty/chalupy" titles. */
  static final String SUBTYPE_CHATA = "Chata nebo chalupa";

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  private static final String NUMBER = "(\\d{1,3}(?: \\d{3})+|\\d+)(?:[,.](\\d{1,2}))?";
  private static final Pattern LAND = Pattern.compile("s pozemkem " + NUMBER + " ?m(?:²|2)", FLAGS);
  private static final Pattern AREA =
      Pattern.compile("(?<![\\d+,.])" + NUMBER + " ?m(?:²|2)", FLAGS);
  private static final Pattern CHATA = Pattern.compile("\\bchat[ayu]\\b|chalup", FLAGS);
  private static final Pattern OKRES = Pattern.compile("^okres\\s+", FLAGS);
  private static final Pattern CITY_PART = Pattern.compile("\\s+[-–]\\s+");

  /** "2.-3. patro", "4. – 5. NP": a maisonette over two floors. */
  private static final Pattern FLOOR_RANGE =
      Pattern.compile("(\\d{1,3})\\s*\\.?\\s*[-–]\\s*(\\d{1,3})\\s*\\.?\\s*(NP\\b|patr)", FLAGS);

  private static final Pattern FLOOR_NP = Pattern.compile("(-?\\d{1,3})\\s*\\.?\\s*NP\\b", FLAGS);
  private static final Pattern FLOOR_PP = Pattern.compile("(\\d{1,2})\\s*\\.?\\s*PP\\b", FLAGS);
  private static final Pattern FLOOR_PATRO = Pattern.compile("(-?\\d{1,3})\\s*\\.\\s*patr", FLAGS);
  private static final Pattern FIRST_INT = Pattern.compile("(?<!\\d)(\\d{1,3})(?!\\d)");

  private IdnesFields() {}

  // --- IDs and URLs ---------------------------------------------------------------------------

  /** The creation time encoded in an ObjectId: its first 8 hex digits are epoch seconds. */
  static Instant createdAt(String id) {
    return Instant.ofEpochSecond(Long.parseLong(id.substring(0, 8), 16));
  }

  /** The listing ID in a detail URL or path, lower case; null if there is none. */
  static String idFromDetailPath(String path) {
    if (path == null) {
      return null;
    }
    Matcher m = DETAIL_PATH.matcher(path);
    return m.find() ? m.group(2).toLowerCase(Locale.ROOT) : null;
  }

  /**
   * The offer segment of a detail path, the one right after {@code /detail/} ({@code prodej},
   * {@code pronajem}), or null (FIX-D: only this segment tells a rental, not a locality slug).
   */
  static String offerSegment(String path) {
    if (path == null || !path.startsWith("/detail/")) {
      return null;
    }
    String rest = path.substring("/detail/".length());
    int slash = rest.indexOf('/');
    return slash < 0 ? null : rest.substring(0, slash);
  }

  /** The public URL ({@link #PUBLIC_BASE}) for the path of {@code uri}, without query. */
  static String publicUrl(URI uri) {
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    return PUBLIC_BASE + path;
  }

  // --- titles -----------------------------------------------------------------------------------

  /** "prodej bytu 2+1 52 m²" (the card shows the first word through CSS) → "Prodej bytu …". */
  static String title(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
  }

  /** Usable area from a title: the first "N m²" that is not the land area. */
  static BigDecimal usableArea(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    if (s == null) {
      return null;
    }
    s = LAND.matcher(s).replaceAll(" ");
    Matcher m = AREA.matcher(s);
    return m.find() ? positive(number(m.group(1), m.group(2))) : null;
  }

  /** Land area from "s pozemkem N m²"; 1 m² is the CANABA placeholder and means unknown. */
  static BigDecimal landArea(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    if (s == null) {
      return null;
    }
    Matcher m = LAND.matcher(s);
    return m.find() ? land(number(m.group(1), m.group(2))) : null;
  }

  /** A land area, or null for the 1 m² placeholder (and anything not above 1). */
  static BigDecimal land(BigDecimal value) {
    return value == null || value.compareTo(BigDecimal.ONE) <= 0 ? null : value;
  }

  /** A positive area, else null. */
  static BigDecimal positive(BigDecimal value) {
    return value == null || value.signum() <= 0 ? null : value;
  }

  /** True if a house title is a "chata/chalupa". */
  static boolean isChata(String title) {
    String s = TextNormalizer.normalizeToNull(title);
    return s != null && CHATA.matcher(s).find();
  }

  private static BigDecimal number(String digits, String decimals) {
    String whole = digits.replace(" ", "");
    return new BigDecimal(decimals == null ? whole : whole + "." + decimals);
  }

  // --- prices -----------------------------------------------------------------------------------

  /**
   * A shown price: digits only when the text contains "Kč", otherwise a price on request with the
   * text as note ("Cena na vyžádání"); null for no text (not observed).
   */
  static Price price(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    if (s.contains("Kč")) {
      OptionalLong czk = PriceParser.amount(s);
      if (czk.isPresent()) {
        return Price.of(czk.getAsLong());
      }
    }
    return Price.onRequest(note(s));
  }

  /** The digits of a price text ("9 309 000 Kč" → 9309000); null without digits. */
  static Long amount(String raw) {
    OptionalLong czk = PriceParser.amount(TextNormalizer.normalizeToNull(raw));
    return czk.isPresent() ? czk.getAsLong() : null;
  }

  static String note(String s) {
    return s.length() <= PriceParser.MAX_NOTE_LENGTH
        ? s
        : s.substring(0, PriceParser.MAX_NOTE_LENGTH).strip();
  }

  // --- locality ---------------------------------------------------------------------------------

  /**
   * Parses the shown address, e.g. "Zkušební 24, Orlová - Lutyně, okres Karviná" (city Orlová,
   * district Karviná) or "Smyšlená 54, Ostrava - Zábřeh" (city Ostrava; idnes leaves out the okres
   * when the city names it, so the city gives the district Ostrava-město).
   *
   * @param region the region code to set, or null
   */
  static Locality locality(String raw, String region) {
    String text = TextNormalizer.normalizeToNull(raw);
    if (text == null) {
      return region == null ? null : new Locality(null, null, null, region, null);
    }
    List<String> parts = new ArrayList<>(List.of(text.split("\\s*,\\s*")));
    String district = null;
    String last = parts.getLast();
    if (OKRES.matcher(last).find()) {
      district = Districts.canonical(last).orElse(null);
      parts.removeLast();
    }
    String city = null;
    if (!parts.isEmpty()) {
      city = CITY_PART.split(parts.getLast(), 2)[0].strip();
    }
    if (district == null && city != null) {
      district = Districts.canonical(city).orElse(null);
    }
    return new Locality(text, city, district, region, null);
  }

  // --- floors -----------------------------------------------------------------------------------

  /**
   * The floor as NP (ground floor = 1): "4. patro (5. NP)" → 5 (the NP number wins), "2. patro" →
   * 3, "přízemí" → 1, "1. PP" → 0; null if not understood. A range is a maisonette and gives its
   * upper floor: "2.-3. patro" → 4, "4.-5. NP" → 5 (FIX-B: they were read as -2 and -5). Never
   * negative: "2. PP" gives null.
   */
  static Integer floorNp(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    Integer np = floorNpOrNegative(s);
    return np == null || np < 0 ? null : np;
  }

  private static Integer floorNpOrNegative(String s) {
    Matcher range = FLOOR_RANGE.matcher(s);
    if (range.find()) {
      int upper = Integer.parseInt(range.group(2));
      return range.group(3).toUpperCase(Locale.ROOT).equals("NP") ? upper : upper + 1;
    }
    Matcher np = FLOOR_NP.matcher(s);
    if (np.find()) {
      return Integer.parseInt(np.group(1));
    }
    Matcher pp = FLOOR_PP.matcher(s);
    if (pp.find()) {
      return 1 - Integer.parseInt(pp.group(1));
    }
    String lower = s.toLowerCase(Locale.ROOT);
    if (lower.contains("přízemí")) {
      return 1;
    }
    Matcher patro = FLOOR_PATRO.matcher(s);
    if (patro.find()) {
      return Integer.parseInt(patro.group(1)) + 1;
    }
    if (lower.contains("suterén")) {
      return 0;
    }
    return null;
  }

  /** The first whole number of a value such as "6 podlaží"; null if there is none. */
  static Integer count(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    Matcher m = FIRST_INT.matcher(s);
    return m.find() ? Integer.parseInt(m.group(1)) : null;
  }
}
