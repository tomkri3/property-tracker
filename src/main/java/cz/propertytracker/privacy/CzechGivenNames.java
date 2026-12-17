package cz.propertytracker.privacy;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Common Czech and Slovak given names in the nominative, lower case and without diacritics, split
 * into male and female names. {@link PiiRedactor} uses them to find "&lt;given name&gt;
 * &lt;Surname&gt;" in free text; {@code source.common.AgencyNames} keeps its own copy of the list
 * for seller labels.
 *
 * <p>Several female names are also the genitive of a male name ("Jana" = of Jan, "Petra" = of
 * Petr), which is how Czech street names are formed ("ulice Jana Palacha"). The redactor therefore
 * treats a female name as a person only before a feminine surname (see {@link PiiRedactor}).
 */
public final class CzechGivenNames {

  private static final Pattern MARKS = Pattern.compile("\\p{M}+");

  static final Set<String> MALE =
      Set.of(
          "adam",
          "ales",
          "alexandr",
          "alois",
          "andrej",
          "antonin",
          "arnost",
          "benedikt",
          "bohdan",
          "bohumil",
          "bohumir",
          "bohuslav",
          "bretislav",
          "bronislav",
          "cyril",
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
          "kristian",
          "kristof",
          "ladislav",
          "leos",
          "libor",
          "lubomir",
          "lubos",
          "ludek",
          "ludvik",
          "lukas",
          "lumir",
          "marcel",
          "marek",
          "marian",
          "martin",
          "matej",
          "matus",
          "matyas",
          "michael",
          "michal",
          "mikulas",
          "milan",
          "milos",
          "miloslav",
          "miroslav",
          "nikolas",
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
          "radomir",
          "radovan",
          "rastislav",
          "rene",
          "richard",
          "robert",
          "roman",
          "rostislav",
          "rudolf",
          "samuel",
          "sebastian",
          "simon",
          "slavomir",
          "stanislav",
          "stefan",
          "stepan",
          "svatopluk",
          "tadeas",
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
          "zdenek");

  static final Set<String> FEMALE =
      Set.of(
          "adela",
          "adriana",
          "alena",
          "alice",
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
          "dita",
          "dominika",
          "drahomira",
          "edita",
          "eliska",
          "ema",
          "emilie",
          "erika",
          "eva",
          "gabriela",
          "hana",
          "hedvika",
          "helena",
          "ilona",
          "irena",
          "iveta",
          "ivana",
          "ivona",
          "jana",
          "jarmila",
          "jaroslava",
          "jindriska",
          "jirina",
          "jitka",
          "jolana",
          "julie",
          "kamila",
          "karolina",
          "katerina",
          "klara",
          "kristina",
          "kristyna",
          "kveta",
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
          "miluse",
          "miroslava",
          "monika",
          "nadezda",
          "natalie",
          "nela",
          "nikola",
          "olga",
          "patricie",
          "pavla",
          "pavlina",
          "petra",
          "radka",
          "radmila",
          "renata",
          "romana",
          "sabina",
          "silvie",
          "simona",
          "sarka",
          "sona",
          "stanislava",
          "sylva",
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

  private CzechGivenNames() {}

  /** True if {@code word} is a male given name (any case, with or without diacritics). */
  public static boolean isMale(String word) {
    return word != null && MALE.contains(plain(word));
  }

  /** True if {@code word} is a female given name (any case, with or without diacritics). */
  public static boolean isFemale(String word) {
    return word != null && FEMALE.contains(plain(word));
  }

  /** True if {@code word} is a male or female given name. */
  public static boolean isGivenName(String word) {
    return isMale(word) || isFemale(word);
  }

  /** Lower case without diacritics. */
  static String plain(String word) {
    String s = Normalizer.normalize(word, Normalizer.Form.NFD);
    return MARKS.matcher(s).replaceAll("").toLowerCase(Locale.ROOT);
  }
}
