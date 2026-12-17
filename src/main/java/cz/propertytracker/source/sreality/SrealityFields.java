package cz.propertytracker.source.sreality;

import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.source.common.AgencyRefNormalizer;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.PriceParser;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Field parsing shared by the search items and the detail {@code result} of the sreality JSON API
 * (docs/PLAN.md §10.5). Both carry the same keys for the same values ({@code hash_id}, {@code
 * advert_name}, {@code category_*_cb}, {@code locality}, {@code price_czk}, the premise), so a
 * re-crawl after a detail never flips a stored value back and forth.
 */
final class SrealityFields {

  /** Public origin of every stored sreality URL, whatever base URL the adapter fetches from. */
  static final String PUBLIC_BASE = "https://www.sreality.cz";

  /** {@code locality.region_id} of Moravskoslezský kraj ({@code locality_region_id=12}). */
  static final int REGION_ID_MSK = 12;

  /** A {@code hash_id}: a positive integer, no leading zero. */
  static final Pattern HASH_ID = Pattern.compile("[1-9][0-9]{0,18}");

  /** Sources' dates are Europe/Prague dates; one becomes the instant of its local midnight. */
  static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  private static final String NUMBER = "(\\d{1,3}(?: \\d{3})+|\\d+)(?:[,.](\\d{1,2}))?";
  private static final Pattern LAND = Pattern.compile("pozemek " + NUMBER + " ?m(?:²|2)", FLAGS);
  private static final Pattern AREA =
      Pattern.compile("(?<![\\d+,.])" + NUMBER + " ?m(?:²|2)", FLAGS);

  /** "2. NP", "2.NP", "2. nadzemní podlaží", "ve 2. nadzemním podlaží", "2. nadzemního podlaží". */
  private static final Pattern FLOOR_NP =
      Pattern.compile(
          "(?<![\\d.])(\\d{1,2})\\s?\\.\\s?(?:NP\\b|nadzemn[íi]\\w*\\s+podla[žz][íi]\\w*)", FLAGS);

  private static final Pattern ENERGY_CLASS = Pattern.compile("^([A-G])\\b");

  private SrealityFields() {}

  // --- summary ----------------------------------------------------------------------------------

  /**
   * The summary of a search item or detail {@code result}.
   *
   * @param item the JSON object
   * @param fallbackType the type when {@code category_main_cb} is not a flat or house
   * @param fallbackUrl the URL when no web URL can be built from the item (may be null)
   * @param pseudonymize {@code CrawlContext.pseudonymize}, for the premise (agency) ID
   * @throws IllegalArgumentException if the item has no {@code hash_id} or breaks a contract rule
   */
  static ListingSummary summary(
      JsonNode item,
      PropertyType fallbackType,
      String fallbackUrl,
      UnaryOperator<String> pseudonymize) {
    String id = hashId(item);
    if (id == null) {
      throw new IllegalArgumentException("item without a hash_id");
    }
    PropertyType type = SrealityCategories.type(codeValue(item, "category_main_cb"));
    if (type == PropertyType.UNKNOWN && fallbackType != null) {
      type = fallbackType;
    }
    String url = webUrl(item, type, id);
    if (url == null) {
      url = fallbackUrl;
    }
    if (url == null) {
      throw new IllegalArgumentException("no URL for " + id);
    }
    String title = TextNormalizer.normalizeToNull(text(item, "advert_name"));
    JsonNode locality = item.get("locality");
    Integer subValue = codeValue(item, "category_sub_cb");
    String subName = codeName(item, "category_sub_cb");
    String agency = AgencyNames.companyOrNull(premiseName(item));
    Long premiseId = premiseId(item);

    ListingSummary.Builder b =
        ListingSummary.builder(id, url, type)
            .title(title)
            .usableAreaM2(usableArea(title, item))
            .locality(locality(locality))
            .location(location(locality))
            .price(price(item))
            .state(ListingState.ACTIVE)
            .agencyName(agency)
            .agencyRef(AgencyRefNormalizer.normalize(text(item, "advert_code")))
            .sellerKind(sellerKind(item, premiseId))
            .sellerGroupHash(premiseId == null ? null : pseudonymize.apply(premiseId.toString()))
            .sourceCreatedAt(date(text(item, "since")));
    if (type == PropertyType.FLAT) {
      b.disposition(SrealityCategories.disposition(subValue, subName));
    } else if (type == PropertyType.HOUSE) {
      b.subtype(SrealityCategories.subtype(subValue, subName));
      b.landAreaM2(landArea(title));
    }
    return b.build();
  }

  /** The {@code hash_id} as a string, or null if it is missing or not a positive integer. */
  static String hashId(JsonNode item) {
    JsonNode n = item == null ? null : item.get("hash_id");
    if (n == null || n.isNull()) {
      return null;
    }
    String s;
    if (n.isIntegralNumber()) {
      s = n.bigIntegerValue().toString();
    } else if (n.isString()) {
      s = n.stringValue().strip();
    } else {
      return null;
    }
    return HASH_ID.matcher(s).matches() ? s : null;
  }

  // --- URL --------------------------------------------------------------------------------------

  /**
   * The public web URL {@code /detail/prodej/{byt|dum}/{sub}/{city}-{citypart|city}-{street}/{id}}
   * (docs/PLAN.md §10.5), from the item's codebooks and {@code locality.*_seo_name}; null if it is
   * not a sale of a flat or house. A missing street leaves the trailing hyphen, as sreality does.
   */
  static String webUrl(JsonNode item, PropertyType type, String id) {
    String segment = SrealityCategories.webSegment(type);
    Integer saleType = codeValue(item, "category_type_cb");
    if (segment == null || (saleType != null && saleType != SrealityCategories.TYPE_SALE)) {
      return null;
    }
    String sub =
        SrealityCategories.slug(
            nullToEmpty(
                SrealityCategories.subName(
                    codeValue(item, "category_sub_cb"), codeName(item, "category_sub_cb"))));
    JsonNode loc = item.get("locality");
    String city = seo(loc, "city_seo_name");
    String part = seo(loc, "citypart_seo_name");
    String street = seo(loc, "street_seo_name");
    String place = city + "-" + (part.isEmpty() ? city : part) + "-" + street;
    if (place.replace("-", "").isEmpty()) {
      place = "x";
    }
    return PUBLIC_BASE
        + "/detail/prodej/"
        + segment
        + "/"
        + (sub.isEmpty() ? "x" : sub)
        + "/"
        + place
        + "/"
        + id;
  }

  private static String seo(JsonNode loc, String field) {
    String s = TextNormalizer.normalizeToNull(text(loc, field));
    return s == null ? "" : SrealityCategories.slug(s);
  }

  // --- areas and price --------------------------------------------------------------------------

  /**
   * The usable area: the first "N m²" of {@code advert_name} that is not the land ("Prodej bytu 3+1
   * 65 m²", "Prodej rodinného domu 275 m², pozemek 799 m²"); else the detail's {@code usable_area}.
   * Search items carry only the name, so the name comes first to give the same value on both.
   */
  static BigDecimal usableArea(String title, JsonNode item) {
    if (title != null) {
      Matcher m = AREA.matcher(LAND.matcher(title).replaceAll(" "));
      if (m.find()) {
        return positive(number(m.group(1), m.group(2)));
      }
    }
    return positive(decimal(item, "usable_area"));
  }

  /** The land area from "pozemek N m²" in {@code advert_name}; null if there is none. */
  static BigDecimal landArea(String title) {
    if (title == null) {
      return null;
    }
    Matcher m = LAND.matcher(title);
    return m.find() ? positive(number(m.group(1), m.group(2))) : null;
  }

  private static BigDecimal number(String digits, String decimals) {
    String whole = digits.replace(" ", "");
    return new BigDecimal(decimals == null ? whole : whole + "." + decimals);
  }

  private static BigDecimal positive(BigDecimal value) {
    return value == null || value.signum() <= 0 ? null : value;
  }

  /** {@code price_unit_cb} of a price for the whole property ("za nemovitost"). */
  static final int WHOLE_PROPERTY = 1;

  /**
   * The price: {@code price_czk} (else {@code price}) in whole CZK; 0 means "on request" (no number
   * shown), with the detail's {@code price_note} as note. Null if neither key is there. Only a
   * price for the whole property counts (FIX-B): with another {@code price_unit_cb} ("za m²", "za
   * měsíc") there is no price, and the note says what was shown ("65 000 Kč za m²").
   */
  static Price price(JsonNode item) {
    BigDecimal czk = decimal(item, "price_czk");
    if (czk == null) {
      czk = decimal(item, "price");
    }
    if (czk == null || czk.signum() < 0) {
      return null;
    }
    String note = TextNormalizer.normalizeToNull(text(item, "price_note"));
    Integer unit = codeValue(item, "price_unit_cb");
    if (unit != null && unit != WHOLE_PROPERTY && czk.signum() > 0) {
      String unitName = codeName(item, "price_unit_cb");
      note =
          String.format(
                      Locale.ROOT, "%,d Kč", czk.setScale(0, RoundingMode.HALF_UP).longValueExact())
                  .replace(',', ' ')
              + (unitName == null ? " (unit " + unit + ")" : " " + unitName)
              + (note == null ? "" : "; " + note);
      czk = BigDecimal.ZERO;
    }
    if (note != null && note.length() > PriceParser.MAX_NOTE_LENGTH) {
      note = note.substring(0, PriceParser.MAX_NOTE_LENGTH).strip();
    }
    if (czk.signum() == 0) {
      return Price.onRequest(note);
    }
    return new Price(czk.setScale(0, RoundingMode.HALF_UP).longValueExact(), false, note);
  }

  // --- locality ---------------------------------------------------------------------------------

  /**
   * The address as sreality shows it ("Ukázková, Ostrava - Modelová"; the city part only if it
   * differs from the city; no house numbers), the city, the okres (via {@link Districts}, from
   * {@code district} or its {@code _seo_name}), MSK for region 12 and the detail's {@code zip}.
   */
  static Locality locality(JsonNode loc) {
    if (loc == null || !loc.isObject()) {
      return null;
    }
    String city = TextNormalizer.normalizeToNull(text(loc, "city"));
    String part = TextNormalizer.normalizeToNull(text(loc, "citypart"));
    String street = TextNormalizer.normalizeToNull(text(loc, "street"));
    List<String> parts = new ArrayList<>();
    if (street != null) {
      parts.add(street);
    }
    if (city != null) {
      parts.add(part == null || part.equalsIgnoreCase(city) ? city : city + " - " + part);
    }
    String district =
        Districts.canonical(text(loc, "district"))
            .or(() -> Districts.canonical(text(loc, "district_seo_name")))
            .orElse(null);
    Integer regionId = integer(loc, "region_id");
    boolean msk =
        (regionId != null && regionId == REGION_ID_MSK)
            || (regionId == null && district != null && Districts.isMsk(district));
    String text = parts.isEmpty() ? null : String.join(", ", parts);
    if (text == null && city == null && district == null && !msk) {
      return null;
    }
    return new Locality(text, city, district, msk ? "MSK" : null, postcode(loc.get("zip")));
  }

  private static String postcode(JsonNode zip) {
    if (zip == null || zip.isNull()) {
      return null;
    }
    String digits = (zip.isNumber() ? zip.bigIntegerValue().toString() : zip.asString());
    digits = digits.replace(" ", "").strip();
    return digits.matches("\\d{5}") ? digits : null;
  }

  /** {@code locality.gps_lat}/{@code gps_lon} (accurate to the municipality); null if absent. */
  static GeoPoint location(JsonNode loc) {
    BigDecimal lat = decimal(loc, "gps_lat");
    BigDecimal lon = decimal(loc, "gps_lon");
    if (lat == null || lon == null || (lat.signum() == 0 && lon.signum() == 0)) {
      return null;
    }
    try {
      return new GeoPoint(lat.doubleValue(), lon.doubleValue());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  // --- premise (agency) -------------------------------------------------------------------------

  /** Search items: {@code premise_id}; detail: {@code premise.id}. Null if none. */
  static Long premiseId(JsonNode item) {
    Long id = longValue(item, "premise_id");
    if (id == null) {
      JsonNode premise = item.get("premise");
      id = premise == null ? null : longValue(premise, "id");
    }
    return id != null && id > 0 ? id : null;
  }

  /** The premise's name; only the detail has one (search items carry seo names only). */
  static String premiseName(JsonNode item) {
    JsonNode premise = item.get("premise");
    return premise == null ? null : TextNormalizer.normalizeToNull(text(premise, "name"));
  }

  /**
   * AGENCY with a premise; PRIVATE when the item says there is none ({@code "premise_id": null} on
   * a search item, {@code "premise": null} on a detail); otherwise unknown.
   */
  private static SellerKind sellerKind(JsonNode item, Long premiseId) {
    if (premiseId != null) {
      return SellerKind.AGENCY;
    }
    JsonNode listed = item.get("premise_id");
    JsonNode premise = item.get("premise");
    boolean none =
        (listed != null && listed.isNull())
            || (item.has("premise") && (premise == null || premise.isNull()));
    return none ? SellerKind.PRIVATE : null;
  }

  /**
   * The IČ of {@code premise.company.company_ic}, 8 digits: the API sends a JSON integer, so a
   * leading zero is lost ({@code 1234567} is IČ {@code 01234567}). Null if absent or not 1–8
   * digits.
   */
  static String ico(JsonNode company) {
    JsonNode n = company == null ? null : company.get("company_ic");
    if (n == null || n.isNull()) {
      return null;
    }
    String digits = n.isIntegralNumber() ? n.bigIntegerValue().toString() : n.asString().strip();
    if (!digits.matches("\\d{1,8}") || digits.chars().allMatch(c -> c == '0')) {
      return null;
    }
    return "0".repeat(8 - digits.length()) + digits;
  }

  // --- floors -----------------------------------------------------------------------------------

  /**
   * The flat's floor as NP (ground floor = 1), only where it is unambiguous.
   *
   * <p>sreality's {@code floor_number} has no settled convention: the fixture listing has {@code 0}
   * with "v přízemí" (ground floor counted as 0, like "patro"), a probe sample had {@code 2} with
   * "ve 2. nadzemním podlaží" (counted in NP). So:
   *
   * <ul>
   *   <li>{@code 0} is the ground floor under either reading (there is no 0. NP): 1.
   *   <li>{@code N >= 1} is N. NP or N. patro = (N+1). NP. The description decides: its "K. NP" /
   *       "K. nadzemní podlaží" mentions that equal N or N+1 must all name the same K, which is
   *       returned. Otherwise (no mention, a mention of neither reading, or both) null.
   *   <li>Negative or missing: null.
   * </ul>
   */
  static Integer floorNp(Integer floorNumber, String description) {
    if (floorNumber == null || floorNumber < 0) {
      return null;
    }
    if (floorNumber == 0) {
      return 1;
    }
    if (description == null) {
      return null;
    }
    Set<Integer> agreeing = new LinkedHashSet<>();
    Matcher m = FLOOR_NP.matcher(TextNormalizer.normalize(description));
    while (m.find()) {
      int np = Integer.parseInt(m.group(1));
      if (np == floorNumber || np == floorNumber + 1) {
        agreeing.add(np);
      }
    }
    return agreeing.size() == 1 ? agreeing.iterator().next() : null;
  }

  /**
   * The building's above-ground floors: {@code floors} when positive and no underground floor is
   * stated. With {@code underground_floors > 0} it is unknown whether {@code floors} counts them
   * (sreality shows "z celkem N včetně K podzemních"), so null rather than a wrong top floor.
   */
  static Integer floorsTotal(Integer floors, Integer underground) {
    if (floors == null || floors <= 0) {
      return null;
    }
    return underground == null || underground == 0 ? floors : null;
  }

  /** The energy class letter of {@code energy_efficiency_rating_cb} ("B - Velmi úsporná" → B). */
  static String energyClass(String ratingName) {
    String s = TextNormalizer.normalizeToNull(ratingName);
    if (s == null) {
      return null;
    }
    Matcher m = ENERGY_CLASS.matcher(s.toUpperCase(Locale.ROOT));
    return m.find() ? m.group(1) : null;
  }

  // --- dates ------------------------------------------------------------------------------------

  /** A source date "2026-06-17" as the instant of its Europe/Prague midnight; null if invalid. */
  static Instant date(String value) {
    LocalDate d = localDate(value);
    return d == null ? null : d.atStartOfDay(PRAGUE).toInstant();
  }

  /** A source date "2026-06-17" (a longer timestamp keeps its date part); null if invalid. */
  static LocalDate localDate(String value) {
    String s = TextNormalizer.normalizeToNull(value);
    if (s == null || s.length() < 10) {
      return null;
    }
    try {
      return LocalDate.parse(s.substring(0, 10));
    } catch (DateTimeException e) {
      return null;
    }
  }

  // --- JSON helpers -----------------------------------------------------------------------------

  /** A string value (numbers as their text); null if absent, null or a container. */
  static String text(JsonNode obj, String field) {
    JsonNode n = obj == null ? null : obj.get(field);
    if (n == null || n.isNull() || n.isContainer()) {
      return null;
    }
    return n.asString();
  }

  /** An integer value (also a whole float or a digit string); null otherwise. */
  static Integer integer(JsonNode obj, String field) {
    Long v = longValue(obj, field);
    return v == null || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE ? null : v.intValue();
  }

  static Long longValue(JsonNode obj, String field) {
    BigDecimal d = decimal(obj, field);
    if (d == null) {
      return null;
    }
    try {
      return d.stripTrailingZeros().longValueExact();
    } catch (ArithmeticException e) {
      return null;
    }
  }

  /** A number (or a numeric string); null otherwise. */
  static BigDecimal decimal(JsonNode obj, String field) {
    JsonNode n = obj == null ? null : obj.get(field);
    if (n == null || n.isNull()) {
      return null;
    }
    if (n.isNumber()) {
      return n.decimalValue();
    }
    if (n.isString()) {
      String s = TextNormalizer.normalizeToNull(n.stringValue());
      try {
        return s == null ? null : new BigDecimal(s.replace(',', '.'));
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return null;
  }

  /** {@code obj.field.value} of a codebook object {@code {"name": …, "value": …}}. */
  static Integer codeValue(JsonNode obj, String field) {
    JsonNode cb = obj == null ? null : obj.get(field);
    return cb == null || !cb.isObject() ? null : integer(cb, "value");
  }

  /** {@code obj.field.name} of a codebook object. */
  static String codeName(JsonNode obj, String field) {
    JsonNode cb = obj == null ? null : obj.get(field);
    return cb == null || !cb.isObject() ? null : TextNormalizer.normalizeToNull(text(cb, "name"));
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }
}
