package cz.propertytracker.source.bazos;

import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.common.AgencyRefNormalizer;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Free-text extraction from bazos ads (docs/PLAN.md §10.4): disposition, floor area and land area
 * from "title | snippet" (list cards) or "title | description" (detail pages), plus the agency
 * reference and the seller-type signals.
 *
 * <p>The regexes are PLAN §10.4's, with three deliberate tightenings, all checked against {@code
 * fixtures/bazos/extraction-cases.tsv}:
 *
 * <ul>
 *   <li>AREA does not start a number right after a {@code +}, so "3+1 100 m2" gives 100, not 1 100;
 *   <li>LAND reads the decimals too, so that "873,5 m2" is excluded from the floor-area candidates;
 *   <li>LAND's {@code CP} keyword needs word boundaries.
 * </ul>
 *
 * Floor area = the first AREA match between 10 and 1,500 m² that is not the land value; land is
 * kept for houses only (the caller decides).
 */
final class BazosText {

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  /** PLAN §10.4 DISP. */
  private static final Pattern DISP =
      Pattern.compile(
          "(?<![0-9,.])([1-9](?:[.,]5)?)\\s*\\+\\s*(kk|[0-9])(?![0-9])"
              + "|(?<![0-9,.+])([1-9])\\s?(kk)\\b"
              + "|\\b(garsonk\\w*|garsoni[eé]r\\w*)",
          FLAGS);

  private static final String NUMBER = "([0-9]{1,3}(?: [0-9]{3})+|[0-9]+)(?:[.,]([0-9]{1,2}))?";

  /** PLAN §10.4 AREA (no number right after "+"). */
  private static final Pattern AREA =
      Pattern.compile(
          "(?<![0-9,.+])" + NUMBER + "\\s*(?:m2|m²|㎡|m\\^2|m\\s?2(?![0-9])|m[’'](?!\\w)|metrů)",
          FLAGS);

  /** PLAN §10.4 LAND (decimals captured, CP as a word). */
  private static final Pattern LAND =
      Pattern.compile(
          "(?:pozem\\w*|zahrad\\w*|parcel\\w*|\\bCP\\b)[^0-9]{0,25}?"
              + NUMBER
              + "\\s*(?:m2|m²|㎡|m’)",
          FLAGS);

  static final BigDecimal MIN_AREA = BigDecimal.TEN;
  static final BigDecimal MAX_AREA = BigDecimal.valueOf(1500);

  /** Agency references in the text: "Ev.č. 12345", "číslo zakázky: N-123", "ID zakázky 77". */
  private static final Pattern REF_TEXT =
      Pattern.compile(
          "(?<!\\p{L})(?:ev(?:id)?\\.?\\s?č(?:\\.|íslo)?|(?:číslo|č\\.)\\s*(?:zakázky|nabídky)"
              + "|id\\s+(?:zakázky|nabídky))\\s*:?\\s*([a-z0-9][a-z0-9/-]{1,19})",
          FLAGS);

  /** An agency system's ID appended to the title: "…, Modelová - Testov, 123456". */
  private static final Pattern REF_TITLE_TAIL = Pattern.compile(",\\s*([0-9]{6})\\s*$");

  private static final Pattern DIGIT = Pattern.compile("[0-9]");

  /** PLAN §10.4 agency regex, for the seller label and the ad text. */
  static final Pattern AGENCY =
      Pattern.compile(
          "s\\.?\\s?r\\.?\\s?o\\.|a\\.\\s?s\\.|realit|\\bRK\\b|re/?max|century|makléř|pobočka"
              + "|holding",
          FLAGS);

  /** "provize" (a commission is charged), but not "bez provize". */
  private static final Pattern COMMISSION = Pattern.compile("(?<!bez\\s)provize", FLAGS);

  /**
   * Private-seller signals: "bez RK", "bez realitky", "RK nevolat", "realitky prosím nevolat",
   * "nevolat RK", "přímý majitel", "přímo od majitele", "nejsem RK".
   */
  private static final Pattern PRIVATE =
      Pattern.compile(
          String.join(
              "|",
              "\\bbez\\s+(?:RK|realit\\w*|realitn\\w+\\s+kancelář\\w*|makléř\\w*"
                  + "|zprostředkovatel\\w*)",
              "(?:\\bRK|realitk\\w*|realitn\\w+\\s+kancelář\\w*|makléř\\w*)[\\s,.!]*"
                  + "(?:prosím\\s+)?ne\\s?volat\\b",
              "\\bnevolat\\s+(?:RK|realit\\w*|makléř\\w*)",
              "\\bpřím(?:ý|á)\\s+(?:majitel\\w*|vlastník\\w*)",
              "\\bpřímo\\s+od\\s+(?:majitel\\w*|vlastník\\w*)",
              "\\bnejsem\\s+(?:RK|realitk\\w*|makléř\\w*)"),
          FLAGS);

  private BazosText() {}

  /** What the text says about the property. */
  record Extracted(String disposition, BigDecimal usableAreaM2, BigDecimal landAreaM2) {}

  /**
   * Extracts from a card ("title | snippet") or a detail ("title | description").
   *
   * @param house land is extracted for houses only (it is excluded from floor-area candidates
   *     either way)
   */
  static Extracted extract(String title, String body, boolean house) {
    String text = join(title, body);
    if (text == null) {
      return new Extracted(null, null, null);
    }
    BigDecimal land = land(text);
    return new Extracted(disposition(text), area(text, land), house ? land : null);
  }

  /**
   * The plot area of a land ad: the first LAND value ("pozemek … 1 000 m2"), else the first area of
   * at least 10 m² (no upper limit: plots are big), else null.
   */
  static BigDecimal plotArea(String title, String body) {
    String text = join(title, body);
    if (text == null) {
      return null;
    }
    BigDecimal land = land(text);
    if (land != null) {
      return land;
    }
    Matcher m = AREA.matcher(text);
    while (m.find()) {
      BigDecimal v = number(m.group(1), m.group(2));
      if (v.compareTo(MIN_AREA) >= 0) {
        return v;
      }
    }
    return null;
  }

  /** "title | body", normalised; null if both are blank. */
  static String join(String title, String body) {
    String t = TextNormalizer.normalizeToNull(title);
    String b = TextNormalizer.normalizeToNull(body);
    if (t == null) {
      return b;
    }
    return b == null ? t : t + " | " + b;
  }

  /** The first disposition in canonical form ("2+kk", "3+1", "atyp", "garsoniera"), or null. */
  static String disposition(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = DISP.matcher(text);
    while (m.find()) {
      String d;
      if (m.group(1) != null) {
        d =
            m.group(1).length() > 1
                ? "atyp"
                : m.group(1) + "+" + m.group(2).toLowerCase(Locale.ROOT);
      } else if (m.group(3) != null) {
        d = m.group(3) + "+kk";
      } else {
        d = "garsoniera";
      }
      if (ListingSummary.DISPOSITION_PATTERN.matcher(d).matches()) {
        return d;
      }
    }
    return null;
  }

  /** The first AREA value between 10 and 1,500 m² that is not {@code land}, or null. */
  static BigDecimal area(String text, BigDecimal land) {
    if (text == null) {
      return null;
    }
    Matcher m = AREA.matcher(text);
    while (m.find()) {
      BigDecimal v = number(m.group(1), m.group(2));
      if (v.compareTo(MIN_AREA) < 0 || v.compareTo(MAX_AREA) > 0) {
        continue;
      }
      if (land != null && v.compareTo(land) == 0) {
        continue;
      }
      return v;
    }
    return null;
  }

  /** The first LAND value above 1 m², or null. */
  static BigDecimal land(String text) {
    if (text == null) {
      return null;
    }
    Matcher m = LAND.matcher(text);
    if (!m.find()) {
      return null;
    }
    BigDecimal v = number(m.group(1), m.group(2));
    return v.compareTo(BigDecimal.ONE) > 0 ? v : null;
  }

  /**
   * The agency reference: "Ev.č. 12345" → "12345", "číslo zakázky: N-123" → "N-123", or an agency
   * system's six-digit ID at the end of the title (", 136403"); null if none.
   */
  static String agencyRef(String title, String body) {
    String t = TextNormalizer.normalizeToNull(title);
    String text = join(title, body);
    if (text != null) {
      Matcher m = REF_TEXT.matcher(text);
      while (m.find()) {
        String ref = m.group(1).replaceAll("[/-]+$", "");
        if (DIGIT.matcher(ref).find()) {
          return AgencyRefNormalizer.normalize(ref);
        }
      }
    }
    if (t != null) {
      Matcher tail = REF_TITLE_TAIL.matcher(t);
      if (tail.find()) {
        return AgencyRefNormalizer.normalize(tail.group(1));
      }
    }
    return null;
  }

  /** The seller label or the text matches the PLAN §10.4 agency regex. */
  static boolean agencyWords(String s) {
    return s != null && AGENCY.matcher(s).find();
  }

  /** The text says a commission is charged ("provize", not "bez provize"). */
  static boolean commission(String text) {
    return text != null && COMMISSION.matcher(text).find();
  }

  /** The text says the seller is private ("bez RK", "RK nevolat", "přímý majitel", …). */
  static boolean privateSignals(String text) {
    return text != null && PRIVATE.matcher(text).find();
  }

  private static BigDecimal number(String digits, String decimals) {
    String whole = digits.replace(" ", "");
    return new BigDecimal(decimals == null ? whole : whole + "." + decimals);
  }
}
