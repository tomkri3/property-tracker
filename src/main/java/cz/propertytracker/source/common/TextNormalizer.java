package cz.propertytracker.source.common;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Normalises scraped text before any matching: removes zero-width characters (U+200B–U+200D,
 * U+2060, U+FEFF) and soft hyphens, turns NBSP and every other Unicode space into a plain space,
 * collapses runs of whitespace and strips the ends.
 *
 * <p>The sites put U+200D inside words and NBSP before "m²" and inside prices (docs/PLAN.md §10).
 */
public final class TextNormalizer {

  private static final Pattern INVISIBLE =
      Pattern.compile("[\\u200B\\u200C\\u200D\\u2060\\uFEFF\\u00AD]");
  private static final Pattern ANY_SPACE = Pattern.compile("[\\p{Z}\\s]+");
  private static final Pattern LINE_SPACE = Pattern.compile("[\\p{Zs}\\t\\x0B\\f]+");
  private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n|[\\r\\n\\u2028\\u2029\\x85]");
  private static final Pattern MANY_BREAKS = Pattern.compile("\\n{3,}");

  private TextNormalizer() {}

  /** One line of normalised text; null stays null, blank becomes "". */
  public static String normalize(String text) {
    if (text == null) {
      return null;
    }
    String s = INVISIBLE.matcher(text).replaceAll("");
    return ANY_SPACE.matcher(s).replaceAll(" ").strip();
  }

  /** {@link #normalize}, with blank results as null. */
  public static String normalizeToNull(String text) {
    String s = normalize(text);
    return s == null || s.isEmpty() ? null : s;
  }

  /**
   * Normalises a multi-line text (a description): spaces collapse within each line, line breaks
   * stay (at most one empty line in a row); null or blank gives null.
   */
  public static String normalizeMultiline(String text) {
    if (text == null) {
      return null;
    }
    String s = INVISIBLE.matcher(text).replaceAll("");
    s =
        Arrays.stream(LINE_BREAK.split(s, -1))
            .map(line -> LINE_SPACE.matcher(line).replaceAll(" ").strip())
            .collect(Collectors.joining("\n"));
    s = MANY_BREAKS.matcher(s).replaceAll("\n\n").strip();
    return s.isEmpty() ? null : s;
  }
}
