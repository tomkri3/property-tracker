package cz.propertytracker.source.common;

import cz.propertytracker.source.DetailResult;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The tracker follows sales only (FIX-B). Adapters reject a rental where the URL's <b>leading offer
 * segment</b> tells ({@code recognize}: idnes {@code /detail/pronajem/…}, bezrealitky {@code
 * <id>-nabidka-pronajem-…}), and otherwise their detail parse checks the page and answers {@link
 * #notASale}: an {@link DetailResult.Error} whose message starts with {@link #NOT_A_SALE}. The
 * watchlist then refuses the URL (HTTP 422) instead of storing it.
 *
 * <p>FIX-D: words later in a slug never decide. bazos and RE/MAX slugs are free text ("prodej bytu
 * … vhodný k pronájmu", or a sale whose seller typed "pronajem-bytu-…"), so for them only the page
 * (title, breadcrumb) tells.
 */
public final class SaleOffer {

  /** Start of the {@link DetailResult.Error} message of a page that is not a sale. */
  public static final String NOT_A_SALE = "not a sale listing";

  /** "pronájem", "podnájem" in any case, with or without diacritics, as a word or slug part. */
  private static final Pattern RENTAL =
      Pattern.compile("(?<![a-z])(?:pronajem|podnajem|pronajmu|pronajmy|rent|rental)(?![a-z])");

  /** Offer words that name a rental: "pronájem", "podnájem", bazos's section "pronajmu". */
  private static final Set<String> RENTAL_OFFERS = Set.of("pronajem", "podnajem", "pronajmu");

  /** The word bezrealitky puts before the offer in a slug ({@code nabidka-prodej-bytu-…}). */
  private static final String OFFER_PREFIX = "nabidka";

  private SaleOffer() {}

  /** The Error of a detail page that is not a sale; {@code evidence} says what showed it. */
  public static DetailResult.Error notASale(String evidence) {
    return new DetailResult.Error(NOT_A_SALE + ": " + evidence, 200);
  }

  /** True if {@code result} is the Error of {@link #notASale}. */
  public static boolean isNotASale(DetailResult result) {
    return result instanceof DetailResult.Error e
        && e.message() != null
        && e.message().startsWith(NOT_A_SALE);
  }

  /**
   * True if {@code text} names a rental anywhere. Only for the first word of a title ("Pronájem
   * bytu …", "Pronajmu …"): a URL or a whole slug must go through {@link #isRentalOffer} or {@link
   * #pathNamesRentalOffer}, which look at the offer segment only.
   */
  public static boolean namesRental(String text) {
    if (text == null || text.isBlank()) {
      return false;
    }
    return RENTAL.matcher(fold(text)).find();
  }

  /** True if {@code word} is a rental offer word ("pronájem", "podnájem", "pronajmu"). */
  public static boolean isRentalOffer(String word) {
    return word != null && RENTAL_OFFERS.contains(fold(word.strip()));
  }

  /**
   * True if a slug's leading offer words name a rental: {@code nabidka-pronajem-…} or {@code
   * nabidka-podnajem-…} (bezrealitky, after the ID). A rental word later in the slug ({@code
   * nabidka-prodej-bytu-vhodny-k-pronajmu}) does not count.
   */
  public static boolean slugNamesRentalOffer(String slug) {
    if (slug == null || slug.isBlank()) {
      return false;
    }
    List<String> words = List.of(fold(slug).split("-"));
    int i = !words.isEmpty() && words.getFirst().matches("[0-9]+") ? 1 : 0;
    return words.size() > i + 1
        && words.get(i).equals(OFFER_PREFIX)
        && RENTAL_OFFERS.contains(words.get(i + 1));
  }

  /**
   * True if a URL path (or URL) has a rental offer segment: a whole segment that is an offer word
   * (idnes {@code /detail/pronajem/…}, bazos {@code /pronajmu/…}, a RE/MAX breadcrumb {@code
   * /reality/byty/pronajem/}), or a segment whose slug starts with one ({@link
   * #slugNamesRentalOffer}: bezrealitky {@code /nemovitosti-byty-domy/<id>-nabidka-pronajem-…}). A
   * free-text slug ({@code pronajem-bytu-…}, {@code prodej-bytu-…-moznost-pronajmu}) never counts.
   */
  public static boolean pathNamesRentalOffer(String path) {
    if (path == null || path.isBlank()) {
      return false;
    }
    String p = path.split("[?#]", 2)[0];
    for (String segment : p.split("/")) {
      if (isRentalOffer(segment) || slugNamesRentalOffer(segment)) {
        return true;
      }
    }
    return false;
  }

  private static String fold(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD)
        .replaceAll("\\p{M}+", "")
        .toLowerCase(Locale.ROOT);
  }
}
