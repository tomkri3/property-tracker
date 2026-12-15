package cz.propertytracker.source.bazos;

import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.LandKinds;
import cz.propertytracker.source.common.TextNormalizer;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One parsed bazos list page ({@code /prodam/byt|dum/<offset>/}): the whole country, 40 cards per
 * page, the active TOP ads first.
 *
 * @param siteTotal the national total of the header ("Zobrazeno 1-40 inzerátů z 9 144"), or null
 * @param rangeStart the first position the header shows (offset + 1), or null
 * @param cards every card in page order
 * @param parseErrors cards that could not be parsed and were skipped
 */
record BazosListPage(Integer siteTotal, Integer rangeStart, List<Card> cards, int parseErrors) {

  private static final Logger log = LoggerFactory.getLogger(BazosListPage.class);

  private static final String NUM = "(\\d{1,3}(?: \\d{3})+|\\d+)";
  private static final Pattern HEADER =
      Pattern.compile("Zobrazeno\\s+" + NUM + "\\s*-\\s*" + NUM + "\\s+inzerát\\S*\\s+z\\s+" + NUM);

  /**
   * One card.
   *
   * @param id the ad ID
   * @param top the card carries a TOP badge ({@code span.ztop}; active TOP ads lead the list, an
   *     expired TOP badge can remain on a card further down)
   * @param date the {@code [d.m. yyyy]} date: posting or renewal, for TOP ads the last TOP bump
   * @param msk the ad is in Moravskoslezský kraj (PSČ, see {@link PostcodeRegistry#isMsk})
   * @param summary what the card shows; only built for MSK cards, else null
   * @param placeReadable the location cell names a PSČ or an okres (FIX-B): an unreadable one is
   *     "unknown", not "outside MSK", and the crawl counts it as a parse error
   */
  record Card(
      String id,
      boolean top,
      LocalDate date,
      boolean msk,
      ListingSummary summary,
      boolean placeReadable) {}

  /** Cards whose location cell could not be read (FIX-B). */
  int unreadablePlaces() {
    return (int) cards.stream().filter(c -> !c.placeReadable()).count();
  }

  /**
   * Parses a list page.
   *
   * @param html the page
   * @param pageUri where it came from (resolves relative links)
   * @param type the partition's property type
   * @param registry the PSČ table
   * @param pseudonymize {@code CrawlContext.pseudonymize}, for the seller's phone or user ID
   */
  static BazosListPage parse(
      String html,
      URI pageUri,
      PropertyType type,
      PostcodeRegistry registry,
      UnaryOperator<String> pseudonymize) {
    Document doc = Jsoup.parse(html, pageUri.toString());
    List<Card> cards = new ArrayList<>();
    int errors = 0;
    for (Element item : doc.select("div.inzeraty.inzeratyflex")) {
      try {
        cards.add(card(item, type, registry, pseudonymize));
      } catch (RuntimeException e) {
        errors++;
        log.warn("bazos list card skipped page={} error=\"{}\"", pageUri, e.getMessage());
      }
    }
    Matcher h = header(doc);
    Integer total = h == null ? null : number(h.group(3));
    Integer start = h == null ? null : number(h.group(1));
    return new BazosListPage(total, start, List.copyOf(cards), errors);
  }

  private static Matcher header(Document doc) {
    for (Element e : doc.select("div.listainzerat div.inzeratynadpis")) {
      Matcher m = HEADER.matcher(TextNormalizer.normalize(e.text()));
      if (m.find()) {
        return m;
      }
    }
    return null;
  }

  private static Integer number(String digits) {
    return Integer.valueOf(digits.replace(" ", ""));
  }

  private static Card card(
      Element item,
      PropertyType type,
      PostcodeRegistry registry,
      UnaryOperator<String> pseudonymize) {
    Element link = item.selectFirst("h2.nadpis a[href]");
    if (link == null) {
      link = item.selectFirst("a[href*=/inzerat/]");
    }
    if (link == null) {
      throw new IllegalArgumentException("card without a link to /inzerat/");
    }
    String path =
        URI.create(link.absUrl("href").isEmpty() ? link.attr("href") : link.absUrl("href"))
            .getRawPath();
    String id = BazosFields.idFromPath(path);
    if (id == null) {
      throw new IllegalArgumentException("card link without an ad ID: " + path);
    }
    Element meta = item.selectFirst("span.velikost10");
    boolean top = item.selectFirst("span.ztop") != null;
    LocalDate date = BazosFields.date(meta == null ? null : meta.text());
    BazosFields.Place place = BazosFields.place(item.selectFirst("div.inzeratylok"));
    boolean msk = registry.isMsk(place.postcode(), place.label());
    if (!msk) {
      return new Card(id, top, date, false, null, place.readable());
    }

    String rawTitle = text(item.selectFirst("h2.nadpis"));
    String rawSnippet = text(item.selectFirst("div.popis"));
    BazosSeller seller = BazosSeller.find(item);
    UnaryOperator<String> redact = seller == null ? UnaryOperator.identity() : seller.redactor();
    String agencyRef = BazosText.agencyRef(rawTitle, rawSnippet);
    String classified = BazosText.join(rawTitle, rawSnippet);
    SellerKind kind =
        seller == null
            ? BazosSeller.classify(null, classified, agencyRef)
            : seller.kind(classified, agencyRef);
    boolean plot = type == PropertyType.LAND;
    BazosText.Extracted x =
        plot
            ? new BazosText.Extracted(null, null, BazosText.plotArea(rawTitle, rawSnippet))
            : BazosText.extract(rawTitle, rawSnippet, type == PropertyType.HOUSE);
    String groupId = seller == null ? null : seller.groupId();

    ListingSummary summary =
        ListingSummary.builder(id, BazosFields.publicUrl(path), type)
            .title(redact.apply(rawTitle))
            .subtype(plot ? LandKinds.classify(rawTitle).subtype() : null)
            .disposition(x.disposition())
            .usableAreaM2(x.usableAreaM2())
            .landAreaM2(x.landAreaM2())
            .locality(BazosFields.locality(place, registry))
            .price(BazosFields.price(text(item.selectFirst("div.inzeratycena")), id))
            .agencyName(seller == null ? null : seller.agencyName())
            .agencyRef(kind == SellerKind.PRIVATE ? null : agencyRef)
            .sellerKind(kind)
            .sellerGroupHash(groupId == null ? null : pseudonymize.apply(groupId))
            .build();
    return new Card(id, top, date, true, summary, true);
  }

  private static String text(Element e) {
    return e == null ? null : TextNormalizer.normalizeToNull(e.text());
  }
}
