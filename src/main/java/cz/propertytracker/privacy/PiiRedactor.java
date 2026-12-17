package cz.propertytracker.privacy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Removes personal data from free text before it is stored.
 *
 * <ul>
 *   <li><b>E-mail addresses</b> become {@value #EMAIL_PLACEHOLDER}, also obfuscated ones ("jan (at)
 *       seznam (dot) cz", "[at]", "zavináč", "tečka", {@code &#64;}, {@code %40}).
 *   <li><b>Czech and Slovak phone numbers</b> become {@value #PHONE_PLACEHOLDER}: with a {@code
 *       +420}, {@code +421} or {@code 00420} prefix in any grouping, and national numbers grouped
 *       3-3-3, 3-2-2-2, 3-4-2 or written as nine digits. Separators are spaces (also non-breaking),
 *       dots, slashes, hyphens and en/em dashes. A number right after "tel." or "mobil:" is a phone
 *       even without a space. A national number followed by more digits is a phone after a phone
 *       cue ("Volejte 603 123 456 7 dní v týdnu") or when the digits form another number ("603 123
 *       456 777 654 321"); otherwise it is part of a longer number (FIX-C).
 *   <li><b>Personal names</b> become {@value #NAME_PLACEHOLDER}: the capitalised words after a
 *       contact cue ("makléřka", "Váš makléř", "kontaktujte", "volejte", "Jmenuji se", "kontaktní
 *       osoba", "prodávající", "majitel", "v zastoupení", "S pozdravem", "pan", "paní", …), with
 *       optional academic titles (Ing., Mgr., JUDr., …, Ph.D.); and a common given name followed by
 *       a capitalised surname ("Jan Novák"). A female given name counts only before a feminine
 *       surname ("Jana Nováková"), because "Jana", "Petra" or "Pavla" are also the genitive of a
 *       male name, which is how streets are named ("ulice Jana Palacha", "Petra Bezruče"). A name
 *       right after a street or place word ("ulice", "náměstí", "nábřeží", "sv.", …) or followed by
 *       a house number is an address and stays. FIX-C: the name stands on the cue's line (or, after
 *       a strong cue, alone on the next line); "majitel", "kontakt", "prodávající" and "zastoupení"
 *       need a title, a known given name or an "-ová" surname; sentence starts ("Rádi Vám …"),
 *       listing and feature vocabulary ("Rekonstrukce", "Elektrické") and towns are never names, so
 *       redaction never changes what the building-feature extractor reads; name words after a
 *       placeholder ("[jméno] Novák") and handles ("@jan.novak.reality") are redacted too.
 * </ul>
 *
 * <p>Prices and areas ("250 000 000 Kč", "120 m²") are left alone. Phones and e-mails only match
 * standalone tokens: no letter or digit directly before or after the match, so IDs that merely
 * contain nine digits (an idnes ObjectId "657123456ab664d7f2088d22", a sreality hash ID, a RE/MAX
 * reference "930-NP00030") stay intact. Phone patterns also skip URL-like tokens ({@code http://…},
 * {@code https://…}, {@code www.…}): a nine-digit number in a URL is an ID. E-mail addresses are
 * redacted inside URLs too; {@link #redactUrl} handles stored listing URLs.
 *
 * <p>Every pattern runs in linear time, and text longer than {@value #MAX_TEXT_LENGTH} characters
 * is cut to that length (ending in "…"). Redacting twice gives the same result as redacting once.
 *
 * <p>The lifecycle applies {@link #redact} to {@code title}, {@code descriptionText}, building
 * feature raw values and every string value of {@code payloadJson}; {@link #redactContacts} (phones
 * and e-mails only) to the locality text, because streets are often named after a person; {@link
 * #redactUrl} to the listing URL. {@code StoredDataRedactor} re-applies all three to stored rows.
 * Adapters must still not emit personal data; this is the safety net.
 */
public final class PiiRedactor {

  public static final String EMAIL_PLACEHOLDER = "[e-mail]";
  public static final String PHONE_PLACEHOLDER = "[telefon]";
  public static final String NAME_PLACEHOLDER = "[jméno]";

  /** Longest text stored; longer text is cut and ends in {@value #ELLIPSIS}. */
  public static final int MAX_TEXT_LENGTH = 20_000;

  static final String ELLIPSIS = "…";

  /** The slug that replaces a URL path segment with personal data ({@link #redactUrl}). */
  static final String URL_SLUG = "x";

  /**
   * A bazos ad URL. Its slug is the seller's title (a name can be in it) and bazos serves the ad
   * under any slug (HTTP 404 with the full page, which the adapter accepts), so the slug is always
   * replaced: {@code /inzerat/<id>/x.php}.
   */
  private static final Pattern BAZOS_AD_URL =
      Pattern.compile(
          "^(https?://(?:[a-z0-9-]+\\.)*bazos\\.cz)/inzerat/([0-9]{1,12})(?:/[^/?#]*)?(?=[?#]|$)",
          Pattern.CASE_INSENSITIVE);

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  /** Flags of the case-sensitive name patterns (a name starts with an upper-case letter). */
  private static final int NAME_FLAGS = Pattern.UNICODE_CHARACTER_CLASS;

  /** No letter or digit directly before the match. */
  private static final String NO_WORD_BEFORE = "(?<![\\p{L}\\p{N}])";

  /** No letter or digit directly after the match. */
  private static final String NO_WORD_AFTER = "(?![\\p{L}\\p{N}])";

  // --- e-mail -----------------------------------------------------------------------------------

  /** The "@" of an e-mail address, also spelled out or encoded. */
  private static final Pattern AT =
      Pattern.compile(
          "@|&#64;|&#x40;|%40"
              + "|\\s?[(\\[{]\\s?(?:at|zavin[aá][cč])\\s?[)\\]}]\\s?"
              + "|(?<!\\s)\\s++zavin[aá][cč]\\s+",
          FLAGS);

  /** A dot of a domain, also spelled out. */
  private static final String DOT =
      "(?:\\.|\\s?[(\\[{]\\s?(?:dot|te[cč]ka)\\s?[)\\]}]\\s?|\\s++te[cč]ka\\s+)";

  private static final String LABEL = "[\\p{L}\\p{N}\\-]{1,63}";

  /** The domain after the "@": bounded, so each match is short whatever the input. */
  private static final Pattern DOMAIN =
      Pattern.compile(
          LABEL + "(?:" + DOT + LABEL + "){0,6}" + DOT + "[a-z]{2,24}" + NO_WORD_AFTER, FLAGS);

  /** Longest local part looked at before the "@". */
  private static final int MAX_LOCAL_PART = 64;

  // --- phones -----------------------------------------------------------------------------------

  private static final String SPACE = "[ \\u00A0\\u202F\\u2009]";

  /** A separator symbol inside a phone number: dot, slash, hyphen, en/em dash, minus. */
  private static final String SYMBOL = "[.\\-/\\u2010-\\u2015\\u2212]";

  /** A gap between digit groups: one space, or one symbol with optional spaces. */
  private static final String GAP1 = "(?:" + SPACE + "?" + SYMBOL + SPACE + "?|" + SPACE + ")";

  /** An optional gap between digit groups. */
  private static final String GAP = GAP1 + "?";

  /** Not a phone when followed by a currency or unit. */
  private static final String NOT_AMOUNT = "(?!\\s?(?:Kč|Kc|CZK|EUR|€|,-|m²|m2|m\\^2|mil|tis))";

  /** More digits right after a number: then it is a phone only after a cue or before another. */
  private static final Pattern MORE_DIGITS = Pattern.compile(GAP + "\\d");

  /** A national number never continues a word, a number, a path or a code ("x/603…", "1.603…"). */
  private static final String NATIONAL_START =
      NO_WORD_BEFORE + "(?<![\\w.,/+\\-])(?<!\\d" + SPACE + ")(?<!\\d" + SYMBOL + ")";

  /**
   * Nine national digits in one of the usual groupings: 3-3-3, 3-2-2-2 (every gap written, so a
   * file number "INS 23456/2023" is none; FIX-C), 3-4-2 or 9.
   */
  private static final String NATIONAL_DIGITS =
      "[2-9]\\d{2}(?:"
          + (GAP + "\\d{3}" + GAP + "\\d{3}")
          + "|"
          + (GAP1 + "\\d{2}" + GAP1 + "\\d{2}" + GAP1 + "\\d{2}")
          + "|"
          + (GAP + "\\d{4}" + GAP + "\\d{2}")
          + ")";

  private static final List<Pattern> PHONES =
      List.of(
          // +420 / +421 / 00420 / (+420), then nine digits in any grouping
          Pattern.compile(
              NO_WORD_BEFORE
                  + "(?<![\\w+])(?:\\((?:\\+|00)\\s?42[01]\\)|(?:\\+|00)\\s?42[01])"
                  + GAP
                  + "\\d(?:"
                  + GAP
                  + "\\d){8}"
                  + NO_WORD_AFTER,
              FLAGS),
          // national numbers, not part of a longer number (more digits after: redactPhones)
          Pattern.compile(NATIONAL_START + NATIONAL_DIGITS + NOT_AMOUNT + NO_WORD_AFTER, FLAGS));

  /** The national pattern of {@link #PHONES}, whose following digits are checked in code. */
  private static final Pattern NATIONAL = PHONES.getLast();

  /** Another complete number right after one: "603 123 456 777 654 321", "… - 777 654 321". */
  private static final Pattern ANOTHER_PHONE =
      Pattern.compile(
          "(?:\\s*[-–—,;/]\\s*|"
              + SPACE
              + "+)"
              + NATIONAL_DIGITS
              + "(?!"
              + GAP
              + "\\d)"
              + NO_WORD_AFTER);

  /**
   * A phone cue shortly before a number: "Volejte 603 123 456 7 dní v týdnu", "Mobil 603 123 456 24
   * hodin denně" (FIX-C).
   */
  private static final Pattern CUE_BEFORE =
      Pattern.compile(
          "(?<![\\p{L}])(?:tel|telefon\\p{L}*|mobil\\p{L}*|mob|gsm|(?:za)?volejte|volat|kontakt\\p{L}*"
              + "|čísl[oea]|cisl[oea]|whatsapp|sms)(?![\\p{L}])[^\\n\\d]{0,20}$",
          FLAGS);

  /** How far back {@link #CUE_BEFORE} looks. */
  private static final int CUE_LOOKBACK = 32;

  /** "tel.777123456", "Mobil:777 123 456": a number right after a phone cue (group 1). */
  private static final Pattern CUED_PHONE =
      Pattern.compile(
          "(?<![\\p{L}])(?:tel|telefon|telefonu|mobil|mob|gsm)\\.?\\s?(?:č\\.\\s?)?:?\\s?"
              + "((?:(?:\\+|00)\\s?42[01]"
              + GAP
              + ")?[2-9]\\d{2}(?:"
              + GAP
              + "\\d){6})"
              + NO_WORD_AFTER,
          FLAGS);

  /**
   * A URL-like token: {@code http://}, {@code https://} or {@code www.} up to the next space,
   * quote, bracket, comma or semicolon. Phone patterns never match inside one.
   */
  private static final Pattern URL =
      Pattern.compile(
          "(?<![\\p{L}\\p{N}@._%+\\-])(?:https?://|www\\.)[^\\s\"'<>()\\[\\]{},;]+", FLAGS);

  // --- names ------------------------------------------------------------------------------------

  /** Academic titles before a name. */
  private static final String TITLE =
      "(?:Ing|Mgr|Bc|BcA|MgA|JUDr|MUDr|MVDr|MDDr|PhDr|RNDr|PharmDr|PaedDr|ThDr|Dr|doc|prof|arch)";

  /** Titles after a name. */
  private static final String POST_TITLE =
      "(?:,?\\s{0,2}(?:Ph\\.\\s?D\\.|Th\\.\\s?D\\.|DiS\\.|MBA|CSc\\.|DrSc\\.|LL\\.\\s?M\\.|MSc\\.?))";

  /** A capitalised word (also a double name "Nováková-Svobodová"). */
  private static final String NAME_WORD = "\\p{Lu}\\p{Ll}++(?:-\\p{Lu}\\p{Ll}++)?+";

  private static final Pattern TITLE_WORD = Pattern.compile(TITLE + "|Ph|Th|Di|Sc|DrSc");

  /**
   * Given names that are also listing vocabulary ("RE/MAX"): inside a name, between two name words,
   * they are a name.
   */
  private static final Set<String> MIDDLE_NAMES = Set.of("max");

  /** Words after which a person may be named. */
  private static final Pattern NAME_CUE =
      Pattern.compile(
          "(?<![\\p{L}])(?:"
              + String.join(
                  "|",
                  "makl[eé]ř(?:ka|ky|ce|ku|kou|e|i|em|ovi)?",
                  "makler(?:ka)?",
                  "kontaktujte(?:\\s+(?:prosím|nás|mě|mne))?",
                  "kontaktovat",
                  "kontakt",
                  "(?:za)?volejte(?:\\s+(?:prosím|nám|mi))?",
                  "jmenuji\\s+se",
                  "kontaktn[íi]\\s+osob(?:a|ou|y|u|ě)",
                  "prod[aá]vaj[íi]c[íi](?:ho|m|mu)?",
                  "majitel(?:ka|ky|ce|ku|kou|e|i|em|ovi)?",
                  "zastoupen[íi]",
                  "s\\s+pozdravem",
                  "s\\s+[úu]ctou",
                  "obra[tť]te\\s+se\\s+na",
                  "informace\\s+(?:pod[aá]|poskytne)",
                  "pan(?:a|u|em|í)?",
                  "slečn(?:a|y|u|ou|ě)")
              + ")(?![\\p{L}])",
          FLAGS);

  /**
   * The words of a name: titles, one to five capitalised words (an initial such as "St." may stand
   * between them), titles. Only horizontal spaces between them, also thin and non-breaking ones
   * (FIX-C).
   */
  private static final String NAME_SEQUENCE =
      "((?:"
          + TITLE
          + "\\.?,?\\h{1,10}){0,3}"
          + NAME_WORD
          + "(?:\\h{1,10}(?:\\p{Lu}\\p{Ll}?\\.\\h{1,10})?"
          + NAME_WORD
          + "){0,4}"
          + POST_TITLE
          + "{0,2})";

  /**
   * The name after a cue (group 1), on the same line: only spaces, a colon, a comma or a dash in
   * between, never a line break or a full stop (FIX-C).
   */
  private static final Pattern NAME_AFTER_CUE =
      Pattern.compile("(?:\\h|[:,\\-–—]){0,10}" + NAME_SEQUENCE, NAME_FLAGS);

  /**
   * The name after a cue at the end of a line, on the next line, when the name is all that line
   * holds: a signature ("Vaše makléřka\nIng. Jana Ukázková"). Strong cues only (FIX-C).
   */
  private static final Pattern NAME_ON_NEXT_LINE =
      Pattern.compile(
          "\\h*+[:,]?\\h*+\\R\\h*+" + NAME_SEQUENCE + "\\h*+[.,]?\\h*+(?=\\R|$)", NAME_FLAGS);

  /**
   * Cues that are often followed by ordinary words ("od majitele: Elektrické vytápění", "s majiteli
   * Počet bytů", "Kontakt - Byt je možné …"): their name needs a title, a known given name, or a
   * surname in "-ová" after another capitalised word (FIX-C).
   */
  private static final Pattern WEAK_CUE =
      Pattern.compile(
          "kontakt|majitel\\p{L}*|prod[aá]vaj[íi]c\\p{L}*|(?:v\\s+)?zastoupen[íi]", FLAGS);

  /** An initial between the words of a name: "Petr St. Vzorek". */
  private static final Pattern INITIAL = Pattern.compile("\\p{Lu}\\p{Ll}?\\.", NAME_FLAGS);

  /** A name placeholder followed by more name words on its line: "[jméno] Vzorek" (FIX-C). */
  private static final Pattern PLACEHOLDER_AND_NAME =
      Pattern.compile(
          Pattern.quote("[jméno]") + "((?:\\h{1,10}" + NAME_WORD + "){1,3})", NAME_FLAGS);

  /** An Instagram-style handle, "@jana.ukazkova.reality": personal data (FIX-C). */
  private static final Pattern HANDLE =
      Pattern.compile(
          "(?<![\\p{L}\\p{N}._%+\\-@])@[\\p{L}\\p{N}_](?:[\\p{L}\\p{N}._]{0,38}[\\p{L}\\p{N}_])?"
              + "(?![\\p{L}\\p{N}@])",
          NAME_FLAGS);

  /**
   * A capitalised word (group 2) followed by a capitalised word (group 3), with optional titles
   * before (group 1). The second word is in a look-ahead, so overlapping pairs are all seen.
   */
  private static final Pattern NAME_PAIR =
      Pattern.compile(
          NO_WORD_BEFORE
              + "((?:"
              + TITLE
              + "\\.?\\h{1,10}){0,3})(\\p{Lu}\\p{Ll}++)(?=\\h{1,10}(?:\\p{Lu}\\p{Ll}?\\.\\h{1,10})?("
              + NAME_WORD
              + ")"
              + NO_WORD_AFTER
              + ")",
          NAME_FLAGS);

  private static final Pattern WORD = Pattern.compile(NAME_WORD, NAME_FLAGS);

  /** A street or place word right before a name: then it is an address, not a person. */
  private static final Pattern PLACE_BEFORE =
      Pattern.compile(
          "(?<![\\p{L}])(?:ulice|ulici|ulicí|ul|náměstí|nám|třída|třídě|tř|nábřeží|nábř|sady|park"
              + "|parku|sídliště|sídl|kolonie|most|sv|svatého|svaté|svatý|škola|školy|zš|mš"
              + "|gymnázium|gymnázia|nemocnice|stadion|kostel|kostela|lokalita|lokalitě)"
              + "\\.?\\s{1,3}$",
          FLAGS);

  /** A house number right after a name ("Jan Novák 12", "… 1234/5"): an address. */
  private static final Pattern HOUSE_NUMBER_AFTER =
      Pattern.compile("^,?\\s{1,3}\\d{1,4}[a-zA-Z]?(?:/\\d{1,4}[a-zA-Z]?)?(?![\\p{N}])");

  /** How far back {@link #PLACE_BEFORE} looks. */
  private static final int PLACE_LOOKBACK = 16;

  /**
   * Capitalised words that are never a name after a cue (lower case, no diacritics): pronouns,
   * listing vocabulary, contact words, weekdays, company words and the larger towns of the region.
   */
  private static final Set<String> NOT_A_NAME =
      Set.of(
          "vas",
          "vase",
          "vam",
          "nas",
          "nase",
          "nam",
          "tym",
          "team",
          "realitni",
          "reality",
          "realitka",
          "realit",
          "kancelar",
          "rk",
          "spolecnost",
          "firma",
          "agentura",
          "ceska",
          "cesky",
          "ceske",
          "statutarni",
          "mesto",
          "obec",
          "kraj",
          "tel",
          "telefon",
          "telefonu",
          "telefonicky",
          "mobil",
          "email",
          "mail",
          "web",
          "www",
          "info",
          "adresa",
          "pobocka",
          "kontakt",
          "kontaktujte",
          "volejte",
          "prosim",
          "dekuji",
          "dekujeme",
          "pro",
          "na",
          "ve",
          "nebo",
          "ihned",
          "nevahejte",
          "kdykoli",
          "kdykoliv",
          "dotazy",
          "prohlidky",
          "prohlidku",
          "prohlidka",
          "byt",
          "dum",
          "rodinny",
          "pozemek",
          "cena",
          "prodej",
          "prodam",
          "nabizim",
          "nabizime",
          "vlastnictvi",
          "nemovitost",
          "nemovitosti",
          "po",
          "ut",
          "st",
          "ct",
          "pa",
          "so",
          "ne",
          "pondeli",
          "utery",
          "streda",
          "ctvrtek",
          "patek",
          "sobota",
          "nedele",
          "re",
          "max",
          "remax",
          "century",
          "group",
          "estate",
          "invest",
          "holding",
          "development",
          "partners",
          "partner",
          "real",
          "finance",
          "home",
          "homes",
          "bydleni",
          "consulting",
          "services",
          "sluzby",
          "properties",
          "property",
          "agency",
          "ostrava",
          "opava",
          "havirov",
          "karvina",
          "frydek",
          "mistek",
          "trinec",
          "bohumin",
          "orlova",
          "poruba",
          "novy",
          "jicin",
          "koprivnice",
          "krnov",
          "bruntal",
          "studenka",
          "praha",
          "brno",
          "olomouc",
          "zlin",
          "slezska",
          "moravskoslezsky",
          // FIX-C: towns and quarters of the region that are no surnames
          "hlucin",
          "bilovec",
          "vitkov",
          "kravare",
          "petrvald",
          "frenstat",
          "pribor",
          "fulnek",
          "odry",
          "rymarov",
          "senov",
          "rychvald",
          "bolatice",
          "jablunkov",
          "tesin",
          "frydlant",
          "ostravice",
          "celadna",
          "paskov",
          "brusperk",
          "klimkovice",
          "stramberk",
          "mosnov",
          "hukvaldy",
          "vitkovice",
          "zabreh",
          "hrabuvka",
          "privoz",
          "svinov",
          "kuncice",
          "kuncicky",
          "michalkovice",
          "radvanice",
          "bartovice",
          "petrkovice",
          "hostalkovice",
          "polanka",
          "proskovice",
          "vyskovice",
          "hrabova",
          "hermanice",
          "muglinov",
          "marianske",
          "pustkovec",
          "martinov",
          "dubina",
          "lhotka",
          "darkovice",
          "koberice",
          "silherovice",
          "ludgerovice",
          "markvartovice",
          "vresina",
          "dolni",
          "horni",
          "moravska",
          "slezske",
          "lutyne",
          "lubojaty");

  /**
   * Capitalised words (lower case, with diacritics) that start a sentence or name a listing detail
   * and are never a name: "Rádi Vám …", "Tato nemovitost …", "Počet bytů", "Evidenční číslo"
   * (FIX-C). Checked with diacritics, so a surname without them ("Rada") stays a name.
   */
  private static final Set<String> NOT_A_NAME_EXACT =
      Set.of(
          "rádi",
          "ráda",
          "rád",
          "vám",
          "vás",
          "těšíme",
          "těším",
          "těšit",
          "děkujeme",
          "děkuji",
          "prosím",
          "nabízíme",
          "nabízím",
          "nabízí",
          "prodej",
          "prodám",
          "prodáme",
          "cena",
          "tato",
          "tento",
          "toto",
          "tyto",
          "tímto",
          "ten",
          "ta",
          "to",
          "evidenční",
          "počet",
          "číslo",
          "neplatíte",
          "domluvte",
          "přijďte",
          "napište",
          "pište",
          "zavolejte",
          "budu",
          "budeme",
          "více",
          "další",
          "bližší",
          "dobrý",
          "dobrá",
          "dobré",
          "jsme",
          "jsem",
          "jedná",
          "nachází",
          "nyní",
          "navíc",
          "také",
          "celý",
          "celá",
          "celé",
          "jeden",
          "jedna",
          "jedno",
          "dva",
          "dvě",
          "tři",
          "čtyři",
          "pět",
          "šest",
          "sedm",
          "osm",
          "devět",
          "deset",
          "dvacet",
          "několik",
          "objekt",
          "stav",
          "typ",
          "plocha",
          "podlaží",
          "patro",
          "garáž",
          "sklep",
          "balkon",
          "lokalita",
          "dispozice",
          "součástí",
          "kupující",
          "zájemci",
          "zájemce",
          "uvedené",
          "veškeré",
          "provize",
          "informace",
          "vybavení",
          "pozemek",
          "zahrada",
          "okna",
          "střecha",
          "fasáda",
          "kotel",
          "plyn",
          "voda",
          "elektřina",
          "kanalizace",
          "topení",
          "vytápění",
          "podlahy",
          "koupelna",
          "kuchyň",
          "interiér",
          "exteriér",
          "prohlídka",
          "prohlídky",
          "neváhejte",
          "kontaktujte",
          "volejte",
          "ihned",
          "můžete",
          "máte",
          "chcete",
          "hledáte",
          "přímý",
          "přímo",
          "bez",
          "dům",
          "byt",
          "rodinný",
          "nemovitost",
          "výhodou",
          "vaše",
          "váš",
          "naše",
          "náš",
          "jeho",
          "její",
          "jejich");

  /**
   * Word starts (lower case, no diacritics) of building-feature and listing vocabulary: a
   * capitalised "Rekonstrukce", "Zateplený", "Elektrické" or "Plynové" is never a name, so
   * redaction never changes what the feature extractor reads (FIX-C).
   */
  private static final List<String> VOCABULARY_STEMS =
      List.of(
          "makler",
          "majitel",
          "prodavajic",
          "kontakt",
          "telefon",
          "zajemc",
          "realit",
          "rekonstru",
          "zrekonstru",
          "zatepl",
          "nezatepl",
          "vytapen",
          "elektrick",
          "elektroinst",
          "elektrin",
          "energetick",
          "novostavb",
          "tepeln",
          "cerpadl",
          "kanalizac",
          "dispozic",
          "hypotek",
          "financov",
          "prohlid",
          "fotovolt",
          "izolac",
          "ustredn",
          "centraln",
          "dalkov",
          "plynov",
          "solarn",
          "rekuperac",
          "klimatizac",
          "revitaliz",
          "moderniz",
          "podlahov",
          "kondenzacn",
          "akumulacn",
          "primotop",
          "krbov",
          "kachlov",
          "pelet",
          "puvodn",
          "kompletn",
          "castecn",
          "celkov",
          "nadzemn",
          "podzemn",
          "vlastnictv",
          "druzstevn");

  private static final JsonMapper JSON = JsonMapper.shared();

  private PiiRedactor() {}

  // --- public API -------------------------------------------------------------------------------

  /**
   * {@code text} with e-mail addresses, phone numbers and personal names replaced and cut to
   * {@value #MAX_TEXT_LENGTH} characters; null stays null.
   */
  public static String redact(String text) {
    return capped(text, s -> redactNames(redactPhones(redactEmails(s))));
  }

  /**
   * {@code text} with e-mail addresses and phone numbers replaced, names kept: for addresses, where
   * a street is often named after a person ("Jana Palacha 12"). Cut like {@link #redact}.
   */
  public static String redactContacts(String text) {
    return capped(text, s -> redactPhones(redactEmails(s)));
  }

  /** {@link #redactUrl(String, String)} without a known ID. */
  public static String redactUrl(String url) {
    return redactUrl(url, null);
  }

  /**
   * A stored listing URL without personal data. A path segment that contains a phone number or an
   * e-mail address (sites build slugs from the title: {@code
   * /inzerat/900000025/volejte-603-123-456.php}) is replaced by {@value #URL_SLUG}, keeping its
   * file extension and a leading {@code id} ({@code 9000033-nabidka-…} → {@code 9000033-x}).
   * Segments that are an ID (digits, long hex) stay, so the URL still names the listing; bazos
   * serves {@code /inzerat/<id>/x.php} as the ad. A bazos ad URL always becomes exactly that, its
   * slug being the seller's free text. A query or fragment with an e-mail address is dropped.
   * Otherwise the URL is returned unchanged.
   *
   * @param url the URL, or null
   * @param id the listing's external ID, never taken for a phone number; may be null
   */
  public static String redactUrl(String url, String id) {
    if (url == null || url.isEmpty()) {
      return url;
    }
    Matcher bazos = BAZOS_AD_URL.matcher(url);
    if (bazos.find()) {
      String rest = url.substring(bazos.end());
      if (!rest.isEmpty() && !findEmails(percentDecode(rest)).isEmpty()) {
        rest = "";
      }
      String out = bazos.group(1) + "/inzerat/" + bazos.group(2) + "/" + URL_SLUG + ".php" + rest;
      return out.equals(url) ? url : out;
    }
    int scheme = url.indexOf("://");
    int pathStart = url.indexOf('/', scheme < 0 ? 0 : scheme + 3);
    if (pathStart < 0) {
      return url;
    }
    int restStart = url.length();
    for (int i = pathStart; i < url.length(); i++) {
      char c = url.charAt(i);
      if (c == '?' || c == '#') {
        restStart = i;
        break;
      }
    }
    String keep = id == null || id.isBlank() ? null : id.strip();
    String[] segments = url.substring(pathStart, restStart).split("/", -1);
    StringBuilder out = new StringBuilder(url.length()).append(url, 0, pathStart);
    boolean changed = false;
    for (int i = 0; i < segments.length; i++) {
      if (i > 0) {
        out.append('/');
      }
      String redacted = redactSegment(segments[i], keep);
      changed |= !redacted.equals(segments[i]);
      out.append(redacted);
    }
    String rest = url.substring(restStart);
    if (!rest.isEmpty() && !findEmails(percentDecode(rest)).isEmpty()) {
      rest = "";
      changed = true;
    }
    return changed ? out.append(rest).toString() : url;
  }

  /**
   * Redacts every string value of a JSON object with {@link #redact} and serialises it again.
   *
   * @return the redacted object, or null if {@code json} is null, not valid JSON or not an object
   */
  public static String redactJsonObject(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JacksonException e) {
      return null;
    }
    if (root == null || !root.isObject()) {
      return null;
    }
    redactNode(root);
    return JSON.writeValueAsString(root);
  }

  // --- length cap -------------------------------------------------------------------------------

  private static String capped(String text, UnaryOperator<String> redaction) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    boolean cut = text.length() > MAX_TEXT_LENGTH;
    String s = redaction.apply(cut ? preCut(text) : text);
    if (!cut && s.length() <= MAX_TEXT_LENGTH) {
      return s;
    }
    int end = Math.min(s.length(), MAX_TEXT_LENGTH - ELLIPSIS.length());
    if (end < s.length()) {
      // cut at a word boundary, so no fragment of a word can turn into a new match next time
      for (int i = end; i > end - 100 && i > 0; i--) {
        if (Character.isWhitespace(s.charAt(i))) {
          end = i;
          break;
        }
      }
      if (Character.isHighSurrogate(s.charAt(end - 1))) {
        end--;
      }
    }
    return s.substring(0, end).stripTrailing() + ELLIPSIS;
  }

  /**
   * The start of an over-long text, a little longer than the cap and ending at a whitespace, so
   * that no phone number or e-mail address is cut in half before it is redacted.
   */
  private static String preCut(String text) {
    int limit = Math.min(text.length() - 1, MAX_TEXT_LENGTH + 200);
    int end = limit;
    for (int i = limit; i > MAX_TEXT_LENGTH; i--) {
      if (Character.isWhitespace(text.charAt(i))) {
        end = i;
        break;
      }
    }
    if (Character.isHighSurrogate(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end);
  }

  // --- e-mail -----------------------------------------------------------------------------------

  static String redactEmails(String s) {
    List<int[]> spans = findEmails(s);
    return spans.isEmpty() ? s : replaceSpans(s, spans, EMAIL_PLACEHOLDER);
  }

  /**
   * {start, end} of every e-mail address in {@code s}, in order and not overlapping. Linear: finds
   * each "@" (or its spelled-out form) once, then looks at most {@value #MAX_LOCAL_PART} characters
   * back and one bounded domain forward. (A single regular expression with an unbounded local part
   * took quadratic time on "a.a.a.…" without an "@".)
   */
  static List<int[]> findEmails(String s) {
    List<int[]> spans = new ArrayList<>();
    Matcher at = AT.matcher(s);
    Matcher domain = DOMAIN.matcher(s);
    int consumed = 0;
    while (at.find()) {
      if (at.start() < consumed) {
        continue;
      }
      int start = at.start();
      int floor = Math.max(consumed, at.start() - MAX_LOCAL_PART);
      while (start > floor && isLocalPartChar(s.charAt(start - 1))) {
        start--;
      }
      if (start == at.start()) {
        continue;
      }
      domain.region(at.end(), s.length());
      if (!domain.lookingAt()) {
        continue;
      }
      spans.add(new int[] {start, domain.end()});
      consumed = domain.end();
    }
    return spans;
  }

  private static boolean isLocalPartChar(char c) {
    return Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '%' || c == '+' || c == '-';
  }

  // --- phones -----------------------------------------------------------------------------------

  /**
   * Replaces phones until nothing changes (at most three passes): a number that follows a redacted
   * one ("603 123 456 777 654 321") is found in the next pass.
   */
  static String redactPhones(String text) {
    String s = text;
    for (int pass = 0; pass < 3; pass++) {
      String next = phonePass(s);
      if (next.equals(s)) {
        break;
      }
      s = next;
    }
    return s;
  }

  private static String phonePass(String text) {
    String s = text;
    for (Pattern phone : PHONES) {
      List<int[]> urls = urlSpans(s);
      String current = s;
      s =
          phone
              .matcher(s)
              .replaceAll(m ->
                  overlapsAny(urls, m.start(), m.end())
                          || (phone == NATIONAL && !aPhoneDespiteMoreDigits(current, m))
                      ? Matcher.quoteReplacement(m.group())
                      : Matcher.quoteReplacement(PHONE_PLACEHOLDER));
    }
    String current = s;
    List<int[]> urls = urlSpans(current);
    return CUED_PHONE
        .matcher(current)
        .replaceAll(m ->
            Matcher.quoteReplacement(
                overlapsAny(urls, m.start(1), m.end(1))
                    ? m.group()
                    : current.substring(m.start(), m.start(1)) + PHONE_PLACEHOLDER));
  }

  /**
   * A national number followed by more digits is a phone only after a phone cue ("Volejte 603 123
   * 456 7 dní") or when the digits make another complete number ("603 123 456 777 654 321");
   * otherwise it is part of a longer number or an amount (FIX-C).
   */
  private static boolean aPhoneDespiteMoreDigits(String s, MatchResult m) {
    if (!MORE_DIGITS.matcher(s).region(m.end(), s.length()).lookingAt()) {
      return true;
    }
    return CUE_BEFORE.matcher(s).region(Math.max(0, m.start() - CUE_LOOKBACK), m.start()).find()
        || ANOTHER_PHONE.matcher(s).region(m.end(), s.length()).lookingAt();
  }

  /** {start, end} of every URL-like token of {@code s}. */
  private static List<int[]> urlSpans(String s) {
    List<int[]> spans = new ArrayList<>();
    Matcher m = URL.matcher(s);
    while (m.find()) {
      spans.add(new int[] {m.start(), m.end()});
    }
    return spans;
  }

  /** True if [start, end) overlaps one of the spans. */
  private static boolean overlapsAny(List<int[]> spans, int start, int end) {
    for (int[] span : spans) {
      if (start < span[1] && end > span[0]) {
        return true;
      }
    }
    return false;
  }

  // --- names ------------------------------------------------------------------------------------

  static String redactNames(String text) {
    String s = HANDLE.matcher(text).replaceAll(Matcher.quoteReplacement(NAME_PLACEHOLDER));
    List<int[]> spans = new ArrayList<>();
    cuedNames(s, spans);
    pairedNames(s, spans);
    String out = spans.isEmpty() ? s : replaceSpans(s, merge(spans), NAME_PLACEHOLDER);
    return surnamesAfterPlaceholders(out);
  }

  /**
   * "[jméno] Vzorek": name words right after a placeholder on its line are the rest of the name (a
   * surname left by an earlier redaction, "Kontaktní osoba: [jméno] Vzorek"; FIX-C).
   */
  private static String surnamesAfterPlaceholders(String s) {
    if (!s.contains(NAME_PLACEHOLDER)) {
      return s;
    }
    return PLACEHOLDER_AND_NAME
        .matcher(s)
        .replaceAll(m -> {
          int keep = m.start(1);
          Matcher word = WORD.matcher(s).region(m.start(1), m.end(1));
          while (word.find() && isNameWord(word.group())) {
            keep = word.end();
          }
          return Matcher.quoteReplacement(NAME_PLACEHOLDER + s.substring(keep, m.end()));
        });
  }

  /**
   * Names after a contact cue: the capitalised words up to the first one that is not a name, on the
   * cue's line (or a signature line of its own after a strong cue). A weak cue ("majitel",
   * "kontakt", "prodávající", "zastoupení") needs a title, a known given name or a surname in
   * "-ová" (FIX-C).
   */
  private static void cuedNames(String s, List<int[]> spans) {
    Matcher cue = NAME_CUE.matcher(s);
    Matcher sameLine = NAME_AFTER_CUE.matcher(s);
    Matcher nextLine = NAME_ON_NEXT_LINE.matcher(s);
    while (cue.find()) {
      boolean weak = WEAK_CUE.matcher(cue.group()).matches();
      Matcher name;
      if (sameLine.region(cue.end(), s.length()).lookingAt()) {
        name = sameLine;
      } else if (!weak && nextLine.region(cue.end(), s.length()).lookingAt()) {
        name = nextLine;
      } else {
        continue;
      }
      int[] span = nameSpan(s, name.start(1), name.end(1), weak);
      if (span != null) {
        spans.add(span);
      }
    }
  }

  /**
   * The name among the words at [start, end): titles and initials are kept, a word that is no name
   * ends it, a non-name between two names stays only if it is a given name too ("Tomáš Max
   * Vzorek"). Null if there is no name, or a weak cue's name has no title, known given name or
   * "-ová" surname.
   */
  private static int[] nameSpan(String s, int start, int end, boolean weak) {
    List<MatchResult> words = WORD.matcher(s).region(start, end).results().toList();
    int last = -1;
    int names = 0;
    boolean title = false;
    boolean all = true;
    String first = null;
    String lastName = null;
    for (int i = 0; i < words.size(); i++) {
      MatchResult w = words.get(i);
      String word = w.group();
      boolean initial =
          INITIAL.matcher(s).region(w.start(), Math.min(s.length(), w.end() + 1)).matches();
      if (TITLE_WORD.matcher(word).matches()) {
        title = true;
        last = w.end();
        continue;
      }
      if (initial && names > 0) {
        last = w.end() + 1;
        continue;
      }
      boolean nameWord = isNameWord(word);
      if (!nameWord
          && names > 0
          && MIDDLE_NAMES.contains(CzechGivenNames.plain(word))
          && i + 1 < words.size()
          && isNameWord(words.get(i + 1).group())) {
        nameWord = true; // "Tomáš Max Vzorek"
      }
      if (!nameWord) {
        all = false;
        break;
      }
      if (first == null) {
        first = word;
      }
      lastName = word;
      names++;
      last = w.end();
    }
    if (names == 0) {
      return null;
    }
    if (weak
        && !title
        && !CzechGivenNames.isGivenName(first)
        && !(names >= 2 && lastName.endsWith("ová"))) {
      return null;
    }
    // the whole match when every word was taken (post-titles such as "Ph.D." included)
    return new int[] {start, all ? end : last};
  }

  /** "Jan Novák", "Ing. Jana Nováková": a given name and a surname, outside addresses. */
  private static void pairedNames(String s, List<int[]> spans) {
    Matcher m = NAME_PAIR.matcher(s);
    Matcher place = PLACE_BEFORE.matcher(s).useTransparentBounds(true);
    Matcher number = HOUSE_NUMBER_AFTER.matcher(s);
    while (m.find()) {
      String given = m.group(2);
      String surname = m.group(3);
      boolean male = CzechGivenNames.isMale(given);
      boolean female = !male && CzechGivenNames.isFemale(given) && surname.endsWith("á");
      if (!(male || female)
          || !isNameWord(given)
          || !isNameWord(surname)
          || CzechGivenNames.isMale(surname)) {
        continue;
      }
      int start = m.start(1);
      int end = m.end(3);
      if (place.region(Math.max(0, start - PLACE_LOOKBACK), start).find()
          || number.region(end, s.length()).find()) {
        continue;
      }
      spans.add(new int[] {start, end});
    }
  }

  /**
   * A capitalised word that may be (part of) a name: not listing, contact or company vocabulary.
   */
  private static boolean isNameWord(String word) {
    for (String part : word.split("-")) {
      String plain = CzechGivenNames.plain(part);
      if (NOT_A_NAME.contains(plain)
          || NOT_A_NAME_EXACT.contains(part.toLowerCase(Locale.ROOT))
          || VOCABULARY_STEMS.stream().anyMatch(plain::startsWith)) {
        return false;
      }
    }
    return true;
  }

  // --- URLs -------------------------------------------------------------------------------------

  /** A path segment that is an ID: digits, or a long hex string (idnes ObjectIds). */
  private static final Pattern ID_SEGMENT = Pattern.compile("\\d+|[0-9a-fA-F]{16,}");

  /** A file extension kept on a replaced slug. */
  private static final Pattern EXTENSION =
      Pattern.compile("\\.(?:php|html?|aspx?|jsp)$", Pattern.CASE_INSENSITIVE);

  private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+", NAME_FLAGS);

  private static String redactSegment(String segment, String id) {
    if (segment.isEmpty()) {
      return segment;
    }
    String decoded = percentDecode(segment);
    if (decoded.equals(id) || ID_SEGMENT.matcher(decoded).matches()) {
      return segment;
    }
    Matcher ext = EXTENSION.matcher(segment);
    String extension = ext.find() ? ext.group() : "";
    String stem = percentDecode(segment.substring(0, segment.length() - extension.length()));
    String lead = null;
    if (id != null
        && stem.length() > id.length()
        && stem.startsWith(id)
        && !Character.isLetterOrDigit(stem.charAt(id.length()))) {
      lead = id;
      stem = stem.substring(id.length());
    }
    if (!slugHasContact(stem, id)) {
      return segment;
    }
    return (lead == null ? "" : lead + "-") + URL_SLUG + extension;
  }

  /**
   * True if a decoded slug names an e-mail address or a phone number. Slugs lose the grouping of a
   * number ("byt-3-1-volejte-603-123-456"), so any run of number tokens that joins up to nine
   * digits starting with 2–9 (with an optional 420/421/00420 prefix) counts.
   */
  private static boolean slugHasContact(String slug, String id) {
    if (!findEmails(slug).isEmpty()) {
      return true;
    }
    List<String> run = new ArrayList<>();
    for (MatchResult t : TOKEN.matcher(slug).results().toList()) {
      String token = t.group();
      if (token.chars().allMatch(c -> c >= '0' && c <= '9') && !token.equals(id)) {
        run.add(token);
        if (runHasPhone(run)) {
          return true;
        }
      } else {
        run.clear();
      }
    }
    return false;
  }

  /** True if the tokens ending at the last one join up to a phone number. */
  private static boolean runHasPhone(List<String> run) {
    StringBuilder digits = new StringBuilder();
    for (int i = run.size() - 1; i >= 0 && digits.length() <= 14; i--) {
      digits.insert(0, run.get(i));
      if (isPhoneDigits(digits.toString())) {
        return true;
      }
    }
    return false;
  }

  private static boolean isPhoneDigits(String digits) {
    String d = digits.startsWith("00") ? digits.substring(2) : digits;
    if (d.length() == 12 && (d.startsWith("420") || d.startsWith("421"))) {
      d = d.substring(3);
    }
    return d.length() == 9 && d.charAt(0) >= '2' && d.charAt(0) <= '9';
  }

  /** Decodes {@code %XX} UTF-8 escapes; a malformed escape and {@code +} stay as they are. */
  static String percentDecode(String s) {
    if (s.indexOf('%') < 0) {
      return s;
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c == '%' && i + 2 < s.length()) {
        int hi = Character.digit(s.charAt(i + 1), 16);
        int lo = Character.digit(s.charAt(i + 2), 16);
        if (hi >= 0 && lo >= 0) {
          out.write(hi * 16 + lo);
          i += 3;
          continue;
        }
      }
      int cp = s.codePointAt(i);
      out.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));
      i += Character.charCount(cp);
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  // --- helpers ----------------------------------------------------------------------------------

  /** Merges overlapping or touching spans; the result is sorted. */
  private static List<int[]> merge(List<int[]> spans) {
    List<int[]> sorted = new ArrayList<>(spans);
    sorted.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(b[1], a[1]));
    List<int[]> merged = new ArrayList<>();
    for (int[] span : sorted) {
      int[] last = merged.isEmpty() ? null : merged.getLast();
      if (last != null && span[0] <= last[1]) {
        last[1] = Math.max(last[1], span[1]);
      } else {
        merged.add(new int[] {span[0], span[1]});
      }
    }
    return merged;
  }

  /** {@code s} with each of the sorted, disjoint spans replaced by {@code placeholder}. */
  private static String replaceSpans(String s, List<int[]> spans, String placeholder) {
    StringBuilder out = new StringBuilder(s.length());
    int at = 0;
    for (int[] span : spans) {
      out.append(s, at, span[0]).append(placeholder);
      at = span[1];
    }
    return out.append(s, at, s.length()).toString();
  }

  private static void redactNode(JsonNode node) {
    if (node instanceof ObjectNode object) {
      for (String name : new ArrayList<>(object.propertyNames())) {
        JsonNode value = object.get(name);
        if (value.isString()) {
          String redacted = redact(value.stringValue());
          if (!redacted.equals(value.stringValue())) {
            object.set(name, StringNode.valueOf(redacted));
          }
        } else {
          redactNode(value);
        }
      }
    } else if (node instanceof ArrayNode array) {
      for (int i = 0; i < array.size(); i++) {
        JsonNode value = array.get(i);
        if (value.isString()) {
          array.set(i, StringNode.valueOf(redact(value.stringValue())));
        } else {
          redactNode(value);
        }
      }
    }
  }
}
