package cz.propertytracker.source.bezrealitky;

import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.bool;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.byPrefix;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.integer;
import static cz.propertytracker.source.bezrealitky.BezrealitkyNextData.text;

import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Classifies a bezrealitky detail page ({@code /nemovitosti-byty-domy/<id>-<slug>}) for {@link
 * BezrealitkyAdapter#fetchDetail}. The data is the cached {@code Advert} that {@code ROOT_QUERY}'s
 * {@code advert({"id":…})} points at (the cache also holds related adverts).
 */
final class BezrealitkyDetailPage {

  /** The Next.js route of a detail page. */
  static final String DETAIL_ROUTE = "/detail/[slug]";

  /** The Next.js route of the "Inzerát nenalezen" page (HTTP 404). */
  static final String ERROR_ROUTE = "/_error";

  /** Longest string kept in the payload. */
  static final int MAX_VALUE_LENGTH = 300;

  /** Scalar {@code Advert} fields copied to the payload: property data only, nothing personal. */
  static final List<String> PAYLOAD_FIELDS =
      List.of(
          "estateType",
          "offerType",
          "disposition",
          "landType",
          "surface",
          "surfaceLand",
          "price",
          "currency",
          "charges",
          "serviceCharges",
          "utilityCharges",
          "fee",
          "deposit",
          "reserved",
          "active",
          "archived",
          "isDiscounted",
          "isNew",
          "shortTerm",
          "roommate",
          "isPausedBySystem",
          "isPausedByUser",
          "condition",
          "ownership",
          "transferToPersonalOwnership",
          "construction",
          "equipped",
          "position",
          "situation",
          "execution",
          "reconstruction",
          "water",
          "sewage",
          "heating",
          "age",
          "floor",
          "etage",
          "totalFloors",
          "penb",
          "lowEnergy",
          "balcony",
          "balconySurface",
          "terrace",
          "terraceSurface",
          "loggia",
          "loggiaSurface",
          "parking",
          "garage",
          "lift",
          "cellar",
          "cellarSurface",
          "frontGarden",
          "barrierFree",
          "petFriendly",
          "zip");

  /** Epoch-second {@code Advert} fields copied to the payload as ISO instants. */
  static final List<String> PAYLOAD_TIMES =
      List.of("datePosted", "availableFrom", "timeDeactivated");

  private static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");

  private BezrealitkyDetailPage() {}

  /** True if the page is the site's "Inzerát nenalezen" page ({@code page = "/_error"}). */
  static boolean isErrorPage(String html) {
    BezrealitkyNextData data = BezrealitkyNextData.parse(html);
    return data != null && ERROR_ROUTE.equals(data.page());
  }

  /** Classifies a detail page served with HTTP 200. */
  static DetailResult parse(String html, ListingRef ref) {
    BezrealitkyNextData data = BezrealitkyNextData.parse(html);
    if (data == null) {
      return new DetailResult.Error("no __NEXT_DATA__ on the detail page", 200);
    }
    if (!DETAIL_ROUTE.equals(data.page())) {
      return new DetailResult.Error("not a detail page: " + data.page(), 200);
    }
    JsonNode advert = advert(data);
    if (advert == null) {
      return new DetailResult.Error("detail page without its advert", 200);
    }
    String id = text(advert, "id");
    if (id == null || !id.equals(ref.externalId())) {
      return new DetailResult.Error("detail page shows advert " + id, 200);
    }
    Boolean active = bool(advert, "active");
    Boolean archived = bool(advert, "archived");
    if (Boolean.FALSE.equals(active) || Boolean.TRUE.equals(archived)) {
      // a removed advert can still answer 200 with active=false (or archived=true); the page may
      // carry the deactivation time
      return new DetailResult.Inactive(deactivatedOn(advert), RemovalEvidence.BEZREALITKY_INACTIVE);
    }
    String offer = text(advert, "offerType");
    if (offer != null && !offer.equalsIgnoreCase(BezrealitkyAdapter.SALE_OFFER)) {
      return SaleOffer.notASale("bezrealitky offerType " + offer); // FIX-B: a bare-ID URL
    }
    try {
      return new DetailResult.Active(detail(data, advert, ref));
    } catch (RuntimeException e) {
      return new DetailResult.Error("detail parse failed: " + e.getMessage(), 200);
    }
  }

  /** The day (Europe/Prague) of {@code Advert.timeDeactivated}, or null if the page has none. */
  private static LocalDate deactivatedOn(JsonNode advert) {
    BigDecimal seconds = BezrealitkyNextData.decimal(advert, "timeDeactivated");
    if (seconds == null || seconds.signum() <= 0) {
      return null;
    }
    try {
      return Instant.ofEpochSecond(seconds.longValueExact()).atZone(PRAGUE).toLocalDate();
    } catch (ArithmeticException | DateTimeException e) {
      return null;
    }
  }

  /** {@code ROOT_QUERY.advert({"id":…})}, else {@code pageProps.origAdvert}; null if neither. */
  private static JsonNode advert(BezrealitkyNextData data) {
    JsonNode cached = data.resolve(byPrefix(data.rootQuery(), "advert("));
    if (cached != null && cached.isObject()) {
      return cached;
    }
    JsonNode orig = data.pageProps().get("origAdvert");
    return orig != null && orig.isObject() ? orig : null;
  }

  private static ListingDetail detail(BezrealitkyNextData data, JsonNode advert, ListingRef ref) {
    PropertyType type = BezrealitkyFields.type(text(advert, "estateType"), ref.type());
    List<JsonNode> regions = data.resolveAll(byPrefix(advert, "regionTree("));
    String address = BezrealitkyFields.address(advert);
    ListingSummary.Builder fieldsBuilder =
        BezrealitkyFields.summary(advert, type, null).locality(locality(advert, address, regions));
    if (type == PropertyType.LAND) {
      String landType = text(advert, "landType"); // ZAHRADA, LOUKA, ... (UNDEFINED on lists)
      fieldsBuilder.subtype(
          LandKinds.classify(landType == null ? null : landType.replace('_', ' ')).subtype());
    }
    ListingSummary fields = fieldsBuilder.build();
    String canonical = fields.url();
    String description = description(advert);
    String payload = payload(advert, address, regions);
    return new ListingDetail(
        fields,
        type == PropertyType.FLAT ? BezrealitkyFields.floorNp(integer(advert, "etage")) : null,
        BezrealitkyFields.floorsTotal(integer(advert, "totalFloors")),
        null,
        description,
        payload,
        canonical.equals(ref.url()) ? null : canonical,
        BezrealitkyFeatures.fromPayload(payload, fields.title(), description));
  }

  /**
   * The address's locality, refined by the detail: the okres from the region tree ("okres
   * Ostrava-město", subType COUNTY), the PSČ from {@code zip}, "MSK" if the address or the tree
   * names Moravskoslezský kraj.
   */
  private static Locality locality(JsonNode advert, String address, List<JsonNode> regions) {
    String district = null;
    boolean msk = BezrealitkyFields.isMsk(address);
    for (JsonNode region : regions) {
      String subType = text(region, "subType");
      String name = text(region, "name");
      if ("COUNTY".equalsIgnoreCase(subType) && district == null) {
        district = Districts.canonical(name).orElse(null);
      }
      if ("REGION".equalsIgnoreCase(subType) && BezrealitkyFields.isMsk(name)) {
        msk = true;
      }
    }
    Locality fromAddress =
        BezrealitkyFields.locality(
            address, district, msk ? "MSK" : null, BezrealitkyFields.postcode(text(advert, "zip")));
    if (fromAddress != null && fromAddress.city() == null) {
      String city = text(byPrefix(advert, "city("));
      return new Locality(
          fromAddress.text(),
          city,
          fromAddress.district() != null
              ? fromAddress.district()
              : Districts.canonical(city).orElse(null),
          fromAddress.region(),
          fromAddress.postcode());
    }
    return fromAddress;
  }

  /** The Czech description as plain text (it is stored as text with line breaks). */
  static String description(JsonNode advert) {
    String text = textValue(byPrefix(advert, "descriptionByLocale({\"locale\":\"CS\""));
    if (text == null) {
      text = textValue(advert.get("description"));
    }
    return TextNormalizer.normalizeMultiline(text);
  }

  private static String textValue(JsonNode node) {
    return node != null && node.isString() && !node.stringValue().isBlank()
        ? node.stringValue()
        : null;
  }

  // --- payload ----------------------------------------------------------------------------------

  /**
   * Selected property fields for later re-parsing: the scalar fields of {@link #PAYLOAD_FIELDS},
   * the dates as ISO instants, the address, the tags and the region tree names. Never the owner,
   * user, contact, phone or e-mail data, the description (stored separately), IDs (advert, RÚIAN,
   * image) or the house and unit numbers. {@code originalPrice} is unreliable and left out.
   */
  static String payload(JsonNode advert, String address, List<JsonNode> regions) {
    ObjectNode root = BezrealitkyNextData.JSON.createObjectNode();
    root.put("importType", BezrealitkyFields.importType(advert));
    root.put("address", truncate(address));
    for (String field : PAYLOAD_FIELDS) {
      copyScalar(root, field, advert.get(field));
    }
    copyStrings(root, "heating", advert.get("heating"));
    for (String field : PAYLOAD_TIMES) {
      BigDecimal seconds = BezrealitkyNextData.decimal(advert, field);
      if (seconds != null && seconds.signum() > 0) {
        try {
          root.put(field, Instant.ofEpochSecond(seconds.longValueExact()).toString());
        } catch (ArithmeticException | DateTimeException e) {
          // not a time; left out
        }
      }
    }
    JsonNode gps = advert.get("gps");
    if (gps != null && gps.isObject()) {
      root.put("lat", BezrealitkyNextData.decimal(gps, "lat"));
      root.put("lng", BezrealitkyNextData.decimal(gps, "lng"));
    }
    ArrayNode tags = root.putArray("tags");
    JsonNode cachedTags = byPrefix(advert, "tags(");
    if (cachedTags != null && cachedTags.isArray()) {
      for (JsonNode tag : cachedTags.values()) {
        String t = text(tag);
        if (t != null) {
          tags.add(truncate(t));
        }
      }
    }
    ArrayNode tree = root.putArray("regionTree");
    for (JsonNode region : regions) {
      String name = text(region, "name");
      if (name != null) {
        tree.add(truncate(name));
      }
    }
    String json = BezrealitkyNextData.JSON.writeValueAsString(root);
    if (json.getBytes(StandardCharsets.UTF_8).length > ListingDetail.MAX_PAYLOAD_BYTES) {
      root.remove("tags");
      root.remove("regionTree");
      json = BezrealitkyNextData.JSON.writeValueAsString(root);
    }
    return json;
  }

  /** A list of strings (e.g. several heating values) as a list; a scalar is copied as one. */
  private static void copyStrings(ObjectNode root, String field, JsonNode value) {
    if (value == null || !value.isArray()) {
      return;
    }
    ArrayNode list = BezrealitkyNextData.JSON.createArrayNode();
    for (JsonNode element : value.values()) {
      String s = element.isString() ? TextNormalizer.normalizeToNull(element.stringValue()) : null;
      if (s != null) {
        list.add(truncate(s));
      }
    }
    if (!list.isEmpty()) {
      root.set(field, list);
    }
  }

  private static void copyScalar(ObjectNode root, String field, JsonNode value) {
    if (value == null || value.isNull()) {
      return;
    }
    if (value.isString()) {
      String s = TextNormalizer.normalizeToNull(value.stringValue());
      if (s != null) {
        root.put(field, truncate(s));
      }
    } else if (value.isNumber() || value.isBoolean()) {
      root.set(field, value);
    }
  }

  private static String truncate(String s) {
    if (s == null) {
      return null;
    }
    return s.length() <= MAX_VALUE_LENGTH ? s : s.substring(0, MAX_VALUE_LENGTH).strip();
  }
}
