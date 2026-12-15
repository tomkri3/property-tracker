package cz.propertytracker.source.idnes;

import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.source.common.AgencyRefNormalizer;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Classifies an idnes detail page (HTTP 200) for {@link IdnesAdapter#fetchDetail}: the inactive
 * banner gives {@link DetailResult.Inactive}, a listing page gives {@link DetailResult.Active} with
 * the {@code dataLayer} "viewDetail" object and the {@code .b-definition-columns} table, anything
 * else is an {@link DetailResult.Error}.
 */
final class IdnesDetailPage {

  /** Lenient: the inline object may end with a trailing comma. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA, JsonReadFeature.ALLOW_SINGLE_QUOTES)
          .build();

  private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
  private static final Pattern VIEW_DETAIL = Pattern.compile("\"event\"\\s*:\\s*\"viewDetail\"");
  private static final Pattern PUSH = Pattern.compile("dataLayer\\.push\\(\\s*\\{");
  private static final Pattern INACTIVE = Pattern.compile("Nabídka již není aktivní", FLAGS);
  private static final Pattern INACTIVE_SINCE =
      Pattern.compile("Ode dne (\\d{1,2})\\.\\s?(\\d{1,2})\\.\\s?(\\d{4}) evidujeme", FLAGS);
  private static final Pattern RESERVED = Pattern.compile("rezervov[aá]no\\s*$", FLAGS);
  private static final Pattern ACCOUNT = Pattern.compile("account\\.([0-9A-Za-z]+)");
  private static final Pattern MSK = Pattern.compile("moravskoslezsk", FLAGS);

  /** Longest value kept in the payload's parameter table. */
  static final int MAX_PARAM_LENGTH = 300;

  /** Rows of the parameter table that are not property data. */
  private static final List<String> SKIPPED_PARAMS = List.of("cena", "spočítej");

  /** idnes's own 404 page: "Chyba 404 Stránka bohužel neexistuje" (FIX-B). */
  private static final Pattern NOT_FOUND =
      Pattern.compile("Chyba\\s+404|Stránka\\s+bohužel\\s+neexistuje", FLAGS);

  private IdnesDetailPage() {}

  /** True if a 404 body is idnes's own error page, not some other 404 (a proxy, a CDN). */
  static boolean isNotFoundPage(String html) {
    if (html == null || html.isBlank()) {
      return false;
    }
    Document doc = Jsoup.parse(html);
    String text = TextNormalizer.normalize(doc.body() == null ? "" : doc.body().text());
    return NOT_FOUND.matcher(text).find();
  }

  static DetailResult parse(
      String html, URI finalUri, ListingRef ref, UnaryOperator<String> pseudonymize) {
    if (SaleOffer.isRentalOffer(IdnesFields.offerSegment(finalUri.getRawPath()))) {
      // FIX-B: a slug-less URL redirected to "/detail/pronajem/…"
      return SaleOffer.notASale("idnes page " + finalUri.getRawPath());
    }
    Document doc = Jsoup.parse(html, finalUri.toString());
    String bodyText = TextNormalizer.normalize(doc.body() == null ? "" : doc.body().text());
    if (INACTIVE.matcher(bodyText).find() && doc.selectFirst("h1.b-detail__title") == null) {
      return new DetailResult.Inactive(since(bodyText), RemovalEvidence.IDNES_INACTIVE_PAGE);
    }
    JsonNode layer = viewDetail(doc);
    Element h1 = doc.selectFirst("h1.b-detail__title");
    if (layer == null || h1 == null) {
      return new DetailResult.Error(
          "not an idnes detail page (viewDetail " + (layer != null) + ", h1 " + (h1 != null) + ")",
          200);
    }
    String pageId = string(layer, "listing_id");
    if (pageId == null || !pageId.equalsIgnoreCase(ref.externalId())) {
      return new DetailResult.Error("detail page shows listing " + pageId, 200);
    }
    try {
      return new DetailResult.Active(detail(doc, layer, h1, finalUri, ref, pseudonymize));
    } catch (RuntimeException e) {
      return new DetailResult.Error("detail parse failed: " + e.getMessage(), 200);
    }
  }

  private static ListingDetail detail(
      Document doc,
      JsonNode layer,
      Element h1,
      URI finalUri,
      ListingRef ref,
      UnaryOperator<String> pseudonymize) {
    String id = ref.externalId();
    String category = string(layer, "listing_category");
    PropertyType type = type(category, ref.type());
    Element titleSpan = h1.selectFirst("span");
    String rawTitle = text(titleSpan != null ? titleSpan : h1);
    String h1Text = text(h1);
    boolean reserved =
        (h1Text != null && RESERVED.matcher(h1Text).find())
            || h1.select(".labels__item").stream()
                .anyMatch(
                    l -> text(l) != null && text(l).toLowerCase(Locale.ROOT).contains("rezerv"));
    Map<String, Element> params = params(doc);
    String agency = AgencyNames.companyOrNull(string(layer, "listing_brand"));
    String account = account(doc);
    String canonical = canonicalUrl(doc, finalUri, id);
    String refUrl = ref.url();

    ListingSummary.Builder b =
        ListingSummary.builder(id, canonical != null ? canonical : refUrl, type)
            .title(IdnesFields.title(rawTitle))
            .usableAreaM2(
                type == PropertyType.LAND
                    ? null
                    : IdnesFields.positive(decimal(layer, "listing_area")))
            .locality(locality(doc, layer))
            .location(location(layer))
            .price(price(doc, layer))
            .state(reserved ? ListingState.RESERVED : ListingState.ACTIVE)
            .agencyName(agency)
            .agencyRef(AgencyRefNormalizer.normalize(paramText(params, "Číslo zakázky")))
            .sellerKind(agency != null ? SellerKind.AGENCY : null)
            .sellerGroupHash(account == null ? null : pseudonymize.apply(account))
            .sourceCreatedAt(IdnesFields.createdAt(id));
    if (type == PropertyType.FLAT) {
      b.disposition(
          Dispositions.canonical(category).or(() -> Dispositions.find(rawTitle)).orElse(null));
    } else if (type == PropertyType.HOUSE) {
      b.landAreaM2(IdnesFields.land(decimal(layer, "listing_landArea")));
      b.subtype(subtype(category));
    } else if (type == PropertyType.LAND) {
      BigDecimal plot = IdnesFields.land(decimal(layer, "listing_landArea"));
      b.landAreaM2(plot != null ? plot : IdnesFields.plotArea(paramText(params, "Plocha pozemku")));
      b.subtype(LandKinds.classify(subtype(category)).subtype());
    }

    Integer floorNp = IdnesFields.floorNp(paramText(params, "Podlaží"));
    Integer floorsTotal = IdnesFields.count(paramText(params, "Počet podlaží budovy"));
    if (floorsTotal == null) {
      floorsTotal = IdnesFields.count(paramText(params, "Počet podlaží"));
    }
    if (floorsTotal != null && floorsTotal <= 0) {
      floorsTotal = null;
    }
    Integer underground = IdnesFields.count(paramText(params, "Počet podzemních podlaží"));

    boolean differs = canonical != null && !canonical.equals(refUrl);
    ListingSummary summary = b.build();
    String description = description(doc);
    String payload = payload(doc, layer, params, reserved);
    return new ListingDetail(
        summary,
        type == PropertyType.FLAT ? floorNp : null,
        floorsTotal,
        underground,
        description,
        payload,
        differs ? canonical : null,
        IdnesFeatures.fromPayload(payload, summary.title(), description));
  }

  // --- dataLayer --------------------------------------------------------------------------------

  /** The {@code dataLayer.push({"event":"viewDetail",…})} object, or null. */
  static JsonNode viewDetail(Document doc) {
    for (Element script : doc.select("script")) {
      String js = script.data();
      Matcher event = VIEW_DETAIL.matcher(js);
      if (!event.find()) {
        continue;
      }
      int open = -1;
      Matcher push = PUSH.matcher(js);
      while (push.find() && push.end() - 1 < event.start()) {
        open = push.end() - 1;
      }
      if (open < 0) {
        continue;
      }
      int close = matchingBrace(js, open);
      if (close < 0) {
        continue;
      }
      try {
        JsonNode node = JSON.readTree(js.substring(open, close + 1));
        if (node != null && node.isObject()) {
          return node;
        }
      } catch (JacksonException e) {
        // not parseable; try the next script
      }
    }
    return null;
  }

  /** Index of the brace closing the one at {@code open}, skipping string literals; -1 if none. */
  private static int matchingBrace(String s, int open) {
    int depth = 0;
    char quote = 0;
    for (int i = open; i < s.length(); i++) {
      char c = s.charAt(i);
      if (quote != 0) {
        if (c == '\\') {
          i++;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '\'') {
        quote = c;
      } else if (c == '{') {
        depth++;
      } else if (c == '}') {
        depth--;
        if (depth == 0) {
          return i;
        }
      }
    }
    return -1;
  }

  private static String string(JsonNode layer, String name) {
    JsonNode n = layer.get(name);
    return n == null || n.isNull() ? null : TextNormalizer.normalizeToNull(n.asString());
  }

  private static BigDecimal decimal(JsonNode layer, String name) {
    JsonNode n = layer.get(name);
    if (n == null || n.isNull()) {
      return null;
    }
    if (n.isNumber()) {
      return n.decimalValue();
    }
    String s = TextNormalizer.normalizeToNull(n.asString());
    try {
      return s == null ? null : new BigDecimal(s.replace(',', '.'));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  // --- fields -----------------------------------------------------------------------------------

  /**
   * "Byt/3+1" → FLAT, "Dům/Rodinný dům" → HOUSE, "Pozemek/Stavební pozemek" → LAND; else what the
   * ref says.
   */
  private static PropertyType type(String category, PropertyType fallback) {
    if (category != null) {
      String head = category.split("/", 2)[0].strip().toLowerCase(Locale.ROOT);
      if (head.equals("byt")) {
        return PropertyType.FLAT;
      }
      if (head.equals("dům") || head.equals("dum")) {
        return PropertyType.HOUSE;
      }
      if (head.equals("pozemek")) {
        return PropertyType.LAND;
      }
    }
    return fallback == null ? PropertyType.UNKNOWN : fallback;
  }

  /** "Dům/Chata nebo chalupa" → "Chata nebo chalupa". */
  private static String subtype(String category) {
    if (category == null || !category.contains("/")) {
      return null;
    }
    return TextNormalizer.normalizeToNull(category.substring(category.indexOf('/') + 1));
  }

  /**
   * The address as on the card ({@code p.b-detail__info}, same format), so that a crawl after the
   * detail keeps the values; the dataLayer fills the gaps.
   */
  private static Locality locality(Document doc, JsonNode layer) {
    String regionName = string(layer, "listing_localityRegion");
    Locality fromText = IdnesFields.locality(text(doc.selectFirst("p.b-detail__info")), null);
    String text = fromText == null ? null : fromText.text();
    String city = fromText == null ? null : fromText.city();
    String district = fromText == null ? null : fromText.district();
    if (city == null) {
      city = string(layer, "listing_localityCity");
    }
    if (district == null) {
      district = Districts.canonical(string(layer, "listing_localityDistrict")).orElse(null);
    }
    boolean msk =
        (regionName != null && MSK.matcher(regionName).find())
            || (district != null && Districts.isMsk(district));
    if (text == null && city == null && district == null && !msk) {
      return null;
    }
    return new Locality(text, city, district, msk ? "MSK" : null, null);
  }

  private static GeoPoint location(JsonNode layer) {
    BigDecimal lat = decimal(layer, "listing_lat");
    BigDecimal lon = decimal(layer, "listing_lon");
    if (lat == null || lon == null || (lat.signum() == 0 && lon.signum() == 0)) {
      return null;
    }
    try {
      return new GeoPoint(lat.doubleValue(), lon.doubleValue());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * The shown price: a text without "Kč" ("Cena na vyžádání") is on request, as on the card;
   * otherwise {@code listing_price}, else the digits of the text. No text and {@code listing_price}
   * null: on request.
   */
  private static Price price(Document doc, JsonNode layer) {
    String shown = text(doc.selectFirst("p.b-detail__price strong"));
    if (shown != null && !shown.contains("Kč")) {
      return Price.onRequest(IdnesFields.note(shown));
    }
    BigDecimal listed = decimal(layer, "listing_price");
    if (listed != null && listed.signum() >= 0) {
      return Price.of(listed.longValue());
    }
    if (shown != null) {
      return IdnesFields.price(shown);
    }
    return layer.has("listing_price") ? Price.onRequest(null) : null;
  }

  /** The canonical listing URL (public form) if the page names one for this ID. */
  private static String canonicalUrl(Document doc, URI finalUri, String id) {
    Element link = doc.selectFirst("link[rel=canonical][href]");
    if (link != null) {
      try {
        URI c = URI.create(link.attr("href").strip());
        if (id.equals(IdnesFields.idFromDetailPath(c.getRawPath()))) {
          return IdnesFields.publicUrl(c);
        }
      } catch (IllegalArgumentException e) {
        // fall through to the final URI
      }
    }
    return id.equals(IdnesFields.idFromDetailPath(finalUri.getRawPath()))
        ? IdnesFields.publicUrl(finalUri)
        : null;
  }

  private static String account(Document doc) {
    for (Element script : doc.select("script")) {
      String js = script.data();
      if (js.contains("detailEstate")) {
        Matcher m = ACCOUNT.matcher(js);
        if (m.find()) {
          return m.group(1);
        }
      }
    }
    return null;
  }

  // --- parameter table --------------------------------------------------------------------------

  /** The {@code .b-definition-columns} dt → dd pairs, by normalised dt text, in page order. */
  private static Map<String, Element> params(Document doc) {
    Map<String, Element> params = new LinkedHashMap<>();
    for (Element dt : doc.select(".b-definition-columns dt")) {
      Element dd = dt.nextElementSibling();
      String key = text(dt);
      if (key == null || dd == null || !dd.nameIs("dd")) {
        continue;
      }
      params.putIfAbsent(key, dd);
    }
    return params;
  }

  private static String paramText(Map<String, Element> params, String key) {
    for (Map.Entry<String, Element> e : params.entrySet()) {
      if (e.getKey().equalsIgnoreCase(key)) {
        return text(e.getValue());
      }
    }
    return null;
  }

  // --- description and payload ------------------------------------------------------------------

  /** {@code div.b-desc} as plain text: its heading, then the paragraphs with their line breaks. */
  static String description(Document doc) {
    Element desc = doc.selectFirst("div.b-desc");
    if (desc == null) {
      return null;
    }
    StringBuilder sb = new StringBuilder();
    desc.traverse(
        new NodeVisitor() {
          @Override
          public void head(Node node, int depth) {
            if (node instanceof TextNode t) {
              sb.append(t.text());
            } else if (node instanceof Element e && e.nameIs("br")) {
              sb.append('\n');
            }
          }

          @Override
          public void tail(Node node, int depth) {
            if (node instanceof Element e && e.isBlock() && node != desc) {
              sb.append("\n\n");
            }
          }
        });
    return TextNormalizer.normalizeMultiline(sb.toString());
  }

  /**
   * Selected, sanitised fields for later re-parsing. Never the brand (a person for independent
   * brokers), the contact block, phones or e-mails: only the dataLayer's listing fields, the price
   * texts and the property parameter table.
   */
  static String payload(
      Document doc, JsonNode layer, Map<String, Element> params, boolean reserved) {
    ObjectNode root = JSON.createObjectNode();
    root.put("name", string(layer, "listing_name"));
    root.put("category", string(layer, "listing_category"));
    root.put("variant", string(layer, "listing_variant"));
    root.put("labels", string(layer, "listing_labels"));
    JsonNode novostavba = layer.get("listing_novostavba");
    if (novostavba != null && novostavba.isBoolean()) {
      root.put("novostavba", novostavba.booleanValue());
    }
    ObjectNode locality = root.putObject("locality");
    locality.put("region", string(layer, "listing_localityRegion"));
    locality.put("district", string(layer, "listing_localityDistrict"));
    locality.put("city", string(layer, "listing_localityCity"));
    locality.put("cityArea", string(layer, "listing_localityCityArea"));
    locality.put("state", string(layer, "listing_localityState"));
    root.put("area", decimal(layer, "listing_area"));
    root.put("landArea", decimal(layer, "listing_landArea"));
    root.put("rooms", decimal(layer, "listing_rooms"));
    root.put("lat", decimal(layer, "listing_lat"));
    root.put("lon", decimal(layer, "listing_lon"));
    root.put("price", decimal(layer, "listing_price"));
    root.put("priceText", text(doc.selectFirst("p.b-detail__price strong")));
    Element del = doc.selectFirst("p.b-detail__price del");
    if (del != null) {
      root.put("oldPriceText", text(del));
      root.put("oldPrice", IdnesFields.amount(text(del)));
    }
    var notes = root.putArray("priceNotes");
    for (Element note : doc.select(".wrapper-price-notes .items__item strong")) {
      String n = text(note);
      if (n != null) {
        notes.add(truncate(n));
      }
    }
    root.put("reserved", reserved);
    ObjectNode table = root.putObject("params");
    for (Map.Entry<String, Element> e : params.entrySet()) {
      String key = e.getKey();
      Element dd = e.getValue();
      String lower = key.toLowerCase(Locale.ROOT);
      if (dd.hasClass("advertisement") || SKIPPED_PARAMS.stream().anyMatch(lower::startsWith)) {
        continue;
      }
      if (dd.selectFirst(".icon--check") != null) {
        table.put(key, true);
      } else if (dd.selectFirst(".icon--cross") != null) {
        table.put(key, false);
      } else {
        String value = text(dd);
        if (value != null) {
          table.put(key, truncate(value));
        }
      }
    }
    String json = JSON.writeValueAsString(root);
    if (json.getBytes(StandardCharsets.UTF_8).length > ListingDetail.MAX_PAYLOAD_BYTES) {
      root.remove("params");
      json = JSON.writeValueAsString(root);
    }
    return json;
  }

  private static String truncate(String s) {
    return s.length() <= MAX_PARAM_LENGTH ? s : s.substring(0, MAX_PARAM_LENGTH).strip();
  }

  // --- inactive ---------------------------------------------------------------------------------

  /** The date of "Ode dne DD.MM.YYYY evidujeme nabídku jako neaktivní", or null. */
  private static LocalDate since(String bodyText) {
    Matcher m = INACTIVE_SINCE.matcher(bodyText);
    if (!m.find()) {
      return null;
    }
    try {
      return LocalDate.of(
          Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
    } catch (DateTimeException e) {
      return null;
    }
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }
}
