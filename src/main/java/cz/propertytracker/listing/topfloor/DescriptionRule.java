package cz.propertytracker.listing.topfloor;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lifecycle rule 11, description part: when a floor number is missing, a phrase in the description
 * that puts the flat on the top floor gives YES with evidence {@link TopFloor#TEXT}.
 *
 * <p>Asked only when the fields cannot decide because a number is missing; with both numbers known
 * the fields rule decides (or the result stays UNKNOWN/inconsistent). Matching ignores case,
 * diacritics and line breaks. The phrases (and their common inflections):
 *
 * <ul>
 *   <li>"v posledním patře / podlaží / NP", "v nejvyšším patře / podlaží", also with an ordinal ("v
 *       posledním 4. patře", "v posledním (5.) podlaží");
 *   <li>"nejvyšší patro / podlaží";
 *   <li>"podkrovní byt", "střešní byt", "půdní byt" (singular only: "podkrovní byty" are other
 *       units), "byt v podkroví";
 *   <li>"penthouse".
 * </ul>
 *
 * Conservative on purpose: a bare "podkroví" ("podkroví domu je nevyužité"), "předposlední patro",
 * "do posledního patra", "střešní terasa" or a negated phrase ("byt není v posledním patře") do not
 * count. A phrase is negated when one of the three words before it, in the same sentence, is a
 * negation ("ne", "není", "nejde", "nejedná", "nenachází", …).
 */
public final class DescriptionRule implements TopFloorRule {

  private static final String L = "(?<![\\p{L}\\p{N}])";
  private static final String R = "(?![\\p{L}\\p{N}])";

  /** An optional ordinal between the adjective and the noun: "4. ", "(5.) ". */
  private static final String ORDINAL = "(?:\\(?\\d{1,2}\\.\\)?,?\\s+)?";

  private static final List<Pattern> PHRASES =
      List.of(
          // v posledním patře / podlaží / NP, v nejvyšším patře, v posledním 4. patře
          Pattern.compile(
              L
                  + "v\\s+(?:poslednim|nejvyssim)\\s+"
                  + ORDINAL
                  + "(?:patre|podlazi|nadzemnim\\s+podlazi|np)"
                  + R),
          // nejvyšší patro / podlaží
          Pattern.compile(L + "nejvyssi\\s+(?:patro|podlazi|nadzemni\\s+podlazi)" + R),
          // podkrovní / střešní / půdní byt (singular cases)
          Pattern.compile(
              L + "(?:podkrovn|stresn|pudn)(?:i|iho|im|imu)\\s+(?:byt|bytu|byte|bytem)" + R),
          // byt v podkroví, byt je v podkroví
          Pattern.compile(L + "(?:byt|bytu|byte|bytem)\\s+(?:je\\s+)?v\\s+podkrovi" + R),
          // penthouse, penthousu, …
          Pattern.compile(L + "pent(?:house|haus)\\w*" + R));

  /** Negation words (without diacritics) that cancel a phrase right after them. */
  private static final Set<String> NEGATIONS =
      Set.of(
          "ne",
          "neni",
          "nejde",
          "nejedna",
          "nenachazi",
          "nebyl",
          "nebyla",
          "nebylo",
          "nebude",
          "nikoli",
          "nikoliv");

  /** Words looked at before a phrase for a negation. */
  private static final int NEGATION_WINDOW = 3;

  private static final Pattern MARKS = Pattern.compile("\\p{M}+");
  private static final Pattern SPACES = Pattern.compile("\\s+");
  private static final Pattern SENTENCE_END = Pattern.compile("[!?;:\\n]|(?<!\\d)\\.");
  private static final Pattern WORD = Pattern.compile("\\p{L}+");

  @Override
  public Optional<TopFloor> decide(TopFloorInput in) {
    if (in.floorNp() != null && in.floorsTotal() != null) {
      return Optional.empty();
    }
    return mentionsTopFloor(in.description())
        ? Optional.of(new TopFloor(TopFloor.Value.YES, TopFloor.TEXT))
        : Optional.empty();
  }

  /** True if {@code description} has a (non-negated) top-floor phrase. */
  public static boolean mentionsTopFloor(String description) {
    if (description == null || description.isBlank()) {
      return false;
    }
    String text = normalize(description);
    for (Pattern phrase : PHRASES) {
      Matcher m = phrase.matcher(text);
      while (m.find()) {
        if (!negated(text, m.start())) {
          return true;
        }
      }
    }
    return false;
  }

  /** Lower case, no diacritics, line breaks kept as sentence ends, other whitespace collapsed. */
  static String normalize(String s) {
    String t = Normalizer.normalize(s, Normalizer.Form.NFD);
    t = MARKS.matcher(t).replaceAll("");
    t = t.toLowerCase(Locale.ROOT).replace(' ', ' ').replace("\r\n", "\n").replace('\r', '\n');
    StringBuilder out = new StringBuilder(t.length());
    for (String line : t.split("\n", -1)) {
      if (!out.isEmpty()) {
        out.append('\n');
      }
      out.append(SPACES.matcher(line).replaceAll(" ").strip());
    }
    return out.toString();
  }

  /** True if one of the {@link #NEGATION_WINDOW} words before {@code start} negates the phrase. */
  private static boolean negated(String text, int start) {
    String before = text.substring(0, start);
    Matcher end = SENTENCE_END.matcher(before);
    int sentenceStart = 0;
    while (end.find()) {
      sentenceStart = end.end();
    }
    List<String> words = new ArrayList<>();
    Matcher w = WORD.matcher(before.substring(sentenceStart));
    while (w.find()) {
      words.add(w.group());
    }
    int from = Math.max(0, words.size() - NEGATION_WINDOW);
    return words.subList(from, words.size()).stream().anyMatch(NEGATIONS::contains);
  }
}
