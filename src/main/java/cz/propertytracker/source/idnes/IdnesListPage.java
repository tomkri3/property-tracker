package cz.propertytracker.source.idnes;

import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.TextNormalizer;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One parsed idnes list page ({@code /s/prodej/byty|domy/moravskoslezsky-kraj/?page=N}).
 *
 * @param siteTotal the header total ("1 697 inzerátů"), or null if the page shows none
 * @param hasNext the page has an {@code a.paging__item.next} link
 * @param cards the listing cards in page order, the "Tip regionu" card included
 * @param parseErrors cards that could not be parsed and were skipped
 */
record IdnesListPage(Integer siteTotal, boolean hasNext, List<Card> cards, int parseErrors) {

  private static final Logger log = LoggerFactory.getLogger(IdnesListPage.class);

  private static final Pattern TOTAL = Pattern.compile("(\\d{1,3}(?: \\d{3})+|\\d+) inzerát");
  private static final Pattern ACCOUNT = Pattern.compile("account\\.([0-9A-Za-z]+)");

  /**
   * One card.
   *
   * @param id the listing ID
   * @param tip the card carries the "Tip regionu" badge (it repeats a regular listing)
   * @param summary what the card shows
   */
  record Card(String id, boolean tip, ListingSummary summary) {}

  /**
   * Parses a list page.
   *
   * @param html the page
   * @param pageUri where it came from (resolves relative links)
   * @param type the partition's property type
   * @param pseudonymize {@code CrawlContext.pseudonymize}, for the advertiser account
   */
  static IdnesListPage parse(
      String html, URI pageUri, PropertyType type, UnaryOperator<String> pseudonymize) {
    Document doc = Jsoup.parse(html, pageUri.toString());
    List<Card> cards = new ArrayList<>();
    int errors = 0;
    for (Element item : doc.select("div.c-products__item")) {
      if (item.hasClass("c-products__item-advertisment")) {
        continue;
      }
      try {
        cards.add(card(item, type, pseudonymize));
      } catch (RuntimeException e) {
        errors++;
        log.warn("idnes list card skipped page={} error=\"{}\"", pageUri, e.getMessage());
      }
    }
    boolean hasNext = doc.selectFirst("a.paging__item.next") != null;
    return new IdnesListPage(siteTotal(doc), hasNext, List.copyOf(cards), errors);
  }

  private static Integer siteTotal(Document doc) {
    for (Element p : doc.select("div.c-products p")) {
      String text = TextNormalizer.normalize(p.text());
      if (text.length() > 40) {
        continue;
      }
      Matcher m = TOTAL.matcher(text);
      if (m.find()) {
        return Integer.parseInt(m.group(1).replace(" ", ""));
      }
    }
    return null;
  }

  private static Card card(Element item, PropertyType type, UnaryOperator<String> pseudonymize) {
    Element link = item.selectFirst("a.c-products__link[href]");
    if (link == null) {
      throw new IllegalArgumentException("card without a.c-products__link");
    }
    String href = link.absUrl("href");
    URI uri = URI.create(href.isEmpty() ? link.attr("href") : href);
    String id = IdnesFields.idFromDetailPath(uri.getRawPath());
    if (id == null) {
      throw new IllegalArgumentException("card link without a listing ID: " + uri.getRawPath());
    }
    boolean tip = item.selectFirst("span.badges-tip__item") != null;
    String rawTitle = text(item.selectFirst("h2.c-products__title"));
    boolean reserved =
        item.select("span.badges__item").stream()
            .map(b -> TextNormalizer.normalize(b.text()).toLowerCase(Locale.ROOT))
            .anyMatch(b -> b.startsWith("rezervov"));
    String agency = AgencyNames.companyOrNull(link.attr("data-brand"));
    String account = account(item);

    ListingSummary.Builder b =
        ListingSummary.builder(id, IdnesFields.publicUrl(uri), type)
            .title(IdnesFields.title(rawTitle))
            .usableAreaM2(type == PropertyType.LAND ? null : IdnesFields.usableArea(rawTitle))
            .locality(IdnesFields.locality(text(item.selectFirst("p.c-products__info")), "MSK"))
            .price(IdnesFields.price(text(item.selectFirst("p.c-products__price strong"))))
            .state(reserved ? ListingState.RESERVED : ListingState.ACTIVE)
            .agencyName(agency)
            .sellerKind(agency != null ? SellerKind.AGENCY : null)
            .sellerGroupHash(account == null ? null : pseudonymize.apply(account))
            .sourceCreatedAt(IdnesFields.createdAt(id));
    if (type == PropertyType.FLAT) {
      b.disposition(Dispositions.find(rawTitle).orElse(null));
    } else if (type == PropertyType.LAND) {
      // the list is the site's building-plot category; a card that names another kind is marked
      b.landAreaM2(IdnesFields.plotArea(rawTitle));
      b.subtype(
          LandKinds.classify(rawTitle) == LandKinds.Kind.OTHER
              ? LandKinds.SUBTYPE_OTHER
              : LandKinds.SUBTYPE_BUILDING);
    } else {
      b.landAreaM2(IdnesFields.landArea(rawTitle));
      if (IdnesFields.isChata(rawTitle)) {
        b.subtype(IdnesFields.SUBTYPE_CHATA);
      }
    }
    return new Card(id, tip, b.build());
  }

  /** The advertiser account ID from the card's {@code stat.count(…)} calls, or null. */
  private static String account(Element item) {
    Matcher m = ACCOUNT.matcher(item.select("a.c-products__link").attr("onclick"));
    if (m.find()) {
      return m.group(1);
    }
    for (Element script : item.select("script")) {
      Matcher s = ACCOUNT.matcher(script.data());
      if (s.find()) {
        return s.group(1);
      }
    }
    return null;
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }
}
