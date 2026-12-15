package cz.propertytracker.source.remax;

import cz.propertytracker.source.DetailResult;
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
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.Districts;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeVisitor;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Classifies a RE/MAX detail page (HTTP 200) for {@link RemaxAdapter#fetchDetail}: a listing page
 * gives {@link DetailResult.Active} (state RESERVED with the "Rezervace" badge) or, with the sold
 * badge or "Prodáno" instead of a price, {@link DetailResult.Sold}; anything else is an {@link
 * DetailResult.Error}.
 *
 * <p>Only the listing's own block is read: its badges are in the first {@code div.tags.mb-4} of the
 * description box, while later {@code div.tags} blocks belong to related-listing cards (which show
 * "Prodáno" for other listings). The agent sidebar is never read except for the office name, kept
 * only through {@link AgencyNames#companyOrNull}. The page has no GPS; the card's stays.
 */
final class RemaxDetailPage {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Pattern MSK = Pattern.compile("moravskoslezsk", Pattern.CASE_INSENSITIVE);

  /** An office page {@code /reality/<office>/} (an agent page has a second segment). */
  private static final Pattern OFFICE_PATH = Pattern.compile("^/reality/([a-z0-9-]+)/?$");

  /** Longest value kept in the payload's parameter table. */
  static final int MAX_PARAM_LENGTH = 300;

  /**
   * RE/MAX's own "page not found" page (fixture {@code detail-gap-900109}): title "Stránka nebyla
   * nalezena", "Kód chyby: 404" in the error block ({@code h1.error-page__title} "Jejda!").
   */
  private static final Pattern NOT_FOUND =
      Pattern.compile(
          "Stránka\\s+nebyla\\s+nalezena|Kód\\s+chyby:?\\s*404",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  private RemaxDetailPage() {}

  /**
   * True if a 404 body is RE/MAX's own not-found page, not some other 404 (a proxy, a CDN, a
   * maintenance page). FIX-D: only then is a 404 a removal (like idnes and bezrealitky).
   */
  static boolean isNotFoundPage(String html) {
    if (html == null || html.isBlank()) {
      return false;
    }
    Document doc = Jsoup.parse(html);
    if (doc.selectFirst(".error-page__title") == null) {
      return false;
    }
    String text =
        TextNormalizer.normalize(doc.title() + " " + (doc.body() == null ? "" : doc.body().text()));
    return NOT_FOUND.matcher(text).find();
  }

  static DetailResult parse(String html, URI finalUri, ListingRef ref) {
    Document doc = Jsoup.parse(html, finalUri.toString());
    Element h1 = doc.selectFirst("h1.pd-header__title");
    if (h1 == null) {
      return new DetailResult.Error("not a RE/MAX detail page (no pd-header__title)", 200);
    }
    String pageId = pageId(doc, finalUri);
    if (pageId == null || !pageId.equals(ref.externalId())) {
      return new DetailResult.Error("detail page shows listing " + pageId, 200);
    }
    String rental = rentalEvidence(doc, h1);
    if (rental != null) {
      return SaleOffer.notASale(rental); // FIX-B: a watched URL does not tell the offer
    }
    try {
      ListingDetail detail = detail(doc, h1, finalUri, ref);
      return detail.fields().state() == ListingState.SOLD
          ? new DetailResult.Sold(detail, RemovalEvidence.REMAX_SOLD_BADGE)
          : new DetailResult.Active(detail);
    } catch (RuntimeException e) {
      return new DetailResult.Error("detail parse failed: " + e.getMessage(), 200);
    }
  }

  /** The listing ID the page is about: its favourites link, its contact form, else the URI. */
  private static String pageId(Document doc, URI finalUri) {
    Element fav = doc.selectFirst("a.add-to-favourites[id^=estate-]");
    if (fav != null) {
      String id = fav.id().substring("estate-".length());
      if (id.matches("\\d+")) {
        return id;
      }
    }
    String form = formPath(doc);
    if (form != null) {
      return RemaxFields.idFromDetailPath(form);
    }
    return RemaxFields.idFromDetailPath(finalUri.getRawPath());
  }

  /** The path of the listing's own contact form ({@code /reality/detail/<id>/<slug>}), or null. */
  private static String formPath(Document doc) {
    Element form = doc.selectFirst("form#listing-detail-contact-form[action]");
    if (form == null) {
      return null;
    }
    try {
      return URI.create(form.attr("action").strip()).getRawPath();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static ListingDetail detail(Document doc, Element h1, URI finalUri, ListingRef ref) {
    String id = ref.externalId();
    String title = title(h1);
    Element ownTags = ownTags(doc);
    String priceText = priceText(doc);
    boolean sold =
        (ownTags != null && ownTags.selectFirst(".tags__item--sold") != null)
            || RemaxFields.SOLD_TEXT.equalsIgnoreCase(priceText);
    boolean reserved = ownTags != null && ownTags.selectFirst(".tags__item--reserved") != null;
    Map<String, String> params = params(doc);
    PropertyType type = type(doc, title, ref.type());
    String agency = AgencyNames.companyOrNull(officeName(doc));
    String canonical = canonicalUrl(doc, finalUri, id);
    String refUrl = ref.url();
    String agencyRef = RemaxFields.agencyRef(text(h1.selectFirst("span")));
    if (agencyRef == null) {
      agencyRef = RemaxFields.agencyRef(param(params, "Číslo zakázky"));
    }
    BigDecimal area = RemaxFields.usableArea(title);
    if (area == null) {
      area = RemaxFields.area(param(params, "Užitná plocha"));
    }

    ListingSummary.Builder b =
        ListingSummary.builder(id, canonical != null ? canonical : refUrl, type)
            .title(title)
            .usableAreaM2(type == PropertyType.LAND ? null : area)
            .locality(locality(doc, title))
            .price(sold ? null : price(priceText, doc))
            .state(
                sold ? ListingState.SOLD : reserved ? ListingState.RESERVED : ListingState.ACTIVE)
            .agencyName(agency)
            .agencyRef(agencyRef)
            .sellerKind(SellerKind.AGENCY);
    if (type == PropertyType.FLAT) {
      b.disposition(
          Dispositions.find(title)
              .or(() -> Dispositions.canonical(param(params, "Dispozice")))
              .orElse(null));
    } else if (type == PropertyType.HOUSE) {
      b.landAreaM2(RemaxFields.area(param(params, "Plocha pozemku")));
    } else if (type == PropertyType.LAND) {
      BigDecimal plot = RemaxFields.area(param(params, "Celková plocha"));
      if (plot == null) {
        plot = RemaxFields.area(param(params, "Plocha pozemku"));
      }
      b.landAreaM2(plot != null ? plot : area);
      // "Druh pozemku: Pro bydlení"; a title naming the kind ("Prodej zahrady") counts too
      LandKinds.Kind kind = LandKinds.classify(param(params, "Druh pozemku"));
      b.subtype((kind != LandKinds.Kind.UNKNOWN ? kind : LandKinds.classify(title)).subtype());
    }

    Integer floorNp = RemaxFields.integer(param(params, "Číslo podlaží"));
    Integer floorsTotal = RemaxFields.integer(param(params, "Počet podlaží v objektu"));
    if (floorsTotal != null && floorsTotal <= 0) {
      floorsTotal = null;
    }
    Integer underground = RemaxFields.integer(param(params, "Počet podzemních podlaží"));
    if (underground != null && underground < 0) {
      underground = null;
    }

    boolean differs = canonical != null && !canonical.equals(refUrl);
    ListingSummary summary = b.build();
    String description = description(doc);
    String payload = payload(doc, title, priceText, ownTags, params, sold, reserved);
    return new ListingDetail(
        summary,
        type == PropertyType.FLAT ? floorNp : null,
        floorsTotal,
        underground,
        description,
        payload,
        differs ? canonical : null,
        RemaxFeatures.fromPayload(payload, summary.title(), description));
  }

  // --- header -----------------------------------------------------------------------------------

  /** The H1 without its "(ID …)" span, as the card's {@code data-title}. */
  private static String title(Element h1) {
    Element copy = h1.clone();
    copy.select("span").remove();
    return text(copy);
  }

  /**
   * The header price without the energy-rating block: "3 810 000 Kč (za nemovitost)", "Prodáno".
   */
  private static String priceText(Document doc) {
    Element price = doc.selectFirst("h2.pd-header__price");
    if (price == null) {
      return null;
    }
    Element copy = price.clone();
    copy.select(".pd-header__price-energy-rating").remove();
    return text(copy);
  }

  /** The header price, else the price table ("3 810 000 CZK / za nemovitost"). */
  private static Price price(String headerText, Document doc) {
    Price p = RemaxFields.price(headerText);
    if (p != null) {
      return p;
    }
    return RemaxFields.price(text(doc.selectFirst(".pd-table__value--price")));
  }

  /**
   * The listing's own badges: the first {@code div.tags.mb-4} in the description box, else none.
   * FIX-B: no fallback to the first such block anywhere on the page, which can be a related
   * listing's card with its "Prodáno" badge.
   */
  private static Element ownTags(Document doc) {
    return doc.selectFirst("div.pd-base-info div.tags.mb-4");
  }

  /**
   * Why the page is a rental, or null: its title ("Pronájem bytu …") or a breadcrumb with a rental
   * offer segment ({@code /reality/byty/pronajem/…}; FIX-D: not a rental word in the listing's own
   * slug, "…-moznost-pronajmu").
   */
  private static String rentalEvidence(Document doc, Element h1) {
    String title = title(h1);
    if (title != null && SaleOffer.namesRental(title.split("\\s+", 2)[0])) {
      return "RE/MAX title " + title;
    }
    for (Element a : doc.select("[itemprop=itemListElement] a[itemprop=item][href]")) {
      if (SaleOffer.pathNamesRentalOffer(a.attr("href"))) {
        return "RE/MAX breadcrumb " + a.attr("href");
      }
    }
    return null;
  }

  /**
   * "byty" → FLAT, "domy-a-vily" → HOUSE, "pozemky" → LAND from the breadcrumbs, else the title,
   * else the ref.
   */
  private static PropertyType type(Document doc, String title, PropertyType fallback) {
    for (Element a : doc.select("[itemprop=itemListElement] a[itemprop=item][href]")) {
      String path = a.attr("href");
      if (path.startsWith("/reality/byty/")) {
        return PropertyType.FLAT;
      }
      if (path.startsWith("/reality/domy-a-vily/")) {
        return PropertyType.HOUSE;
      }
      if (path.startsWith("/reality/pozemky/")) {
        return PropertyType.LAND;
      }
    }
    String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
    if (t.startsWith("prodej bytu")) {
      return PropertyType.FLAT;
    }
    if (t.startsWith("prodej domu") || t.startsWith("prodej vily")) {
      return PropertyType.HOUSE;
    }
    if (t.startsWith("prodej pozemk")) {
      return PropertyType.LAND;
    }
    return fallback == null ? PropertyType.UNKNOWN : fallback;
  }

  /**
   * The shown address ({@code h2.pd-header__address} without its map link, the same text as the
   * card's), the municipality from the title, the okres from the map address ("…, okres Karviná")
   * or else the last breadcrumb, and MSK when the okres or the breadcrumbs say so.
   */
  private static Locality locality(Document doc, String title) {
    Element address = doc.selectFirst("h2.pd-header__address");
    String text = null;
    if (address != null) {
      Element copy = address.clone();
      copy.select("a").remove();
      text = text(copy);
    }
    Element map = doc.selectFirst("#listingMap[data-address]");
    String district =
        map == null ? null : RemaxFields.districtFromOkresPart(map.attr("data-address"));
    boolean mskCrumb = false;
    String lastCrumb = null;
    for (Element a : doc.select("[itemprop=itemListElement] a[itemprop=item][href]")) {
      if (MSK.matcher(a.attr("href")).find()) {
        mskCrumb = true;
      }
      lastCrumb = text(a.selectFirst("[itemprop=name]"));
    }
    if (district == null && mskCrumb && lastCrumb != null && !MSK.matcher(lastCrumb).find()) {
      district = Districts.canonical(lastCrumb).orElse(null);
    }
    boolean msk = mskCrumb || (district != null && Districts.isMsk(district));
    String city = RemaxFields.city(title);
    if (text == null && city == null && district == null && !msk) {
      return null;
    }
    return new Locality(text, city, district, msk ? "MSK" : null, null);
  }

  /** The office's name in the agent sidebar (the link to {@code /reality/<office>/}), or null. */
  private static String officeName(Document doc) {
    for (Element a : doc.select(".pd-sidebar__agent-info a[href]")) {
      String path;
      try {
        path = URI.create(a.attr("href").strip()).getRawPath();
      } catch (IllegalArgumentException e) {
        continue;
      }
      if (path != null && OFFICE_PATH.matcher(path).matches() && !path.contains("/detail")) {
        String name = text(a.selectFirst("strong"));
        if (name != null) {
          return name;
        }
      }
    }
    return null;
  }

  /** The public URL of the listing (its contact form's path, else the final URI) for this ID. */
  private static String canonicalUrl(Document doc, URI finalUri, String id) {
    String form = formPath(doc);
    if (form != null && id.equals(RemaxFields.idFromDetailPath(form))) {
      return RemaxFields.PUBLIC_BASE + form;
    }
    return id.equals(RemaxFields.idFromDetailPath(finalUri.getRawPath()))
        ? RemaxFields.publicUrl(finalUri)
        : null;
  }

  // --- parameter table --------------------------------------------------------------------------

  /** The {@code pd-detail-info__label} → value pairs (label without its colon), in page order. */
  static Map<String, String> params(Document doc) {
    Map<String, String> params = new LinkedHashMap<>();
    for (Element row : doc.select(".pd-detail-info__row")) {
      String label = text(row.selectFirst(".pd-detail-info__label"));
      String value = text(row.selectFirst(".pd-detail-info__value"));
      if (label == null || value == null) {
        continue;
      }
      label = label.endsWith(":") ? label.substring(0, label.length() - 1).strip() : label;
      params.putIfAbsent(label, value);
    }
    return params;
  }

  private static String param(Map<String, String> params, String key) {
    for (Map.Entry<String, String> e : params.entrySet()) {
      if (e.getKey().equalsIgnoreCase(key)) {
        return e.getValue();
      }
    }
    return null;
  }

  // --- description and payload ------------------------------------------------------------------

  /** The description box as plain text: its heading, then the text with its line breaks. */
  static String description(Document doc) {
    Element body = doc.selectFirst(".pd-base-info__content-collapse-inner");
    if (body == null) {
      return null;
    }
    StringBuilder sb = new StringBuilder();
    String heading = text(doc.selectFirst(".pd-base-info__content h4"));
    if (heading != null) {
      sb.append(heading).append("\n\n");
    }
    body.traverse(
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
            if (node instanceof Element e && e.isBlock() && node != body) {
              sb.append("\n\n");
            }
          }
        });
    return TextNormalizer.normalizeMultiline(sb.toString());
  }

  /**
   * Selected property fields for later re-parsing: the titles, the price texts, the listing's own
   * badges and the parameter table. Never the agent sidebar (names, photos, phones, e-mails).
   */
  static String payload(
      Document doc,
      String title,
      String priceText,
      Element ownTags,
      Map<String, String> params,
      boolean sold,
      boolean reserved) {
    ObjectNode root = JSON.createObjectNode();
    root.put("title", title);
    root.put("headline", text(doc.selectFirst(".pd-base-info__content h4")));
    root.put("priceText", priceText);
    root.put("priceTableText", text(doc.selectFirst(".pd-table__value--price")));
    for (Element row : doc.select(".pd-table__row")) {
      String label = text(row.selectFirst(".pd-table__label"));
      if (label != null && label.toLowerCase(Locale.ROOT).startsWith("poznámka k ceně")) {
        root.put("priceNote", truncate(text(row.selectFirst(".pd-table__value"))));
      }
    }
    ArrayNode tags = root.putArray("tags");
    if (ownTags != null) {
      for (Element tag : ownTags.select(".tags__item")) {
        String t = text(tag);
        if (t != null) {
          tags.add(t);
        }
      }
    }
    root.put("sold", sold);
    root.put("reserved", reserved);
    Element map = doc.selectFirst("#listingMap[data-address]");
    root.put("mapAddress", map == null ? null : text(map.attr("data-address")));
    ObjectNode table = root.putObject("params");
    for (Map.Entry<String, String> e : params.entrySet()) {
      table.put(e.getKey(), truncate(e.getValue()));
    }
    String json = JSON.writeValueAsString(root);
    if (json.getBytes(StandardCharsets.UTF_8).length > ListingDetail.MAX_PAYLOAD_BYTES) {
      root.remove("params");
      json = JSON.writeValueAsString(root);
    }
    return json;
  }

  private static String truncate(String s) {
    return s == null || s.length() <= MAX_PARAM_LENGTH
        ? s
        : s.substring(0, MAX_PARAM_LENGTH).strip();
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }

  private static String text(String s) {
    return TextNormalizer.normalizeToNull(s);
  }
}
