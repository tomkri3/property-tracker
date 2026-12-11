package cz.propertytracker.crawl;

import cz.propertytracker.privacy.PiiRedactor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Heuristic lists of listings worth re-fetching ({@link DetailRefetcher}); ids only, no text.
 *
 * <p>{@value #REDACTION_DAMAGE}: stored descriptions that show signs of over-redaction by an
 * earlier redactor (FIX-A), which only a re-fetch can repair:
 *
 * <ul>
 *   <li>{@code [jméno]} followed by a lower-case word ("[jméno] číslo", "[jméno] podlaží"): an
 *       ordinary capitalised word ("Evidenční", "Počet", "Tato") taken for a name. Words that
 *       usually follow a real name ("[jméno] z RK", "[jméno] na tel.", "[jméno] rád") do not count.
 *   <li>{@code [telefon]} in a file-number context: after "INS", "sp. zn." or "č. j.", or followed
 *       by "/" and a year or a short number ("INS [telefon]/2023").
 * </ul>
 */
@Service
public class RefetchCandidates {

  /** The only reason so far. */
  public static final String REDACTION_DAMAGE = "redaction-damage";

  private static final String NAME = Pattern.quote(PiiRedactor.NAME_PLACEHOLDER);
  private static final String PHONE = Pattern.quote(PiiRedactor.PHONE_PLACEHOLDER);
  private static final String NO_WORD_BEFORE = "(?<![\\p{L}\\p{N}])";

  /** {@code [jméno]}, spaces, a lower-case word on the same line. */
  private static final Pattern NAME_THEN_LOWER_CASE_WORD =
      Pattern.compile(
          NAME + "[ \\t\\u00A0\\u202F]*(\\p{Ll}\\p{L}*)(?:[ \\t\\u00A0\\u202F]+(\\p{L}+))?");

  /**
   * The text before a placeholder ends a sentence, a label or a dash: the placeholder starts one.
   */
  private static final Pattern STARTS_A_SENTENCE =
      Pattern.compile("(?:^|[.!?:\\u2013\\u2014-])\\s*$");

  /** The previous line ends in a cue that introduces a real name (a broker title, "volejte"). */
  private static final Pattern STRONG_CUE_AT_LINE_END =
      Pattern.compile(
          "(?:makléř\\p{L}*|kontaktujte|kontaktovat|volejte|zavolejte|certifikovan\\p{L}*"
              + "|realitní|specialist\\p{L}*|profesionální|ředitel\\p{L}*|obchodní\\s+zástupc\\p{L}*"
              + "|zástupc\\p{L}*|vedoucí|konzultant\\p{L}*|poradc\\p{L}*)[\\s:\\u2013\\u2014-]*$",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  /** "[jméno] je možné financovat": a name cannot be financed, so the "je" does not save it. */
  private static final Set<String> ADJECTIVES_AFTER_JE =
      Set.of("možné", "možno", "možná", "nutné", "třeba", "nutno");

  /** Words that follow a real name: prepositions, conjunctions, "rád", contact words. */
  private static final Set<String> AFTER_A_REAL_NAME =
      Set.of(
          "a", "i", "s", "se", "z", "ze", "na", "u", "v", "ve", "k", "ke", "o", "do", "od", "pro",
          "nebo", "či", "anebo", "tel", "telefon", "mob", "mobil", "email", "e", "rád", "ráda",
          "vám", "vás", "je", "jsem", "rk", "si");

  /** {@code [telefon]} after a file-number label: INS, sp. zn., č. j. */
  private static final Pattern PHONE_AFTER_FILE_LABEL =
      Pattern.compile(
          NO_WORD_BEFORE
              + "(?:INS|sp\\.?\\s?zn\\.?|č\\.?\\s?j\\.?|spisov\\p{L}*\\s+zn\\p{L}*\\.?)"
              + "[\\s:.]*"
              + PHONE,
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  /** {@code [telefon]/2023}: the number part of a file number. */
  private static final Pattern PHONE_THEN_SLASH_NUMBER =
      Pattern.compile(PHONE + "\\s?/\\s?\\d{2,4}(?![\\p{L}\\p{N}])");

  private final JdbcClient jdbc;

  public RefetchCandidates(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The listing ids whose stored description matches the heuristic of {@code reason}, ascending.
   *
   * @throws IllegalArgumentException for an unknown reason
   */
  public List<Long> find(String reason) {
    String r = reason == null ? "" : reason.strip().toLowerCase(Locale.ROOT);
    if (!REDACTION_DAMAGE.equals(r)) {
      throw new IllegalArgumentException(
          "unknown reason: " + reason + " (supported: " + REDACTION_DAMAGE + ")");
    }
    List<Long> ids = new ArrayList<>();
    jdbc.sql(
            """
            select listing_id, description_text from listing_detail
            where description_text like '%' || :name || '%'
               or description_text like '%' || :phone || '%'
            order by listing_id
            """)
        .param("name", PiiRedactor.NAME_PLACEHOLDER)
        .param("phone", PiiRedactor.PHONE_PLACEHOLDER)
        .query(rs -> {
          if (looksOverRedacted(rs.getString("description_text"))) {
            ids.add(rs.getLong("listing_id"));
          }
        });
    return List.copyOf(ids);
  }

  private static boolean damagingWord(String word, String next) {
    String w = word.toLowerCase(Locale.ROOT);
    if ("je".equals(w)) {
      return next != null && ADJECTIVES_AFTER_JE.contains(next.toLowerCase(Locale.ROOT));
    }
    return !AFTER_A_REAL_NAME.contains(w);
  }

  /**
   * The placeholder at {@code pos} opens a sentence, label or line. Text before it on the same line
   * ("Makléřka [jméno] si ...") means a real name in a sentence; an empty prefix counts unless the
   * previous non-blank line ends in a broker title or a "contact" verb.
   */
  private static boolean startsSentence(String text, int pos) {
    int lineStart = text.lastIndexOf('\n', pos - 1) + 1;
    String prefix = text.substring(lineStart, pos);
    if (!prefix.isBlank()) {
      return STARTS_A_SENTENCE.matcher(prefix).find();
    }
    int end = lineStart - 1;
    while (end > 0) {
      int start = text.lastIndexOf('\n', end - 1) + 1;
      String prev = text.substring(Math.max(start, 0), end).strip();
      if (!prev.isEmpty()) {
        return !STRONG_CUE_AT_LINE_END.matcher(prev).find();
      }
      end = start - 1;
    }
    return true;
  }

  /** True if {@code text} shows a sign of over-redaction (see the class comment). */
  static boolean looksOverRedacted(String text) {
    if (text == null) {
      return false;
    }
    Matcher m = NAME_THEN_LOWER_CASE_WORD.matcher(text);
    while (m.find()) {
      if (startsSentence(text, m.start()) && damagingWord(m.group(1), m.group(2))) {
        return true;
      }
    }
    return PHONE_AFTER_FILE_LABEL.matcher(text).find()
        || PHONE_THEN_SLASH_NUMBER.matcher(text).find();
  }
}
