package cz.propertytracker.source.bazos;

import cz.propertytracker.geo.PostcodeRegistry;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.source.common.TextNormalizer;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.nodes.Element;

/**
 * The seller of a bazos ad, from {@code odeslatakci('rating','<user_id>','<phone_id>','<label>')}
 * (docs/PLAN.md §10.4).
 *
 * <p><b>The label never leaves this class.</b> It is often a private person's name. It is used only
 * transiently: to classify the seller ({@link #kind}), to keep a company name through {@link
 * AgencyNames#companyOrNull} and to {@link #redact} the person's name out of the ad's free text.
 * {@link #toString()} never shows it. The IDs leave only as {@code pseudonymize(…)} hashes.
 */
final class BazosSeller {

  private static final Pattern RATING =
      Pattern.compile(
          "odeslatakci\\(\\s*'rating'\\s*,\\s*'(\\d*)'\\s*,\\s*'(\\d*)'\\s*,\\s*'((?:[^'\\\\]|\\\\.)*)'");
  private static final Pattern ESCAPE = Pattern.compile("\\\\(.)");

  /** Placeholder for a redacted name. */
  static final String NAME_PLACEHOLDER = "[jméno]";

  private static final Pattern WORD = Pattern.compile("[\\p{L}][\\p{L}'’-]*");

  /** Label words that are listing vocabulary, never redacted out of the text. */
  private static final Set<String> COMMON_WORDS =
      Set.of(
          "prodej",
          "prodám",
          "prodam",
          "prodávám",
          "byt",
          "byty",
          "dům",
          "dum",
          "domy",
          "domek",
          "chata",
          "chalupa",
          "majitel",
          "majitelka",
          "vlastník",
          "pozemek",
          "nemovitost",
          "nemovitosti",
          "reality",
          "realitka",
          "inzerent",
          "bydlení",
          "investice",
          "nabídka");

  private final String userId;
  private final String phoneId;
  private final String label;

  private BazosSeller(String userId, String phoneId, String label) {
    this.userId = userId;
    this.phoneId = phoneId;
    this.label = label;
  }

  /** The first rating call in {@code scope}'s {@code onclick} attributes, or null. */
  static BazosSeller find(Element scope) {
    if (scope == null) {
      return null;
    }
    for (Element e : scope.select("[onclick]")) {
      BazosSeller s = parse(e.attr("onclick"));
      if (s != null) {
        return s;
      }
    }
    return null;
  }

  /** The seller of a rating call ({@code odeslatakci('rating',…)}), or null. */
  static BazosSeller parse(String js) {
    if (js == null) {
      return null;
    }
    Matcher m = RATING.matcher(js);
    if (!m.find()) {
      return null;
    }
    String label =
        TextNormalizer.normalizeToNull(formDecoded(ESCAPE.matcher(m.group(3)).replaceAll("$1")));
    return new BazosSeller(m.group(1), m.group(2), label);
  }

  /**
   * The live site form-encodes the label ({@code Jan+Nov%C3%A1k+-+XY%2C+s.r.o.}; the scrubbed
   * fixtures lost that). Decoded before any use, else {@link AgencyNames#companyOrNull} cannot
   * split off the person and the name patterns of {@link #redact} miss. A label that is not valid
   * form encoding is kept as it is.
   */
  private static String formDecoded(String label) {
    if (label.indexOf('%') < 0 && label.indexOf('+') < 0) {
      return label;
    }
    try {
      return URLDecoder.decode(label, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return label;
    }
  }

  /**
   * The raw ID that groups a seller's ads, to be pseudonymised: the phone ID (one agency used 21
   * user IDs but one phone ID), else {@code "user:" + user_id} (prefixed so that it can never
   * collide with a phone ID); null if both are 0 or missing.
   */
  String groupId() {
    if (isId(phoneId)) {
      return phoneId;
    }
    return isId(userId) ? "user:" + userId : null;
  }

  /** The agency name to store: {@link AgencyNames#companyOrNull} of the label. */
  String agencyName() {
    return AgencyNames.companyOrNull(label);
  }

  /**
   * AGENCY if the label matches the agency regex or names a company; else PRIVATE if the text has a
   * private-seller signal ("bez RK", "RK nevolat", "přímý majitel"); else AGENCY if the text
   * matches the agency regex, says "provize" or carries an agency reference; else UNKNOWN. The
   * private signals are checked before the text's agency words because they contain them ("bez
   * RK").
   *
   * @param text title and snippet or description, unredacted
   * @param agencyRef the reference found in the text, or null
   */
  SellerKind kind(String text, String agencyRef) {
    return classify(label, text, agencyRef);
  }

  /** {@link #kind} for a seller without a rating call (label null). */
  static SellerKind classify(String label, String text, String agencyRef) {
    if (BazosText.agencyWords(label) || AgencyNames.companyOrNull(label) != null) {
      return SellerKind.AGENCY;
    }
    if (BazosText.privateSignals(text)) {
      return SellerKind.PRIVATE;
    }
    if (BazosText.agencyWords(text) || BazosText.commission(text) || agencyRef != null) {
      return SellerKind.AGENCY;
    }
    return SellerKind.UNKNOWN;
  }

  /**
   * {@code text} without the seller's name: unless the label is a company, every whole-word
   * occurrence of the label (at least 4 letters) and, for a label of several words, of each of its
   * capitalised words of at least 3 letters (a surname on its own) becomes {@value
   * #NAME_PLACEHOLDER}. Okres names and listing vocabulary in a label are left in the text.
   */
  String redact(String text) {
    return redactor().apply(text);
  }

  /** {@link #redact} as a function, for several texts of one ad. */
  UnaryOperator<String> redactor() {
    List<Pattern> patterns = namePatterns(label);
    if (patterns.isEmpty()) {
      return UnaryOperator.identity();
    }
    return text -> {
      if (text == null) {
        return null;
      }
      String s = text;
      for (Pattern p : patterns) {
        s = p.matcher(s).replaceAll(NAME_PLACEHOLDER);
      }
      return s;
    };
  }

  private static List<Pattern> namePatterns(String label) {
    if (label == null || AgencyNames.companyOrNull(label) != null) {
      return List.of();
    }
    Set<String> tokens = new LinkedHashSet<>();
    List<String> words = WORD.matcher(label).results().map(r -> r.group()).toList();
    if (letters(label) >= 4 && !isCommon(label)) {
      tokens.add(label);
    }
    if (words.size() > 1) {
      for (String w : words) {
        if (w.length() >= 3
            && Character.isUpperCase(w.charAt(0))
            && !isCommon(w)
            && PostcodeRegistry.okresFromLabel(w).isEmpty()) {
          tokens.add(w);
        }
      }
    }
    List<Pattern> patterns = new ArrayList<>();
    // the longest first, so that the full label wins over its words
    tokens.stream()
        .sorted((a, b) -> Integer.compare(b.length(), a.length()))
        .forEach(t ->
            patterns.add(
                Pattern.compile(
                    "(?<![\\p{L}\\p{N}])" + Pattern.quote(t) + "(?![\\p{L}\\p{N}])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)));
    return patterns;
  }

  private static boolean isCommon(String s) {
    return COMMON_WORDS.contains(s.toLowerCase(Locale.ROOT));
  }

  private static int letters(String s) {
    return (int) s.codePoints().filter(Character::isLetter).count();
  }

  private static boolean isId(String id) {
    return id != null && !id.isEmpty() && !id.chars().allMatch(c -> c == '0');
  }

  /** Neither the label nor the raw IDs. */
  @Override
  public String toString() {
    return "BazosSeller[grouped=" + (groupId() != null) + "]";
  }
}
