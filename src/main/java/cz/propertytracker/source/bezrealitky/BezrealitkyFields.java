package cz.propertytracker.source.bezrealitky;

import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.bool;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.byPrefix;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.decimal;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.text;

import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Field mapping shared by the bezrealitky list cards and detail pages: both read the same cached
 * {@code Advert} fields, so a re-crawl after a detail gives the same values.
 */
final class BezrealitkyFields {

  /** Public origin of every stored bezrealitky URL, whatever base URL the adapter fetches from. */
  static final String PUBLIC_BASE = "https://www.bezrealitky.cz";

  /** Detail pages: {@code /nemovitosti-byty-domy/<uri>}, where uri = {@code <id>-<slug>}. */
  static final String DETAIL_PREFIX = "/nemovitosti-byty-domy/";

  /** The advert ID: a positive decimal number. */
  static final Pattern ID = Pattern.compile("[1-9][0-9]{0,11}");

  /** {@code /nemovitosti-byty-domy/<id>[-<slug>][/]}. */
  static final Pattern DETAIL_PATH =
      Pattern.compile("/nemovitosti-byty-domy/([1-9][0-9]{0,11})(?:-([A-Za-z0-9-]+))?/?");

  /** An advert {@code uri} that can be put in a URL as is: the ID, optionally a slug. */
  private static final Pattern URI_SLUG = Pattern.compile("([1-9][0-9]{0,11})(?:-[a-z0-9-]+)?");

  /**
   * Import types ({@code Advert.type}) that are not bezrealitky's own listings (docs/PLAN.md
   * §10.2): they are scanned but never emitted.
   */
  static final Set<String> EXCLUDED_IMPORT_TYPES = Set.of("OHNEMAKLER", "INVESTUJ_DO_POLE");

  /** The Czech address field; its arguments differ between lists and details. */
  static final String ADDRESS_PREFIX = "address({\"locale\":\"CS\"";

  private static final Pattern MSK =
      Pattern.compile("moravskoslezsk", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Pattern KRAJ =
      Pattern.compile("\\bkraj$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Pattern CITY_PART = Pattern.compile("\\s+[-–]\\s+");

  /** Highest floor number taken as plausible. */
  private static final int MAX_FLOOR = 100;

  private BezrealitkyFields() {}

  // --- IDs and URLs ---------------------------------------------------------------------------

  /**
   * The public detail URL of an advert: {@code /nemovitosti-byty-domy/<uri>} when its {@code uri}
   * is the ID plus a plain slug, else the bare-ID URL (the site answers it with a 308 to the slug
   * URL).
   */
  static String publicUrl(String id, String uri) {
    if (uri != null) {
      Matcher m = URI_SLUG.matcher(uri);
      if (m.matches() && m.group(1).equals(id)) {
        return PUBLIC_BASE + DETAIL_PREFIX + uri;
      }
    }
    return PUBLIC_BASE + DETAIL_PREFIX + id;
  }

  // --- the summary ------------------------------------------------------------------------------

  /**
   * The summary fields every cached {@code Advert} carries, list and detail alike. The locality is
   * the one the address gives; a detail page refines it.
   *
   * @param advert the cached {@code Advert} object
   * @param type the property type (the partition's on a list, the advert's on a detail)
   * @param region the region code to set (the partition's on a list), or null
   * @throws IllegalArgumentException if the advert has no usable ID
   */
  static ListingSummary.Builder summary(JsonNode advert, PropertyType type, String region) {
    String id = text(advert, "id");
    if (id == null || !ID.matcher(id).matches()) {
      throw new IllegalArgumentException("advert without a numeric id: " + id);
    }
    String disposition = disposition(text(advert, "disposition"), type);
    BigDecimal surface = type == PropertyType.LAND ? null : positive(decimal(advert, "surface"));
    boolean hasLand = type == PropertyType.HOUSE || type == PropertyType.LAND;
    BigDecimal land = hasLand ? positive(decimal(advert, "surfaceLand")) : null;
    boolean reserved = Boolean.TRUE.equals(bool(advert, "reserved"));
    return ListingSummary.builder(id, publicUrl(id, text(advert, "uri")), type)
        .title(title(type, disposition, surface, land))
        .disposition(disposition)
        .usableAreaM2(type == PropertyType.LAND ? null : surface)
        .landAreaM2(land)
        .locality(locality(address(advert), null, region, null))
        .location(location(advert.get("gps")))
        .price(price(advert))
        .state(reserved ? ListingState.RESERVED : ListingState.ACTIVE)
        // bezrealitky lists owners only (no agencies), so there is no agency label to store
        .sellerKind(SellerKind.PRIVATE);
  }

  /** The advert's import type ({@code Advert.type}), upper case; null if missing. */
  static String importType(JsonNode advert) {
    String t = text(advert, "type");
    return t == null ? null : t.toUpperCase(Locale.ROOT);
  }

  /** The Czech address text, e.g. "Ukázková, Ostrava - Zábřeh nad Odrou, Moravskoslezský kraj". */
  static String address(JsonNode advert) {
    return text(byPrefix(advert, ADDRESS_PREFIX));
  }

  /**
   * {@code DISP_3_1} → "3+1", {@code DISP_2_KK} → "2+kk", {@code GARSONIERA} → "garsoniera", {@code
   * OSTATNI} → "atyp" ({@link Dispositions#canonical}); {@code UNDEFINED} → null. For houses only
   * the room counts ({@code DISP_*}) are kept: "OSTATNI" there means another layout, not an
   * atypical flat.
   */
  static String disposition(String raw, PropertyType type) {
    if (raw == null) {
      return null;
    }
    if (type == PropertyType.LAND) {
      return null;
    }
    if (type == PropertyType.HOUSE && !raw.toUpperCase(Locale.ROOT).startsWith("DISP_")) {
      return null;
    }
    return Dispositions.canonical(raw).orElse(null);
  }

  /**
   * A title built from the fields, as the site words its image captions: "Prodej bytu 3+1 70 m²",
   * "Prodej domu 204 m², pozemek 4147 m²". The site's own texts differ between list and detail, so
   * a built one keeps a re-crawl from flipping the stored title.
   */
  static String title(
      PropertyType type, String disposition, BigDecimal surface, BigDecimal landArea) {
    StringBuilder sb = new StringBuilder("Prodej ");
    sb.append(
        switch (type) {
          case FLAT -> "bytu";
          case HOUSE -> "domu";
          case LAND -> "pozemku";
          case UNKNOWN -> "nemovitosti";
        });
    if (type == PropertyType.FLAT && disposition != null) {
      sb.append(' ').append(disposition);
    }
    if (surface != null) {
      sb.append(' ').append(number(surface)).append(" m²");
    }
    if (landArea != null && type == PropertyType.LAND) {
      sb.append(' ').append(number(landArea)).append(" m²");
    } else if (landArea != null) {
      sb.append(", pozemek ").append(number(landArea)).append(" m²");
    }
    return sb.toString();
  }

  private static String number(BigDecimal value) {
    return value.stripTrailingZeros().toPlainString().replace('.', ',');
  }

  /** A positive value, else null. */
  static BigDecimal positive(BigDecimal value) {
    return value == null || value.signum() <= 0 ? null : value;
  }

  // --- locality ---------------------------------------------------------------------------------

  /**
   * Parses the shown address "Street, Municipality - Part, Region": "Ukázková, Ostrava - Zábřeh nad
   * Odrou, Moravskoslezský kraj" gives city Ostrava and, as the city names an okres, district
   * Ostrava-město. Other municipalities ("Paskov") give no district here; a detail page names the
   * okres.
   *
   * @param district the okres if known (a detail's region tree), else derived from the city
   * @param region the region code to set; null derives "MSK" from the address
   * @param postcode PSČ (5 digits) or null
   * @return the locality, or null if nothing is known
   */
  static Locality locality(String address, String district, String region, String postcode) {
    String text = TextNormalizer.normalizeToNull(address);
    String city = null;
    String regionCode = region;
    if (text != null) {
      List<String> parts = new ArrayList<>(List.of(text.split("\\s*,\\s*")));
      if (parts.size() > 1 && KRAJ.matcher(parts.getLast()).find()) {
        if (regionCode == null && MSK.matcher(parts.getLast()).find()) {
          regionCode = "MSK";
        }
        parts.removeLast();
      }
      if (!parts.isEmpty()) {
        city = TextNormalizer.normalizeToNull(CITY_PART.split(parts.getLast(), 2)[0]);
      }
    }
    String okres = district != null ? district : Districts.canonical(city).orElse(null);
    if (text == null && city == null && okres == null && regionCode == null && postcode == null) {
      return null;
    }
    return new Locality(text, city, okres, regionCode, postcode);
  }

  /** "700 30" → "70030"; null unless it is five digits. */
  static String postcode(String zip) {
    if (zip == null) {
      return null;
    }
    String digits = zip.replaceAll("\\s", "");
    return digits.matches("\\d{5}") ? digits : null;
  }

  /** True if a region or address text names Moravskoslezský kraj. */
  static boolean isMsk(String text) {
    return text != null && MSK.matcher(text).find();
  }

  // --- location and price -----------------------------------------------------------------------

  /** {@code gps {lat, lng}} as a point; null if missing, (0, 0) or out of range. */
  static GeoPoint location(JsonNode gps) {
    if (gps == null || !gps.isObject()) {
      return null;
    }
    BigDecimal lat = decimal(gps, "lat");
    BigDecimal lng = decimal(gps, "lng");
    if (lat == null || lng == null || (lat.signum() == 0 && lng.signum() == 0)) {
      return null;
    }
    try {
      return new GeoPoint(lat.doubleValue(), lng.doubleValue());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * The asking price in CZK: {@code price} when it is positive and {@code currency} is CZK (or
   * missing); otherwise null ("not observed"). {@code originalPrice} is unreliable (docs/PLAN.md
   * §10.2) and never read.
   */
  static Price price(JsonNode advert) {
    BigDecimal price = decimal(advert, "price");
    String currency = text(advert, "currency");
    if (price == null || price.signum() <= 0) {
      return null;
    }
    if (currency != null && !currency.equalsIgnoreCase("CZK")) {
      return null;
    }
    return Price.of(price.longValue());
  }

  // --- floors -----------------------------------------------------------------------------------

  /**
   * The floor as NP (ground floor = 1) from {@code Advert.etage}: <b>etage already counts NP</b>,
   * so it is taken as is.
   *
   * <p>Evidence (the 0F fixtures of 2026-12-09 and the live smoke run of 2026-12-10):
   *
   * <ul>
   *   <li>The site renders etage as "N. podlaží z M" ("6. podlaží z 8", "2. podlaží z 4"), and
   *       podlaží counts the ground floor as 1.
   *   <li>Advert 9000036 (fixture): etage 2, totalFloors 4, and the owner writes "v 1. patře (2.
   *       podlaží) čtyřpodlažního domu": etage is the 2nd podlaží = 1st patro, totalFloors the four
   *       podlaží.
   *   <li>A live advert: etage 8, totalFloors 8, "Byt se nachází v posledním patře": the top floor
   *       is 8 of 8 as NP; read as patro it would be NP 9 of 8.
   *   <li>Advert 9000033 (fixture and live): etage 6 of 8 with "v 6. patře". The only contrary
   *       text: that owner says patro for podlaží, while the site shows "6. podlaží z 8".
   * </ul>
   *
   * Zero, negative or implausible values give null (it is unclear what they would count).
   */
  static Integer floorNp(Integer etage) {
    return etage != null && etage >= 1 && etage <= MAX_FLOOR ? etage : null;
  }

  /**
   * The building's floors from {@code Advert.totalFloors}: the number of podlaží ("z 4",
   * "čtyřpodlažní"), i.e. above-ground floors with the ground floor; null unless positive.
   */
  static Integer floorsTotal(Integer totalFloors) {
    return totalFloors != null && totalFloors >= 1 && totalFloors <= MAX_FLOOR ? totalFloors : null;
  }

  /**
   * {@code BYT} → FLAT, {@code DUM} → HOUSE, {@code POZEMEK} → LAND, else {@code fallback} (UNKNOWN
   * if null).
   */
  static PropertyType type(String estateType, PropertyType fallback) {
    if ("BYT".equalsIgnoreCase(estateType)) {
      return PropertyType.FLAT;
    }
    if ("DUM".equalsIgnoreCase(estateType)) {
      return PropertyType.HOUSE;
    }
    if ("POZEMEK".equalsIgnoreCase(estateType)) {
      return PropertyType.LAND;
    }
    return fallback == null ? PropertyType.UNKNOWN : fallback;
  }
}
