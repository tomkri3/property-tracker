package cz.propertytracker.property;

import cz.propertytracker.source.common.AgencyRefNormalizer;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Comparison keys for agency references, agency names and cities, so that the same value written
 * differently on two sites compares equal. Pure functions; never stored.
 */
final class AgencyKeys {

  private static final Pattern MARKS = Pattern.compile("\\p{M}+");
  private static final Pattern NOT_REF = Pattern.compile("[^A-Z0-9]+");
  private static final Pattern LEADING_ZEROS = Pattern.compile("^0+");
  private static final Pattern NOT_WORD = Pattern.compile("[^a-z0-9]+");
  private static final Pattern DASH = Pattern.compile("\\s*-\\s*");
  private static final Pattern SPACES = Pattern.compile("\\s+");

  /** Legal forms at the end of a company name, as tokens ("s.r.o." gives s, r, o). */
  private static final List<List<String>> LEGAL_FORMS =
      List.of(
          List.of("spol", "s", "r", "o"),
          List.of("s", "r", "o"),
          List.of("sro"),
          List.of("v", "o", "s"),
          List.of("o", "p", "s"),
          List.of("a", "s"),
          List.of("as"),
          List.of("k", "s"),
          List.of("z", "s"),
          List.of("se"),
          List.of("spol"),
          List.of("s"));

  /**
   * First words that say nothing about which agency it is ("Reality Holding", "RK Novák"); a name
   * starting with one of them is compared as a whole.
   */
  private static final Set<String> GENERIC_FIRST_WORDS =
      Set.of(
          "agentura",
          "byt",
          "byty",
          "ceska",
          "cesky",
          "consulting",
          "czech",
          "development",
          "domy",
          "druzstvo",
          "estate",
          "finance",
          "group",
          "holding",
          "home",
          "house",
          "invest",
          "investice",
          "kancelar",
          "makler",
          "maklerska",
          "moravska",
          "moravskoslezska",
          "nemovitosti",
          "opavska",
          "ostrava",
          "ostravska",
          "partner",
          "partners",
          "prodej",
          "real",
          "realit",
          "realitka",
          "realitni",
          "reality",
          "realty",
          "servis",
          "service",
          "slezska",
          "slezsky",
          "spolecnost",
          "stavebni",
          "bytove",
          "the");

  private AgencyKeys() {}

  /**
   * The agency reference for comparison: {@link AgencyRefNormalizer} (drops an {@code IDNES-}
   * prefix), then only upper-case letters and digits, leading zeros dropped. "923-NP00023" gives
   * "158NP02611", "TST-0001" gives "17", "90008" gives "1213". Null if nothing is left.
   */
  static String refKey(String agencyRef) {
    String n = AgencyRefNormalizer.normalize(agencyRef);
    if (n == null) {
      return null;
    }
    String s = NOT_REF.matcher(fold(n).toUpperCase(Locale.ROOT)).replaceAll("");
    s = LEADING_ZEROS.matcher(s).replaceFirst("");
    return s.isEmpty() ? null : s;
  }

  /**
   * The agency for comparison, or null: the company in the last parentheses of a "Person (Company
   * s.r.o.)" label, lower case without diacritics and punctuation, the legal form at the end
   * dropped. The first word alone when it is a distinctive word of at least 4 letters ("REMAX Czech
   * Republic" and "REMAX Easy" give "remax"; "Kappa Reality s.r.o." and "Kappa Reality Pobočka"
   * give "kappa"), else the whole name ("REALITY Vzorová s.r.o." gives "reality vzorova").
   */
  static String agencyKey(String agencyName) {
    if (agencyName == null) {
      return null;
    }
    String s = agencyName.strip();
    int open = s.lastIndexOf('(');
    if (open >= 0) {
      int close = s.indexOf(')', open);
      String inner = (close > open ? s.substring(open + 1, close) : s.substring(open + 1)).strip();
      s = inner.isEmpty() ? s.substring(0, open) : inner;
    }
    s = NOT_WORD.matcher(fold(s).toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    if (s.isEmpty()) {
      return null;
    }
    List<String> tokens = new ArrayList<>(Arrays.asList(SPACES.split(s)));
    boolean stripped = true;
    while (stripped && !tokens.isEmpty()) {
      stripped = false;
      for (List<String> form : LEGAL_FORMS) {
        int n = tokens.size();
        if (n >= form.size() && tokens.subList(n - form.size(), n).equals(form)) {
          tokens.subList(n - form.size(), n).clear();
          stripped = true;
          break;
        }
      }
    }
    if (tokens.isEmpty()) {
      return null;
    }
    String first = tokens.getFirst();
    if (first.length() >= 4
        && first.chars().allMatch(Character::isLetter)
        && !GENERIC_FIRST_WORDS.contains(first)) {
      return first;
    }
    return String.join(" ", tokens);
  }

  /**
   * The city for comparison, or null: lower case without diacritics, spaces around a dash dropped
   * ("Frýdek - Místek" and "Frýdek-Místek" compare equal).
   */
  static String cityKey(String city) {
    if (city == null || city.isBlank()) {
      return null;
    }
    String s = fold(city.strip()).toLowerCase(Locale.ROOT);
    s = DASH.matcher(s).replaceAll("-");
    s = SPACES.matcher(s).replaceAll(" ");
    return s.isEmpty() ? null : s;
  }

  /**
   * The disposition for comparison: "garsoniera", "1+kk" and "1+0" are one flat type ("1+kk"); any
   * other value is kept, null stays null.
   */
  static String dispositionKey(String disposition) {
    if (disposition == null || disposition.isBlank()) {
      return null;
    }
    String s = fold(disposition.strip()).toLowerCase(Locale.ROOT).replace(" ", "");
    return s.equals("garsoniera") || s.equals("garsonka") || s.equals("1+0") ? "1+kk" : s;
  }

  private static final Pattern STREET_IN_TITLE =
      Pattern.compile(
          "(?:\\bna\\s+ulici|\\bulici|\\bulice|\\bul\\.)\\s+([^,;()]+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern WORDS = Pattern.compile("[^a-z]+");

  /**
   * The street a bazos-style title names ("ul. Majakovského", "na ulici Adamusova"), as lower-case
   * words without diacritics, house numbers and one-letter words; null if the title names none.
   */
  static List<String> streetInTitle(String title) {
    if (title == null) {
      return null;
    }
    java.util.regex.Matcher m = STREET_IN_TITLE.matcher(title);
    if (!m.find()) {
      return null;
    }
    List<String> words = streetWords(m.group(1));
    return words.isEmpty() ? null : words;
  }

  /**
   * The street of an idnes-style locality ("Fiktivní, Karviná - Ráj"): its first comma-separated
   * part when there is more than one, it holds no dash and is not the city itself; else null.
   */
  static List<String> streetInLocality(String localityText, String cityKey) {
    if (localityText == null) {
      return null;
    }
    String[] parts = localityText.split(",");
    if (parts.length < 2) {
      return null;
    }
    String first = parts[0].strip();
    if (first.contains("-") || fold(first).toLowerCase(Locale.ROOT).startsWith("okres")) {
      return null;
    }
    List<String> words = streetWords(first);
    if (words.isEmpty() || (cityKey != null && cityKey.equals(String.join(" ", words)))) {
      return null;
    }
    return words;
  }

  private static List<String> streetWords(String text) {
    List<String> out = new ArrayList<>();
    for (String w : WORDS.split(fold(text).toLowerCase(Locale.ROOT))) {
      if (w.length() >= 3) {
        out.add(w);
      }
    }
    return out;
  }

  /**
   * True when two streets cannot be the same: no word of one shares its first five letters (or the
   * whole word, when shorter) with a word of the other. Declined forms ("Adamusova", "Adamusovou")
   * still agree. Null on either side: unknown, never different.
   */
  static boolean streetsDiffer(List<String> a, List<String> b) {
    if (a == null || b == null) {
      return false;
    }
    for (String x : a) {
      for (String y : b) {
        int n = Math.min(5, Math.min(x.length(), y.length()));
        if (x.regionMatches(0, y, 0, n)) {
          return false;
        }
      }
    }
    return true;
  }

  private static String fold(String s) {
    return MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("");
  }
}
