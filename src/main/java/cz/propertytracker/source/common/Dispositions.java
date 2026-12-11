package cz.propertytracker.source.common;

import cz.propertytracker.source.ListingSummary;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical dispositions ({@link ListingSummary#DISPOSITION_PATTERN}): {@code N+kk}, {@code N+M},
 * {@code atyp} or {@code garsoniera}. Half rooms ("1,5+1") become {@code atyp}.
 *
 * <ul>
 *   <li>{@link #canonical(String)} for a structured value: "2+KK", "2 + kk", "3+1", "2kk",
 *       "Byt/3+1", "DISP_2_KK", "DISP_3_1", "Garsoniéra", "GARSONIERA", "atypický", "OSTATNI".
 *   <li>{@link #find(String)} for free text (titles, bazos ads): the first disposition mentioned.
 * </ul>
 */
public final class Dispositions {

  private static final Pattern ROOMS = Pattern.compile("([1-9][0-9]?)\\+(kk|[1-9][0-9]?)");
  private static final Pattern KK = Pattern.compile("([1-9])kk");
  private static final Pattern HALF = Pattern.compile("[1-9][,.]5\\+(kk|[1-9])");

  /** docs/PLAN.md §10.4 DISP, case-insensitive. */
  private static final Pattern FREE_TEXT =
      Pattern.compile(
          "(?<![\\d,.])([1-9](?:[.,]5)?)\\s*\\+\\s*(kk|\\d)(?!\\d)"
              + "|(?<![\\d,.+])([1-9])\\s?(kk)\\b"
              + "|\\b(garsonk\\w*|garsoni[eé]r\\w*)"
              + "|\\b(atypick\\w*)",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

  private Dispositions() {}

  /** The canonical form of a structured disposition value; empty if it is not one. */
  public static Optional<String> canonical(String value) {
    String s = TextNormalizer.normalizeToNull(value);
    if (s == null) {
      return Optional.empty();
    }
    s = s.toLowerCase(Locale.ROOT);
    int slash = s.lastIndexOf('/');
    if (slash >= 0) {
      s = s.substring(slash + 1);
    }
    if (s.startsWith("disp_")) {
      s = s.substring("disp_".length()).replace('_', '+');
    }
    s = s.replace(" ", "");
    if (s.contains("garson")) {
      return Optional.of("garsoniera");
    }
    if (s.contains("atyp") || s.equals("ostatni") || s.equals("ostatní")) {
      return Optional.of("atyp");
    }
    if (HALF.matcher(s).matches()) {
      return Optional.of("atyp");
    }
    Matcher rooms = ROOMS.matcher(s);
    if (rooms.matches()) {
      return Optional.of(rooms.group(1) + "+" + rooms.group(2));
    }
    Matcher kk = KK.matcher(s);
    if (kk.matches()) {
      return Optional.of(kk.group(1) + "+kk");
    }
    return Optional.empty();
  }

  /** The first disposition mentioned in free text, canonical; empty if none. */
  public static Optional<String> find(String text) {
    String s = TextNormalizer.normalizeToNull(text);
    if (s == null) {
      return Optional.empty();
    }
    Matcher m = FREE_TEXT.matcher(s);
    if (!m.find()) {
      return Optional.empty();
    }
    if (m.group(1) != null) {
      if (m.group(1).length() > 1) {
        return Optional.of("atyp");
      }
      return Optional.of(m.group(1) + "+" + m.group(2).toLowerCase(Locale.ROOT));
    }
    if (m.group(3) != null) {
      return Optional.of(m.group(3) + "+kk");
    }
    if (m.group(5) != null) {
      return Optional.of("garsoniera");
    }
    return Optional.of("atyp");
  }
}
