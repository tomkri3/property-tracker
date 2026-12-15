package cz.propertytracker.source.bazos;

import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.common.PriceParser;
import cz.propertytracker.source.common.TextNormalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Field parsing shared by the bazos list cards and detail pages, so that both give the same values
 * for the same ad (a re-crawl after a detail must not flip a value back and forth).
 */
final class BazosFields {

  /** Public origin of every stored bazos URL, whatever base URL the adapter fetches from. */
  static final String PUBLIC_BASE = "https://reality.bazos.cz";

  /** {@code /inzerat/<id>/<slug>.php}; the slug is optional here. */
  static final Pattern DETAIL_PATH = Pattern.compile("/inzerat/([0-9]{1,12})(?:/([^/?#]*))?/?");

  /** Category path of a detail's breadcrumb or of a list: {@code /prodam/byt/}. */
  static final Pattern CATEGORY_PATH = Pattern.compile("/prodam/(byt|dum|pozemek)/");

  /**
   * Asking prices below this are not real (rents, deposits, "1 Kč" placeholders, typos): they are
   * not recorded (a null {@link Price} = not observed, so a stored price is kept) and logged.
   */
  static final long MIN_PLAUSIBLE_CZK = 100_000;

  private static final Pattern DATE =
      Pattern.compile("\\[\\s*(\\d{1,2})\\.\\s?(\\d{1,2})\\.\\s?(\\d{4})\\s*]");
  private static final Pattern POSTCODE = Pattern.compile("^(\\d{3}) ?(\\d{2})$");

  /** A PSČ anywhere in a text ("Frýdek - Místek 739 61", "PSČ 739 61"). */
  private static final Pattern POSTCODE_IN_TEXT =
      Pattern.compile("(?<!\\d)(\\d{3}) ?(\\d{2})(?!\\d)");

  /** A "PSČ" word left at the end of a label. */
  private static final Pattern PSC_SUFFIX =
      Pattern.compile("\\s*PS[ČC]:?$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  private static final Pattern SLUG_SPLIT = Pattern.compile("[^a-z0-9]+");

  /** Slug words that make a flat obvious. */
  private static final Set<String> FLAT_WORDS =
      Set.of("byt", "bytu", "byty", "bytem", "garsonka", "garsonku", "garsoniera", "garsoniery");

  /** Slug words that make a plot obvious. */
  private static final Set<String> LAND_WORDS =
      Set.of("pozemek", "pozemku", "pozemky", "pozemcich", "parcela", "parcely", "parcelu");

  /** Slug words that make a house obvious. */
  private static final Set<String> HOUSE_WORDS =
      Set.of(
          "dum",
          "domu",
          "domy",
          "domek",
          "domecek",
          "rd",
          "rodinny",
          "rodinneho",
          "vila",
          "vilu",
          "vily",
          "chalupa",
          "chalupu",
          "chalupy",
          "chata",
          "chatu",
          "chaty",
          "bungalov",
          "usedlost",
          "statek");

  private static final Logger log = LoggerFactory.getLogger(BazosFields.class);

  private BazosFields() {}

  // --- IDs and URLs ---------------------------------------------------------------------------

  /** The ad ID in a detail path, or null. */
  static String idFromPath(String path) {
    if (path == null) {
      return null;
    }
    Matcher m = DETAIL_PATH.matcher(path);
    return m.find() ? m.group(1) : null;
  }

  /**
   * The public URL for a detail path: {@code https://reality.bazos.cz/inzerat/<id>/x.php}. The slug
   * is the seller's title and can carry a name; bazos serves the ad under any slug.
   */
  static String publicUrl(String path) {
    Matcher m = path == null ? null : DETAIL_PATH.matcher(path);
    if (m == null || !m.find()) {
      return null;
    }
    return PUBLIC_BASE + "/inzerat/" + m.group(1) + "/x.php";
  }

  /**
   * FLAT, HOUSE or LAND when the slug says so ("prodej-bytu-…", "domecek-u-potoka"), else UNKNOWN.
   */
  static PropertyType typeFromSlug(String slug) {
    if (slug == null) {
      return PropertyType.UNKNOWN;
    }
    List<String> words = List.of(SLUG_SPLIT.split(slug.toLowerCase(Locale.ROOT)));
    boolean flat = words.stream().anyMatch(FLAT_WORDS::contains);
    boolean house = words.stream().anyMatch(HOUSE_WORDS::contains);
    boolean land = words.stream().anyMatch(LAND_WORDS::contains);
    if (flat == house && (flat || !land)) {
      return PropertyType.UNKNOWN; // both or neither of the flat and house words, and no plot word
    }
    // a flat or house word wins over a plot word ("rodinny-dum-s-pozemkem"); a plot only alone
    return flat ? PropertyType.FLAT : house ? PropertyType.HOUSE : PropertyType.LAND;
  }

  /** FLAT for {@code /prodam/byt/}, HOUSE for {@code /prodam/dum/}, LAND for pozemek, else null. */
  static PropertyType typeFromCategory(String href) {
    Matcher m = href == null ? null : CATEGORY_PATH.matcher(href);
    if (m == null || !m.find()) {
      return null;
    }
    return switch (m.group(1)) {
      case "byt" -> PropertyType.FLAT;
      case "pozemek" -> PropertyType.LAND;
      default -> PropertyType.HOUSE;
    };
  }

  // --- prices -----------------------------------------------------------------------------------

  /**
   * A shown price: digits → {@link Price#of} (below {@link #MIN_PLAUSIBLE_CZK}: null, logged); a
   * text without digits ("Dohodou", "V textu", "Nabídněte", "Zdarma") → {@link Price#onRequest}
   * with the text as note; no text → null.
   */
  static Price price(String raw, String id) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    OptionalLong czk = PriceParser.amount(s);
    if (czk.isPresent()) {
      if (czk.getAsLong() < MIN_PLAUSIBLE_CZK) {
        log.info("bazos id={} implausible price {} Kč: not recorded", id, czk.getAsLong());
        return null;
      }
      return Price.of(czk.getAsLong());
    }
    return Price.onRequest(
        s.length() <= PriceParser.MAX_NOTE_LENGTH
            ? s
            : s.substring(0, PriceParser.MAX_NOTE_LENGTH).strip());
  }

  // --- dates ------------------------------------------------------------------------------------

  /** The {@code [d.m. yyyy]} date of a card or detail header, or null. */
  static LocalDate date(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = DATE.matcher(text);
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

  // --- locality ---------------------------------------------------------------------------------

  /**
   * The label and PSČ of a location cell: "Frýdek - Místek" + "73961" (either may be null).
   *
   * <p>{@link #readable()} (FIX-B): the cell names a place the registry can judge, a PSČ or an
   * okres label. An unreadable cell ("Lokalita neuvedena", a markup change that hides the PSČ) is
   * not the same as "not in MSK": the crawl counts it as a parse error.
   */
  record Place(String label, String postcode) {
    boolean readable() {
      return postcode != null || PostcodeRegistry.okresFromLabel(label).isPresent();
    }
  }

  /**
   * The okres label and the PSČ of a list card's {@code div.inzeratylok} ("Frýdek - Místek<br>
   * 739 61"). If no child is a bare PSČ (the {@code <br>} gone, a "PSČ" prefix), the first PSČ in
   * the cell's text counts and the label is the text before it.
   */
  static Place place(Element lok) {
    if (lok == null) {
      return new Place(null, null);
    }
    String label = null;
    String postcode = null;
    for (Node n : lok.childNodes()) {
      String t =
          n instanceof TextNode tn
              ? TextNormalizer.normalizeToNull(tn.text())
              : n instanceof Element e ? TextNormalizer.normalizeToNull(e.text()) : null;
      if (t == null) {
        continue;
      }
      Matcher m = POSTCODE.matcher(t);
      if (m.matches()) {
        postcode = m.group(1) + m.group(2);
      } else if (label == null) {
        label = t;
      }
    }
    if (postcode == null) {
      String all = TextNormalizer.normalizeToNull(lok.text());
      Matcher m = all == null ? null : POSTCODE_IN_TEXT.matcher(all);
      if (m != null && m.find()) {
        postcode = m.group(1) + m.group(2);
        label = TextNormalizer.normalizeToNull(all.substring(0, m.start()));
        if (label != null) {
          label = TextNormalizer.normalizeToNull(PSC_SUFFIX.matcher(label).replaceAll(""));
        }
      }
    }
    return new Place(label, postcode);
  }

  /** The PSČ of a text ("739 61"), five digits, or null. */
  static String postcode(String text) {
    String t = TextNormalizer.normalizeToNull(text);
    if (t == null) {
      return null;
    }
    Matcher m = POSTCODE.matcher(t);
    return m.matches() ? m.group(1) + m.group(2) : null;
  }

  /**
   * The locality of a place: text = the label as shown, district = the okres of PSČ and label, city
   * = the PSČ's municipality when it covers exactly one, region MSK if the registry says so.
   */
  static Locality locality(Place place, PostcodeRegistry registry) {
    if (place.label() == null && place.postcode() == null) {
      return null;
    }
    boolean msk = registry.isMsk(place.postcode(), place.label());
    return new Locality(
        place.label(),
        registry.municipality(place.postcode()).orElse(null),
        registry.okres(place.postcode(), place.label()).orElse(null),
        msk ? "MSK" : null,
        PostcodeRegistry.normalize(place.postcode()));
  }
}
