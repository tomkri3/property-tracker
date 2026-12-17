package cz.propertytracker.source.bazos;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.SaleOffer;
import cz.propertytracker.source.common.TextNormalizer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Classifies a bazos detail response (HTTP 200 or 404) for {@link BazosAdapter#fetchDetail}.
 *
 * <ul>
 *   <li>A page with {@code h1.nadpisdetail} for the ref's ID is the ad: {@link
 *       DetailResult.Active}, also when it came with HTTP 404 (a wrong slug still renders the ad;
 *       the {@code <link rel="canonical">} gives the right URL).
 *   <li>A 404 without the ad is {@link DetailResult.NotFound} ({@code http_404}).
 *   <li>A 200 without the ad, or an ad with another ID, is an {@link DetailResult.Error}.
 * </ul>
 *
 * Fields: the description ({@code div.popisdetail}), the approximate GPS of the Google Maps link,
 * PSČ and okres label, price, seller (as for cards, with the full description), {@code
 * X-Robots-Tag: unavailable_after} as {@code expiresAt}; {@code Last-Modified} goes in the payload.
 * Floors are free text only on bazos (the lifecycle reads the description).
 */
final class BazosDetailPage {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Pattern EDIT_ID = Pattern.compile("odeslatakci\\('(?:edit|spam)','(\\d+)'");
  private static final Pattern AD_NUMBER = Pattern.compile("Inzerát č\\.\\s*(\\d+)");
  private static final Pattern MAPS =
      Pattern.compile("(?:place/|@|[?&]q=|[?&]ll=)(-?\\d{1,3}\\.\\d+),\\s*(-?\\d{1,3}\\.\\d+)");
  private static final Pattern RFC_1123_PREFIX =
      Pattern.compile(
          "^((?:[A-Za-z]{3},\\s*)?\\d{1,2} [A-Za-z]{3} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT)");
  private static final Pattern VIEWS = Pattern.compile("(\\d[\\d ]*)");

  private BazosDetailPage() {}

  static DetailResult parse(
      HttpResponse r,
      ListingRef ref,
      PostcodeRegistry registry,
      UnaryOperator<String> pseudonymize) {
    Document doc = Jsoup.parse(r.text(), r.finalUri().toString());
    Element h1 = doc.selectFirst("h1.nadpisdetail");
    if (h1 == null) {
      return r.status() == 404
          ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
          : new DetailResult.Error("not a bazos ad page (no h1.nadpisdetail)", r.status());
    }
    String pageId = pageId(doc);
    if (pageId == null || !pageId.equals(ref.externalId())) {
      return new DetailResult.Error("detail page shows ad " + pageId, r.status());
    }
    String notSale = notASaleEvidence(doc, h1);
    if (notSale != null) {
      return SaleOffer.notASale(notSale); // FIX-B: a watched URL does not tell the offer
    }
    try {
      return new DetailResult.Active(detail(doc, h1, r, ref, registry, pseudonymize));
    } catch (RuntimeException e) {
      return new DetailResult.Error("detail parse failed: " + e.getMessage(), r.status());
    }
  }

  private static ListingDetail detail(
      Document doc,
      Element h1,
      HttpResponse r,
      ListingRef ref,
      PostcodeRegistry registry,
      UnaryOperator<String> pseudonymize) {
    String id = ref.externalId();
    PropertyType type = type(doc, ref.type());
    String rawTitle = text(h1);
    String rawDescription = description(doc);
    Map<String, Element> rows = rows(doc);

    Element locationCell = rows.get("lokalita");
    BazosFields.Place place = place(locationCell);
    GeoPoint location = location(locationCell != null ? locationCell : doc);
    String priceText = text(rows.get("cena"));

    BazosSeller seller = BazosSeller.find(doc.selectFirst("td.listadvlevo"));
    if (seller == null) {
      seller = BazosSeller.find(doc.selectFirst("div.maincontent"));
    }
    UnaryOperator<String> redact = seller == null ? UnaryOperator.identity() : seller.redactor();
    String oneLine = TextNormalizer.normalizeToNull(rawDescription);
    String agencyRef = BazosText.agencyRef(rawTitle, oneLine);
    String classified = BazosText.join(rawTitle, oneLine);
    SellerKind kind =
        seller == null
            ? BazosSeller.classify(null, classified, agencyRef)
            : seller.kind(classified, agencyRef);
    boolean plot = type == PropertyType.LAND;
    BazosText.Extracted x =
        plot
            ? new BazosText.Extracted(null, null, BazosText.plotArea(rawTitle, oneLine))
            : BazosText.extract(rawTitle, oneLine, type == PropertyType.HOUSE);
    String groupId = seller == null ? null : seller.groupId();

    Instant lastModified = httpDate(r.header("Last-Modified").orElse(null));
    Instant unavailableAfter = unavailableAfter(r);
    String canonical = canonicalUrl(doc, id);
    String url = canonical != null ? canonical : ref.url();

    ListingSummary fields =
        ListingSummary.builder(id, url, type)
            .title(redact.apply(rawTitle))
            .subtype(plot ? LandKinds.classify(rawTitle).subtype() : null)
            .disposition(x.disposition())
            .usableAreaM2(x.usableAreaM2())
            .landAreaM2(x.landAreaM2())
            .locality(BazosFields.locality(place, registry))
            .location(location)
            .price(BazosFields.price(priceText, id))
            .agencyName(seller == null ? null : seller.agencyName())
            .agencyRef(kind == SellerKind.PRIVATE ? null : agencyRef)
            .sellerKind(kind)
            .sellerGroupHash(groupId == null ? null : pseudonymize.apply(groupId))
            .expiresAt(unavailableAfter)
            .build();

    Element meta = doc.selectFirst("div.inzeratydetnadpis span.velikost10");
    Element top = meta == null ? null : meta.selectFirst("span.ztop");
    ObjectNode payload = JSON.createObjectNode();
    payload.put("category", type == PropertyType.UNKNOWN ? null : type.name());
    payload.put("httpStatus", r.status());
    payload.put("dateShown", dateString(BazosFields.date(meta == null ? null : meta.text())));
    payload.put("top", top != null);
    payload.put("topInfo", top == null ? null : TextNormalizer.normalizeToNull(top.attr("title")));
    payload.put("priceText", priceText);
    payload.put("locationLabel", place.label());
    payload.put("postcode", place.postcode());
    payload.put("lat", location == null ? null : location.lat());
    payload.put("lon", location == null ? null : location.lon());
    payload.put("views", views(text(rows.get("vidělo"))));
    payload.put("lastModified", lastModified == null ? null : lastModified.toString());
    payload.put("unavailableAfter", unavailableAfter == null ? null : unavailableAfter.toString());
    String json = JSON.writeValueAsString(payload);
    if (json.getBytes(StandardCharsets.UTF_8).length > ListingDetail.MAX_PAYLOAD_BYTES) {
      json = null;
    }

    String description = redact.apply(rawDescription);
    return new ListingDetail(
        fields,
        null,
        null,
        null,
        description,
        json,
        canonical != null && !canonical.equals(ref.url()) ? canonical : null,
        BuildingFeatureExtractor.fromText(fields.title(), description));
  }

  // --- identity ---------------------------------------------------------------------------------

  /** The ad ID the page is about: canonical link, breadcrumb "Inzerát č. N" or its action links. */
  static String pageId(Document doc) {
    Element link = doc.selectFirst("link[rel=canonical][href]");
    if (link != null) {
      String id = BazosFields.idFromPath(path(link.attr("href")));
      if (id != null) {
        return id;
      }
    }
    Element crumbs = doc.selectFirst("div.drobky");
    if (crumbs != null) {
      Matcher m = AD_NUMBER.matcher(TextNormalizer.normalize(crumbs.text()));
      if (m.find()) {
        return m.group(1);
      }
    }
    Element actions = doc.selectFirst("div.inzeratydetdel [onclick]");
    if (actions != null) {
      Matcher m = EDIT_ID.matcher(actions.attr("onclick"));
      if (m.find()) {
        return m.group(1);
      }
    }
    return null;
  }

  /** The public URL of the canonical link if it names this ID, else null. */
  private static String canonicalUrl(Document doc, String id) {
    Element link = doc.selectFirst("link[rel=canonical][href]");
    if (link == null) {
      return null;
    }
    String path = path(link.attr("href"));
    return id.equals(BazosFields.idFromPath(path)) ? BazosFields.publicUrl(path) : null;
  }

  private static String path(String href) {
    try {
      return URI.create(href.strip()).getRawPath();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** The offer section of a bazos path: {@code /prodam/}, {@code /pronajmu/}, {@code /koupim/} … */
  private static final Pattern OFFER_SECTION =
      Pattern.compile("^/(prodam|pronajmu|koupim|hledam|poptavam|vymenim|daruji)(?:/|$)");

  /**
   * Why the ad is no sale, or null (FIX-B): a breadcrumb in another offer section than {@code
   * /prodam/} ("Pronájem", "Koupím"), or a title that starts with "Pronajmu" / "Pronájem".
   */
  private static String notASaleEvidence(Document doc, Element h1) {
    Element crumbs = doc.selectFirst("div.drobky");
    if (crumbs != null) {
      for (Element a : crumbs.select("a[href]")) {
        String p = path(a.attr("href"));
        Matcher m = p == null ? null : OFFER_SECTION.matcher(p);
        if (m != null && m.find() && !m.group(1).equals("prodam")) {
          return "bazos section /" + m.group(1) + "/";
        }
      }
    }
    String title = text(h1);
    if (title != null && SaleOffer.namesRental(title.split("\\s+", 2)[0])) {
      return "bazos title " + title;
    }
    return null;
  }

  /** The breadcrumb's category ({@code /prodam/byt/}, {@code /prodam/dum/}), else the ref's. */
  private static PropertyType type(Document doc, PropertyType fallback) {
    Element crumbs = doc.selectFirst("div.drobky");
    if (crumbs != null) {
      for (Element a : crumbs.select("a[href]")) {
        PropertyType t = BazosFields.typeFromCategory(a.attr("href"));
        if (t != null) {
          return t;
        }
      }
    }
    return fallback == null ? PropertyType.UNKNOWN : fallback;
  }

  // --- the seller and location table ------------------------------------------------------------

  /**
   * The rows of the left table ({@code td.listadvlevo}): "jméno", "telefon", "lokalita", "vidělo",
   * "cena" → the value cell (the row's last cell).
   */
  private static Map<String, Element> rows(Document doc) {
    Map<String, Element> rows = new LinkedHashMap<>();
    Element left = doc.selectFirst("td.listadvlevo");
    if (left == null) {
      return rows;
    }
    for (Element tr : left.select("tr")) {
      List<Element> cells = tr.children().stream().filter(c -> c.nameIs("td")).toList();
      if (cells.size() < 2) {
        continue;
      }
      String key = text(cells.getFirst());
      if (key == null) {
        continue;
      }
      key = key.replace(":", "").strip().toLowerCase(Locale.ROOT);
      rows.putIfAbsent(key, cells.getLast());
    }
    return rows;
  }

  /** PSČ (the Maps link text, "739 61") and okres label (the other link) of the location cell. */
  private static BazosFields.Place place(Element cell) {
    if (cell == null) {
      return new BazosFields.Place(null, null);
    }
    String label = null;
    String postcode = null;
    for (Element a : cell.select("a")) {
      String t = text(a);
      String psc = BazosFields.postcode(t);
      if (psc != null && postcode == null) {
        postcode = psc;
      } else if (t != null && label == null) {
        label = t;
      }
    }
    if (label == null && postcode == null) {
      return BazosFields.place(cell);
    }
    return new BazosFields.Place(label, postcode);
  }

  /** The approximate point of the Google Maps link ("Přibližná lokalita"), or null. */
  static GeoPoint location(Element scope) {
    for (Element a : scope.select("a[href*=google.][href*=/maps]")) {
      Matcher m = MAPS.matcher(a.attr("href"));
      if (!m.find()) {
        continue;
      }
      try {
        double lat = Double.parseDouble(m.group(1));
        double lon = Double.parseDouble(m.group(2));
        if (lat == 0 && lon == 0) {
          return null;
        }
        return new GeoPoint(lat, lon);
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
    return null;
  }

  private static Integer views(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = VIEWS.matcher(text);
    if (!m.find()) {
      return null;
    }
    try {
      return Integer.valueOf(m.group(1).replace(" ", ""));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  // --- description ------------------------------------------------------------------------------

  /** {@code div.popisdetail} as plain text with its line breaks. */
  static String description(Document doc) {
    Element desc = doc.selectFirst("div.popisdetail");
    if (desc == null) {
      return null;
    }
    StringBuilder sb = new StringBuilder();
    desc.traverse(
        new NodeVisitor() {
          @Override
          public void head(Node node, int depth) {
            if (node instanceof TextNode t) {
              sb.append(t.getWholeText().replace('\n', ' ').replace('\r', ' '));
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

  // --- headers ----------------------------------------------------------------------------------

  /**
   * {@code X-Robots-Tag: unavailable_after: Fri, 05 Feb 2027 05:11:45 GMT} (posting or renewal + 60
   * days), or null.
   */
  static Instant unavailableAfter(HttpResponse r) {
    List<String> values = r.headers().get("X-Robots-Tag");
    if (values == null) {
      return null;
    }
    for (String v : values) {
      int at = v == null ? -1 : v.toLowerCase(Locale.ROOT).indexOf("unavailable_after");
      if (at < 0) {
        continue;
      }
      String rest = v.substring(at + "unavailable_after".length()).replaceFirst("^\\s*:\\s*", "");
      Instant i = httpDate(rest);
      if (i != null) {
        return i;
      }
    }
    return null;
  }

  /** An RFC 1123 date ("Mon, 07 Dec 2026 05:15:07 GMT") or an ISO 8601 date-time, or null. */
  static Instant httpDate(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String s = raw.strip();
    try {
      return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
    } catch (DateTimeException e) {
      // try ISO and a value followed by more directives
    }
    try {
      return OffsetDateTime.parse(s).toInstant();
    } catch (DateTimeException e) {
      // fall through
    }
    Matcher m = RFC_1123_PREFIX.matcher(s);
    if (m.find()) {
      try {
        return ZonedDateTime.parse(m.group(1), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      } catch (DateTimeException e) {
        return null;
      }
    }
    return null;
  }

  private static String dateString(LocalDate d) {
    return d == null ? null : d.toString();
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }
}
