package cz.propertytracker.source.common;

import cz.propertytracker.source.Price;
import java.math.BigDecimal;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses a shown price into a {@link Price}. Prices are read as digits only (thousands separated by
 * spaces, NBSP or dots; a trailing {@code ,-} or decimal part is ignored); "1,5 mil. Kč" is
 * understood too. A text without digits ("Cena na vyžádání", "Dohodou", "V textu", "Nabídněte",
 * "Info v RK", "Zdarma") is {@link Price#onRequest(String)} with the text as note.
 *
 * <p>Plausibility (e.g. bazos: below 100,000 Kč is not a real asking price) is the adapter's call.
 */
public final class PriceParser {

  /** Longest note kept for a text price. */
  public static final int MAX_NOTE_LENGTH = 100;

  private static final Pattern MILLIONS =
      Pattern.compile(
          "(?<![\\d,.])(\\d{1,4}(?:[,.]\\d{1,3})?)\\s*(?:mil\\.?|milion\\w*)(?!\\w)",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Pattern NUMBER = Pattern.compile("(?<!\\d)(\\d{1,3}(?:[ .]\\d{3})+|\\d+)");

  private PriceParser() {}

  /**
   * The price shown by {@code text}: null if the text is null or blank (not observed), {@link
   * Price#of} when it contains a number, else {@link Price#onRequest} with the normalised text.
   */
  public static Price parse(String text) {
    String s = TextNormalizer.normalizeToNull(text);
    if (s == null) {
      return null;
    }
    OptionalLong czk = amount(s);
    if (czk.isPresent()) {
      return Price.of(czk.getAsLong());
    }
    return Price.onRequest(s.length() <= MAX_NOTE_LENGTH ? s : s.substring(0, MAX_NOTE_LENGTH));
  }

  /**
   * The first amount in {@code text}, digits only ("4 510 000 Kč" → 4510000, "3.200.000,- Kč" →
   * 3210000, "1,5 mil. Kč" → 1500000); empty if it has no digits.
   */
  public static OptionalLong amount(String text) {
    String s = TextNormalizer.normalize(text);
    if (s == null || s.isEmpty()) {
      return OptionalLong.empty();
    }
    Matcher mil = MILLIONS.matcher(s);
    Matcher m = NUMBER.matcher(s);
    boolean millions = mil.find();
    boolean number = m.find();
    // FIX-B: the first amount wins; "3 010 000 Kč (sleva 0,5 mil.)" is 2,990,000, not 500,000
    if (millions && (!number || mil.start() <= m.start())) {
      BigDecimal value = new BigDecimal(mil.group(1).replace(',', '.'));
      return OptionalLong.of(value.movePointRight(6).longValue());
    }
    if (!number) {
      return OptionalLong.empty();
    }
    String digits = m.group(1).replaceAll("\\D", "");
    if (digits.length() > 15) {
      return OptionalLong.empty();
    }
    return OptionalLong.of(Long.parseLong(digits));
  }
}
