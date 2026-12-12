package cz.propertytracker.source.common;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether a seller or brand label names a company (a legal entity we may store as {@code
 * agencyName}) rather than a person (never stored). Every adapter uses it for its seller and brand
 * labels.
 *
 * <p>Company markers: legal forms (s.r.o., spol. s r.o., a.s., v.o.s., k.s., o.p.s., z.s., GmbH,
 * Ltd.), "realit…", "RK", RE/MAX, Century 21, holding, invest, development, group, estate,
 * property, agentura, kancelář, družstvo, byty, domy, nemovitosti.
 *
 * <p>Independent brokers label their listings with their own name, and mixed labels combine a
 * person (or a job title) with a brand: "Jan Novák - XY REALITY", "XY REALITY - Jan Novák", "Jana
 * Nováková, realitní makléřka", "Jana Nováková Reality". So a label is split at " - " (also en/em
 * dash) and commas, and parts that look like a person are dropped: a person's name (one to four
 * capitalised words, or two to four all-caps words, optionally with degrees), a degree, a job title
 * ("realitní makléřka", "specialista", "poradce") or a common given name followed by a capitalised
 * surname ("Jana Nováková Reality"). A legal form stays with the part before it. A part with a
 * legal form is always a company ("Jana Nováková reality s.r.o." is a legal entity), unless it is
 * only a job title. What is left is a company only if it carries a company marker.
 *
 * <p>When in doubt the answer is no: a person's name must never be stored.
 */
public final class AgencyNames {

  private static final int FLAGS =
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

  private static final Pattern COMPANY =
      Pattern.compile(
          String.join(
              "|",
              "s\\.\\s?r\\.\\s?o\\.?",
              "\\bsro\\b",
              "\\bspol\\.",
              "(?<![\\p{L}])a\\.\\s?s\\.?(?![\\p{L}])",
              "(?<![\\p{L}])v\\.\\s?o\\.\\s?s\\.?",
              "(?<![\\p{L}])k\\.\\s?s\\.(?![\\p{L}])",
              "(?<![\\p{L}])o\\.\\s?p\\.\\s?s\\.?",
              "(?<![\\p{L}])z\\.\\s?s\\.(?![\\p{L}])",
              "\\bgmbh\\b",
              "\\bltd\\b",
              "\\binc\\.?(?![\\p{L}])",
              "realit",
              "\\brk\\b",
              "re\\s?/?\\s?max",
              "century\\s?21",
              "holding",
              "invest",
              "develop",
              "\\bgroup\\b",
              "estate",
              "propert",
              "agentur",
              "kancelá",
              "družstv",
              "\\bbyty\\b",
              "\\bdomy\\b",
              "nemovitost"),
          FLAGS);

  /** Separators inside a label: " - " (also en/em dash) and commas. */
  private static final Pattern SEPARATOR = Pattern.compile("\\s+[-–—]\\s+|\\s*,\\s*");

  private static final String DEGREE =
      "(?:Ing|Mgr|Bc|BcA|MgA|JUDr|MUDr|MVDr|PhDr|RNDr|Dr|doc|prof)";
  private static final String NAME_WORD = "(?:\\p{Lu}\\p{Ll}+(?:-\\p{Lu}\\p{Ll}+)?)";
  private static final String CAPS_WORD = "(?:\\p{Lu}{2,}(?:-\\p{Lu}{2,})?)";

  /** One to four capitalised words (a first name and surname), optionally with degrees. */
  private static final Pattern PERSON_NAME =
      Pattern.compile(
          "(?:" + DEGREE + "\\.?\\s*)*" + NAME_WORD + "(?:\\s+" + NAME_WORD + "){0,3}",
          Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

  /** Two to four all-caps words ("JAN NOVÁK"); a single all-caps word is a brand ("ESO"). */
  private static final Pattern PERSON_CAPS =
      Pattern.compile(
          "(?:" + DEGREE + "\\.?\\s*)*" + CAPS_WORD + "(?:\\s+" + CAPS_WORD + "){1,3}",
          Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

  /** A degree on its own after a name ("Ph.D."). */
  private static final Pattern DEGREE_ONLY =
      Pattern.compile(
          "(?:Ph\\.\\s?D\\.|MBA|DiS\\.|CSc\\.|LL\\.M\\.|MSc\\.?)", Pattern.UNICODE_CASE);

  /** A legal form on its own ("s.r.o.", "a. s.", "spol. s r.o."): it belongs to the part before. */
  private static final Pattern LEGAL_FORM_ONLY =
      Pattern.compile(
          "(?:spol\\.\\s*)?(?:s\\.\\s?r\\.\\s?o\\.?|a\\.\\s?s\\.?|v\\.\\s?o\\.\\s?s\\.?|k\\.\\s?s\\.?"
              + "|o\\.\\s?p\\.\\s?s\\.?|z\\.\\s?s\\.?|z\\.\\s?ú\\.?|gmbh|ltd\\.?|inc\\.?|s\\.\\s?e\\.?)",
          FLAGS);

  /** A legal form anywhere in a part. */
  private static final Pattern LEGAL_FORM =
      Pattern.compile(
          "(?<![\\p{L}])(?:s\\.\\s?r\\.\\s?o\\.?|spol\\.|a\\.\\s?s\\.|v\\.\\s?o\\.\\s?s\\.|k\\.\\s?s\\."
              + "|o\\.\\s?p\\.\\s?s\\.|z\\.\\s?s\\.|gmbh|ltd|inc\\.)(?![\\p{L}])",
          FLAGS);

  /**
   * A job title instead of a company: "realitní makléřka", "realitní specialista", "Makléř …". A
   * part with one of these words and no legal form describes a person, never an agency.
   */
  private static final Pattern JOB_TITLE =
      Pattern.compile(
          "makl[eé]ř|makler|specialist|poradce|poradkyn|konzultant|\\bagent(?:ka)?\\b"
              + "|obchodn\\w*\\s+s\\s+nemovitost|zprostředkovatel",
          FLAGS);

  /**
   * Common Czech and Slovak given names (lower case, without diacritics). A label part without a
   * legal form that contains "&lt;given name&gt; &lt;Surname&gt;" ("Jana Nováková Reality",
   * "Investice Petr Vzorový") is an independent broker's name, never stored.
   */
  private static final Set<String> GIVEN_NAMES =
      Set.of(
          // male
          "adam",
          "ales",
          "alexandr",
          "alois",
          "andrej",
          "antonin",
          "bohdan",
          "bohumil",
          "bohuslav",
          "bronislav",
          "bretislav",
          "dalibor",
          "daniel",
          "david",
          "denis",
          "dominik",
          "dusan",
          "eduard",
          "emil",
          "erik",
          "filip",
          "frantisek",
          "hynek",
          "igor",
          "ivan",
          "ivo",
          "jakub",
          "jan",
          "jaromir",
          "jaroslav",
          "jindrich",
          "jiri",
          "josef",
          "jozef",
          "juraj",
          "kamil",
          "karel",
          "kristof",
          "ladislav",
          "leos",
          "libor",
          "lubomir",
          "lubos",
          "ludek",
          "lukas",
          "marcel",
          "marek",
          "marian",
          "martin",
          "matej",
          "matus",
          "michael",
          "michal",
          "milan",
          "milos",
          "miloslav",
          "miroslav",
          "norbert",
          "oldrich",
          "ondrej",
          "otakar",
          "patrik",
          "pavel",
          "pavol",
          "peter",
          "petr",
          "premysl",
          "radek",
          "radim",
          "radovan",
          "rastislav",
          "rene",
          "richard",
          "robert",
          "roman",
          "rostislav",
          "rudolf",
          "samuel",
          "simon",
          "slavomir",
          "stanislav",
          "stefan",
          "stepan",
          "svatopluk",
          "tibor",
          "tomas",
          "vaclav",
          "viktor",
          "vilem",
          "vit",
          "vitezslav",
          "vladimir",
          "vladislav",
          "vlastimil",
          "vojtech",
          "vratislav",
          "zbynek",
          "zdenek",
          // female
          "adela",
          "alena",
          "alzbeta",
          "andrea",
          "aneta",
          "anna",
          "barbora",
          "beata",
          "blanka",
          "bohumila",
          "bozena",
          "dagmar",
          "dana",
          "daniela",
          "denisa",
          "dominika",
          "drahomira",
          "edita",
          "eliska",
          "erika",
          "eva",
          "gabriela",
          "hana",
          "helena",
          "ilona",
          "irena",
          "iveta",
          "ivana",
          "jana",
          "jarmila",
          "jaroslava",
          "jindriska",
          "jirina",
          "jitka",
          "julie",
          "kamila",
          "karolina",
          "katerina",
          "klara",
          "kristina",
          "kristyna",
          "lenka",
          "libuse",
          "linda",
          "lucie",
          "ludmila",
          "magdalena",
          "marcela",
          "marie",
          "marketa",
          "marta",
          "martina",
          "michaela",
          "milada",
          "miroslava",
          "monika",
          "natalie",
          "nikola",
          "olga",
          "pavla",
          "pavlina",
          "petra",
          "radka",
          "radmila",
          "renata",
          "romana",
          "sabina",
          "simona",
          "sarka",
          "sona",
          "stanislava",
          "tatana",
          "tereza",
          "vendula",
          "vera",
          "veronika",
          "viktorie",
          "vladimira",
          "vlasta",
          "zaneta",
          "zdenka",
          "zuzana");

  /** Words after a given name that make it a brand, not a surname ("Adam Reality"). */
  private static final Set<String> BUSINESS_WORDS =
      Set.of(
          "reality",
          "realitni",
          "realit",
          "real",
          "estate",
          "estates",
          "finance",
          "financni",
          "invest",
          "investice",
          "investments",
          "group",
          "holding",
          "partners",
          "partner",
          "services",
          "sluzby",
          "consulting",
          "development",
          "property",
          "properties",
          "home",
          "homes",
          "nemovitosti",
          "bydleni",
          "rk",
          "agency");

  private static final Pattern WORD = Pattern.compile("\\p{L}+(?:-\\p{L}+)?");
  private static final Pattern MARKS = Pattern.compile("\\p{M}+");

  private AgencyNames() {}

  /**
   * True if the whole label (normalised) names a company and no part of it looks like a person, so
   * it may be stored as it is ({@link #companyOrNull} gives it back unchanged). False for null,
   * blank, a person's name and a mixed label such as "Jan Novák - XY REALITY" (store {@link
   * #companyOrNull} of it instead).
   */
  public static boolean looksLikeCompany(String name) {
    String s = TextNormalizer.normalizeToNull(name);
    return s != null && s.equals(companyOrNull(s));
  }

  /**
   * The agency name to store from a seller or brand label (normalised), or null: the label without
   * its person parts ("Jan Novák - XY REALITY" → "XY REALITY"), kept only if it carries a company
   * marker. Null for null, blank, a person's name, a job title or a label without a company marker.
   */
  public static String companyOrNull(String label) {
    String s = TextNormalizer.normalizeToNull(label);
    if (s == null) {
      return null;
    }
    List<String> parts = new ArrayList<>();
    List<String> separators = new ArrayList<>();
    Matcher m = SEPARATOR.matcher(s);
    int start = 0;
    while (m.find()) {
      parts.add(s.substring(start, m.start()).strip());
      separators.add(m.group());
      start = m.end();
    }
    parts.add(s.substring(start).strip());

    boolean[] keep = new boolean[parts.size()];
    for (int i = 0; i < parts.size(); i++) {
      String part = parts.get(i);
      if (part.isEmpty()) {
        continue;
      }
      if (LEGAL_FORM_ONLY.matcher(part).matches()) {
        keep[i] = i > 0 && keep[i - 1];
      } else if (i + 1 < parts.size() && LEGAL_FORM_ONLY.matcher(parts.get(i + 1)).matches()) {
        // "<name>, s.r.o.": the name of a legal entity
        keep[i] = !JOB_TITLE.matcher(part).find();
      } else {
        keep[i] = !looksLikePerson(part);
      }
    }
    StringBuilder kept = new StringBuilder();
    boolean onlyLegalForms = true;
    for (int i = 0; i < parts.size(); i++) {
      if (!keep[i]) {
        continue;
      }
      if (!kept.isEmpty()) {
        kept.append(separators.get(i - 1));
      }
      kept.append(parts.get(i));
      onlyLegalForms &= LEGAL_FORM_ONLY.matcher(parts.get(i)).matches();
    }
    if (onlyLegalForms) {
      return null;
    }
    String company = kept.toString();
    return hasCompanyMarker(company) ? company : null;
  }

  /** A company marker anywhere in {@code s}, whether or not a person is named too. */
  private static boolean hasCompanyMarker(String s) {
    return COMPANY.matcher(s).find();
  }

  /** A person's name, a degree or a job title (without a legal form): never an agency. */
  private static boolean looksLikePerson(String part) {
    if (DEGREE_ONLY.matcher(part).matches()) {
      return true;
    }
    boolean legalEntity = LEGAL_FORM.matcher(part).find();
    if (!legalEntity && (JOB_TITLE.matcher(part).find() || containsFullName(part))) {
      return true;
    }
    if (hasCompanyMarker(part)) {
      return false;
    }
    return PERSON_NAME.matcher(part).matches() || PERSON_CAPS.matcher(part).matches();
  }

  /** "Jana Nováková Reality": a given name followed by a capitalised surname. */
  private static boolean containsFullName(String part) {
    List<String> words = WORD.matcher(part).results().map(MatchResult::group).toList();
    for (int i = 0; i + 1 < words.size(); i++) {
      String next = words.get(i + 1);
      if (GIVEN_NAMES.contains(plain(words.get(i)))
          && Character.isUpperCase(next.charAt(0))
          && !BUSINESS_WORDS.contains(plain(next))
          && !hasCompanyMarker(next)) {
        return true;
      }
    }
    return false;
  }

  /** Lower case without diacritics. */
  private static String plain(String word) {
    String s = Normalizer.normalize(word, Normalizer.Form.NFD);
    return MARKS.matcher(s).replaceAll("").toLowerCase(Locale.ROOT);
  }
}
