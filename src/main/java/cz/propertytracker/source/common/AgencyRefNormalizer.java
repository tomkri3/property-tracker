package cz.propertytracker.source.common;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalises an agency reference ("číslo zakázky") for cross-source matching: trimmed, upper case,
 * surrounding parentheses removed, a leading {@code IDNES-} or {@code ID } (also {@code ID:})
 * stripped, leading zeros kept. "IDNES-923-NP00023" and "(ID 923-NP00023)" both give "923-NP00023".
 */
public final class AgencyRefNormalizer {

  private static final Pattern PREFIX = Pattern.compile("^(?:IDNES-|ID\\s*:\\s*|ID\\s+)");
  private static final Pattern INNER_SPACE = Pattern.compile("\\s+");

  private AgencyRefNormalizer() {}

  /** The normalised reference, or null if nothing is left. */
  public static String normalize(String raw) {
    String s = TextNormalizer.normalizeToNull(raw);
    if (s == null) {
      return null;
    }
    while (s.startsWith("(") && s.endsWith(")") && s.length() >= 2) {
      s = s.substring(1, s.length() - 1).strip();
    }
    s = s.toUpperCase(Locale.ROOT);
    s = PREFIX.matcher(s).replaceFirst("").strip();
    s = INNER_SPACE.matcher(s).replaceAll(" ");
    return s.isEmpty() ? null : s;
  }
}
