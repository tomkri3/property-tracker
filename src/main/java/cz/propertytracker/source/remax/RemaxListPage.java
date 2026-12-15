package cz.propertytracker.source.remax;

import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.TextNormalizer;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One parsed RE/MAX list page ({@code /reality/byty|domy-a-vily/prodej/moravskoslezky-kraj/}).
 *
 * @param siteTotal the header total ("z celkem 144 nalezených"), or null if the page shows none
 * @param rangeEnd the last position the page shows ("Zobrazujeme výsledky 85-105 …" → 105), or null
 * @param hasNext the paginator has a "další" (next) link
 * @param cards the listing cards in page order
 * @param parseErrors cards that could not be parsed and were skipped
 * @param unparsedIds the IDs of skipped cards whose detail URL still gave one (FIX-B: they count as
 *     scanned)
 */
record RemaxListPage(
    Integer siteTotal,
    Integer rangeEnd,
    boolean hasNext,
    List<Card> cards,
    int parseErrors,
    List<String> unparsedIds) {

  private static final Logger log = LoggerFactory.getLogger(RemaxListPage.class);

  private static final Pattern TOTAL = Pattern.compile("z\\s+celkem\\s+(\\d[\\d ]*)");
  private static final Pattern RANGE = Pattern.compile("(\\d[\\d ]*)\\s*-\\s*(\\d[\\d ]*)\\s+z\\s");

  /**
   * One card.
   *
   * @param id the numeric listing ID
   * @param sold the card carries the sold class or badge
   * @param summary what the card shows
   */
  record Card(String id, boolean sold, ListingSummary summary) {}

  /** True if this page is the last one: no "next" link, or it shows the last position. */
  boolean isLast() {
    return !hasNext || (rangeEnd != null && siteTotal != null && rangeEnd >= siteTotal);
  }

  /**
   * Parses a list page.
   *
   * @param html the page
   * @param pageUri where it came from (resolves relative links)
   * @param type the partition's property type
   * @param region the partition's region code (every card of an MSK list is in MSK)
   */
  static RemaxListPage parse(String html, URI pageUri, PropertyType type, String region) {
    Document doc = Jsoup.parse(html, pageUri.toString());
    List<Card> cards = new ArrayList<>();
    List<String> unparsed = new ArrayList<>();
    int errors = 0;
    for (Element item : doc.select("div.pl-items__item[data-url]")) {
      try {
        cards.add(card(item, type, region));
      } catch (RuntimeException e) {
        errors++;
        String id = idOf(item);
        if (id != null) {
          unparsed.add(id);
        }
        log.warn("remax list card skipped page={} error=\"{}\"", pageUri, e.getMessage());
      }
    }
    Element total = doc.selectFirst("div.total");
    String totalText = total == null ? "" : TextNormalizer.normalize(total.text());
    boolean hasNext = doc.selectFirst("ul.pagination a.page-link[title=další][href]") != null;
    return new RemaxListPage(
        number(TOTAL, totalText, 1),
        number(RANGE, totalText, 2),
        hasNext,
        List.copyOf(cards),
        errors,
        List.copyOf(unparsed));
  }

  /** The listing ID of a card's detail URL, or null. */
  private static String idOf(Element item) {
    try {
      return RemaxFields.idFromDetailPath(URI.create(item.attr("data-url").strip()).getRawPath());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static Integer number(Pattern p, String text, int group) {
    Matcher m = p.matcher(text);
    return m.find() ? Integer.valueOf(m.group(group).replace(" ", "")) : null;
  }

  private static Card card(Element item, PropertyType type, String region) {
    URI uri = URI.create(item.attr("data-url").strip());
    String id = RemaxFields.idFromDetailPath(uri.getRawPath());
    if (id == null) {
      throw new IllegalArgumentException("card without a detail URL: " + item.attr("data-url"));
    }
    Element info = item.selectFirst("div.pl-items__item-info");
    String title = text(item.attr("data-title"));
    if (title == null && info != null) {
      title = text(info.selectFirst("h2 strong"));
    }
    if (title == null) {
      throw new IllegalArgumentException("card " + id + " without a title");
    }
    boolean sold =
        item.hasClass("pl-items__item--sold") || item.selectFirst(".tags__item--sold") != null;
    boolean reserved = item.selectFirst(".tags__item--reserved") != null;
    String priceText = info == null ? null : text(info.selectFirst(".pl-items__item-price"));
    if (priceText == null) {
      priceText = text(Jsoup.parse(item.attr("data-price")).text());
    }

    ListingSummary.Builder b =
        ListingSummary.builder(id, RemaxFields.publicUrl(uri), type)
            .title(title)
            .usableAreaM2(type == PropertyType.LAND ? null : RemaxFields.usableArea(title))
            .locality(
                new Locality(
                    info == null ? null : text(info.selectFirst("p")),
                    RemaxFields.city(title),
                    RemaxFields.districtFromDisplayAddress(item.attr("data-display-address")),
                    region,
                    null))
            .location(RemaxFields.gps(item.attr("data-gps")))
            .price(sold ? null : RemaxFields.price(priceText))
            .state(
                sold ? ListingState.SOLD : reserved ? ListingState.RESERVED : ListingState.ACTIVE)
            .agencyRef(
                RemaxFields.agencyRef(info == null ? null : text(info.selectFirst("h2 span"))))
            .sellerKind(SellerKind.AGENCY);
    if (type == PropertyType.FLAT) {
      b.disposition(Dispositions.find(title).orElse(null));
    } else if (type == PropertyType.LAND) {
      // "Prodej pozemku 1500 m², Obec": the kind is only named when it is not the default
      b.landAreaM2(RemaxFields.usableArea(title));
      b.subtype(LandKinds.classify(title).subtype());
    }
    return new Card(id, sold, b.build());
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }

  private static String text(String s) {
    return TextNormalizer.normalizeToNull(s);
  }
}
