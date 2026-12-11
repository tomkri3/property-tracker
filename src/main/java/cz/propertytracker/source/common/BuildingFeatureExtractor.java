package cz.propertytracker.source.common;

import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Condition;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import java.text.Normalizer;
import java.time.Year;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads heating, insulation, reconstruction, condition and energy class (FEAT) from what a source
 * gives: its structured fields first ({@link Fields}), then the title and description. Shared by
 * every adapter, so the vocabulary is the same everywhere.
 *
 * <p><b>Conservative on purpose.</b> Matching ignores case and diacritics. Text gives a value only
 * for an explicit phrase, and a phrase does not count when a negation ("není", "bez", "chybí"), a
 * plan or a possibility ("plánované", "možnost", "lze", "bude", "vhodný k") comes right before it
 * in the same sentence. Field values beat text; text fills only what the fields leave open. For
 * insulation and reconstruction any positive evidence wins ("koupelna po rekonstrukci, zbytek v
 * původním stavu" is YES: a partial reconstruction counts), else any negative, else UNKNOWN.
 *
 * <p><b>FIX-C.</b> A phrase about another object does not count: an outbuilding or a public place
 * named as its subject or head ("zateplená hospodářská budova", "zrekonstruovaný aquapark",
 * "lokalita prochází rekonstrukcí", "rekonstrukce náměstí"), or a financing context ("úvěr",
 * "hypotéka", "půjčka", "financování", "náklady na zateplení"). An ongoing reconstruction
 * ("prochází kompletní rekonstrukcí", "probíhá rekonstrukce") counts as nothing, like a plan. An
 * explicit "no" about the whole property ("Dům není zateplený", "Byt nebyl rekonstruován") beats a
 * limited "yes" ("pouze jedna místnost má zateplení", "koupelna po rekonstrukci"): the answer is
 * NO; with an unlimited "yes" as well the text contradicts itself and the answer is UNKNOWN. A
 * construction year ("postaven v roce 1919", "z roku 1919", "rok výstavby 1975") is never a
 * reconstruction year.
 *
 * <ul>
 *   <li><b>Heating</b> (multi-label): plyn / plynový or kondenzační kotel → GAS; elektrický kotel,
 *       elektrokotel, přímotopy, akumulační kamna, infrapanely → ELECTRIC; tepelné čerpadlo →
 *       HEAT_PUMP; tuhá paliva, kotel na uhlí / dřevo / pelety, pelety, krbová or kachlová kamna,
 *       zplyňovací kotel → SOLID_FUEL; dálkové topení / vytápění / teplo, CZT, teplárna, centrální
 *       zásobování teplem → DISTRICT; solární or fotovoltaické vytápění → SOLAR. Central heating
 *       without a fuel (bezrealitky {@code CENTRAL}, "ústřední", "ústřední topení" in text) →
 *       CENTRAL, given only when no other category is known ("ústřední - plynové" is GAS; FIX-C); a
 *       field that says only CENTRAL takes the categories the text names ("CENTRAL" + "dálkové
 *       vytápění" → DISTRICT, evidence {@code field}). A field value that names none of them
 *       ("jiné", "podlahové") is OTHER; text never gives OTHER. In text, "plyn" and "elektřina"
 *       count only next to "vytápění" / "topení" or a kotel ("plyn, voda, elektřina" is a list of
 *       utilities, not heating).
 *   <li><b>Insulation</b>: zateplený / zateplená fasáda / kontaktní zateplení / zateplovací systém
 *       / zateplení domu / tepelná izolace / nízkoenergetický / pasivní dům → YES; nezateplený /
 *       bez zateplení / chybí zateplení / nutné zateplení → NO; plánované zateplení, možnost
 *       zateplení or "lze zateplit" → nothing.
 *   <li><b>Reconstruction</b>: po (kompletní) rekonstrukci, zrekonstruovaný, rekonstruovaný, prošel
 *       rekonstrukcí, rekonstrukce proběhla / v roce YYYY, částečná / kompletní / celková
 *       rekonstrukce → YES with the year if one is named next to it; před rekonstrukcí, k
 *       rekonstrukci, nutná rekonstrukce, vyžaduje rekonstrukci, nerekonstruovaný, původní stav →
 *       NO. "Po rekonstrukci vznikne / může …" (a future) does not count.
 *   <li><b>Condition</b> (fields only): novostavba, velmi dobrý, dobrý / udržovaný, po
 *       rekonstrukci, před rekonstrukcí, špatný, ve výstavbě / v rekonstrukci / projekt, k
 *       demolici; the bezrealitky enums (VERY_GOOD, …) likewise. AFTER_RECONSTRUCTION implies
 *       reconstructed YES, BEFORE_RECONSTRUCTION NO, both with evidence {@code field}.
 *   <li><b>Energy class</b>: the letter of a PENB value ("G - Mimořádně nehospodárná", "C (vyhl. č.
 *       264/2020 Sb.)", "B"), or of "PENB: G", "energetická náročnost budovy C", "energetický
 *       štítek G", "energetické třídy C" in text.
 * </ul>
 */
public final class BuildingFeatureExtractor {

  private static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");

  /** Separator of raw values and matched phrases. */
  private static final String JOIN = ", ";

  private BuildingFeatureExtractor() {}

  // =============================================================================================
  // Fields
  // =============================================================================================

  /** What an adapter read from structured fields; every value optional, blanks ignored. */
  public static final class Fields {
    private final List<String> heating = new ArrayList<>();
    private final List<String> heatingHints = new ArrayList<>();
    private String condition;
    private String unitCondition;
    private final List<String> reconstruction = new ArrayList<>();
    private Answer insulation;
    private String energyClass;

    /** A heating field value ("ústřední - dálkové", "Tepelné čerpadlo"); unmapped = OTHER. */
    public Fields heating(String value) {
      add(heating, value);
      return this;
    }

    /**
     * A heating element value ("Podlahové vytápění", "Přímotopy"): its categories count when it
     * names one, but an unmapped value is not OTHER. Kept in the raw value.
     */
    public Fields heatingHint(String value) {
      add(heatingHints, value);
      return this;
    }

    /** The building's condition ("Stav budovy", "Stav objektu", bezrealitky {@code condition}). */
    public Fields condition(String value) {
      this.condition = TextNormalizer.normalizeToNull(value);
      return this;
    }

    /**
     * The unit's own condition (idnes "Stav bytu"): the condition when the building has none, and
     * evidence for the reconstruction either way.
     */
    public Fields unitCondition(String value) {
      this.unitCondition = TextNormalizer.normalizeToNull(value);
      return this;
    }

    /**
     * A reconstruction field: a year ("2025"), a condition-like value ("po rekonstrukci",
     * "AFTER_RECONSTRUCTION") or a yes/no ("true", "ano").
     */
    public Fields reconstruction(String value) {
      add(reconstruction, value);
      return this;
    }

    /** An insulation answer from a field (e.g. a low-energy flag). */
    public Fields insulation(Answer value) {
      this.insulation = value;
      return this;
    }

    /** The PENB field value. */
    public Fields energyClass(String value) {
      this.energyClass = TextNormalizer.normalizeToNull(value);
      return this;
    }

    private static void add(List<String> list, String value) {
      String v = TextNormalizer.normalizeToNull(value);
      if (v != null && !list.contains(v)) {
        list.add(v);
      }
    }
  }

  /** The features of the fields, completed from the texts (title, description, …). */
  public static BuildingFeatures extract(Fields fields, String... texts) {
    Objects.requireNonNull(fields, "fields");
    TextFindings text = readText(texts);
    BuildingFeatures.Builder b = BuildingFeatures.builder();

    // heating: the fields, else the text
    Set<Heating> fieldHeating = EnumSet.noneOf(Heating.class);
    fields.heating.forEach(v -> fieldHeating.addAll(heatingCategories(v, true)));
    fields.heatingHints.forEach(v -> fieldHeating.addAll(heatingCategories(v, false)));
    dropCentralIfASourceIsKnown(fieldHeating);
    if (!fieldHeating.isEmpty()) {
      List<String> raw = new ArrayList<>(fields.heating);
      raw.addAll(fields.heatingHints);
      if (fieldHeating.equals(EnumSet.of(Heating.CENTRAL))
          && !text.heating().isEmpty()
          && !text.heating().equals(EnumSet.of(Heating.CENTRAL))) {
        // FIX-C: the field says central heating, the text names its source
        Set<Heating> sources = EnumSet.copyOf(text.heating());
        sources.remove(Heating.CENTRAL);
        raw.addAll(text.heatingPhrases());
        b.heating(sources, String.join(JOIN, raw), Evidence.FIELD);
      } else {
        b.heating(fieldHeating, String.join(JOIN, raw), Evidence.FIELD);
      }
    } else if (!text.heating().isEmpty()) {
      b.heating(text.heating(), String.join(JOIN, text.heatingPhrases()), Evidence.TEXT);
    }

    // condition: the building's, else the unit's
    Condition building = condition(fields.condition);
    Condition unit = condition(fields.unitCondition);
    if (building != null) {
      b.condition(building, fields.condition);
    } else if (unit != null) {
      b.condition(unit, fields.unitCondition);
    }

    // reconstruction: any field signal (YES wins), else the text
    Integer fieldYear = null;
    List<Answer> signals = new ArrayList<>();
    for (String value : fields.reconstruction) {
      Integer y = year(value);
      if (y != null) {
        fieldYear = fieldYear == null ? y : Math.max(fieldYear, y);
        signals.add(Answer.YES);
      } else {
        signals.add(reconstructionAnswer(value));
      }
    }
    signals.add(implied(unit));
    signals.add(implied(building));
    Answer fieldAnswer =
        signals.contains(Answer.YES) ? Answer.YES : signals.contains(Answer.NO) ? Answer.NO : null;
    if (fieldAnswer == Answer.YES) {
      Integer y = fieldYear;
      if (y == null && text.reconstructed() == Answer.YES) {
        y = text.reconstructionYear();
      }
      b.reconstructed(Answer.YES, y, Evidence.FIELD);
    } else if (fieldAnswer == Answer.NO) {
      b.reconstructed(Answer.NO, null, Evidence.FIELD);
    } else if (text.reconstructed() == Answer.YES || text.reconstructed() == Answer.NO) {
      b.reconstructed(
          text.reconstructed(),
          text.reconstructed() == Answer.YES ? text.reconstructionYear() : null,
          Evidence.TEXT);
    } else {
      b.reconstructed(Answer.UNKNOWN, null, null);
    }

    // insulation: the field, else the text
    if (fields.insulation == Answer.YES || fields.insulation == Answer.NO) {
      b.insulation(fields.insulation, Evidence.FIELD);
    } else if (text.insulation() == Answer.YES || text.insulation() == Answer.NO) {
      b.insulation(text.insulation(), Evidence.TEXT);
    } else {
      b.insulation(Answer.UNKNOWN, null);
    }

    // energy class: the field, else the text
    String energy = energyClass(fields.energyClass);
    if (energy != null) {
      b.energyClass(energy, Evidence.FIELD);
    } else if (text.energyClass() != null) {
      b.energyClass(text.energyClass(), Evidence.TEXT);
    }
    return b.build();
  }

  /** The features of the texts alone (sources without structured fields, e.g. bazos). */
  public static BuildingFeatures fromText(String... texts) {
    return extract(new Fields(), texts);
  }

  // --- heating fields ---------------------------------------------------------------------------

  /** Field words (folded) per heating category, asked in enum order. */
  private static final Map<Heating, Pattern> HEATING_FIELD =
      Map.of(
          Heating.GAS, Pattern.compile("plyn|(?<![a-z])gas(?![a-z])"),
          Heating.ELECTRIC,
              Pattern.compile("elektr|electr|primotop|akumulac|infra|(?<![a-z])elkotel"),
          Heating.HEAT_PUMP, Pattern.compile("cerpadl|heat ?pump|(?<![a-z])pump"),
          Heating.SOLID_FUEL,
              Pattern.compile(
                  "tuh[aeyo]\\w* paliv|tuha|(?<![a-z])uhl|(?<![a-z])drev|pelet|pellet|biomas|krb"
                      + "|kachlov|zplynovac|solid|coal|wood"),
          Heating.DISTRICT,
              Pattern.compile(
                  "dalkov|(?<![a-z])czt(?![a-z])|teplar|district|remote|centraln\\w* zasobovan"
                      + "|centraln\\w* zdroj"),
          Heating.SOLAR, Pattern.compile("solar|fotovolt|(?<![a-z])fve(?![a-z])"));

  /** "kamna" alone: solid fuel unless electric (akumulační) or gas. */
  private static final Pattern STOVE = Pattern.compile("kamn|kamen");

  /** Central heating without a fuel: bezrealitky {@code CENTRAL}, "ústřední" (FIX-C). */
  private static final Pattern CENTRAL_FIELD =
      Pattern.compile("ustredn|centraln|(?<![a-z])central(?![a-z])");

  /** "ústřední - jiné": another fuel, OTHER rather than CENTRAL. */
  private static final Pattern OTHER_FIELD = Pattern.compile("(?<![a-z])(?:jin[eyaiou]|other)");

  /** Values that say nothing ("nezadáno", "-", "UNDEFINED"). */
  private static final Pattern NOTHING =
      Pattern.compile(
          "^(?:-+|nezadano|neuvedeno|nevyplneno|nezjisteno|undefined|unknown|none|null|n/a"
              + "|vyber.*|zadne|zadny|bez|ne|no|false)$");

  /** CENTRAL means "fuel unknown": it goes when a fuel or source is known (FIX-C). */
  private static void dropCentralIfASourceIsKnown(Set<Heating> heating) {
    if (heating.contains(Heating.CENTRAL)
        && heating.stream().anyMatch(h -> h != Heating.CENTRAL && h != Heating.OTHER)) {
      heating.remove(Heating.CENTRAL);
    }
  }

  /**
   * The heating categories a field value names, in enum order.
   *
   * @param otherIfUnmapped give OTHER for a meaningful value that names no category
   */
  public static Set<Heating> heatingCategories(String fieldValue, boolean otherIfUnmapped) {
    String v = foldField(fieldValue);
    Set<Heating> out = EnumSet.noneOf(Heating.class);
    if (v == null || NOTHING.matcher(v).matches()) {
      return out;
    }
    for (Heating h : Heating.values()) {
      Pattern p = HEATING_FIELD.get(h);
      if (p != null && p.matcher(v).find()) {
        out.add(h);
      }
    }
    if (STOVE.matcher(v).find() && !out.contains(Heating.ELECTRIC) && !out.contains(Heating.GAS)) {
      out.add(Heating.SOLID_FUEL);
    }
    if (out.isEmpty() && CENTRAL_FIELD.matcher(v).find() && !OTHER_FIELD.matcher(v).find()) {
      out.add(Heating.CENTRAL);
    }
    if (out.isEmpty() && otherIfUnmapped) {
      out.add(Heating.OTHER);
    }
    return out;
  }

  // --- condition --------------------------------------------------------------------------------

  /** Condition words (folded field values), asked in order: more specific first. */
  private static final List<Map.Entry<Pattern, Condition>> CONDITIONS =
      List.of(
          Map.entry(
              Pattern.compile("novostavb|^new(?: build\\w*| construction)?$|^new\\b"),
              Condition.NEW_BUILD),
          Map.entry(Pattern.compile("velmi dobr|very good|excellent"), Condition.VERY_GOOD),
          Map.entry(
              Pattern.compile(
                  "(?<![a-z])po (?:\\w+ )?rekonstrukc|zrekonstruovan|after (?:\\w+ )?reconstruct"
                      + "|after (?:\\w+ )?renovat|^reconstructed$|^renovated$"),
              Condition.AFTER_RECONSTRUCTION),
          Map.entry(
              Pattern.compile(
                  "(?<![a-z])pred (?:\\w+ )?rekonstrukc|(?<![a-z])k (?:\\w+ )?rekonstrukc"
                      + "|before (?:\\w+ )?reconstruct|before (?:\\w+ )?renovat"
                      + "|needs (?:\\w+ )?reconstruct|for reconstruct"),
              Condition.BEFORE_RECONSTRUCTION),
          Map.entry(Pattern.compile("demolic|demolition"), Condition.DEMOLITION),
          Map.entry(
              Pattern.compile(
                  "(?<![a-z])v rekonstrukc|ve vystavb|vystavb|projekt|project|construction"
                      + "|in reconstruct|under reconstruct"),
              Condition.UNDER_CONSTRUCTION),
          Map.entry(
              Pattern.compile("spatn|(?<![a-z])bad(?![a-z])|poor|k oprave|needs work|vyzaduj"),
              Condition.NEEDS_WORK),
          Map.entry(Pattern.compile("dobr|good|udrzovan|zachoval|maintained"), Condition.GOOD));

  /** The normalised condition of a field value; null if blank or "not given", OTHER if unmapped. */
  public static Condition condition(String fieldValue) {
    String v = foldField(fieldValue);
    if (v == null || NOTHING.matcher(v).matches()) {
      return null;
    }
    for (Map.Entry<Pattern, Condition> e : CONDITIONS) {
      if (e.getKey().matcher(v).find()) {
        return e.getValue();
      }
    }
    return Condition.OTHER;
  }

  private static Answer implied(Condition c) {
    if (c == Condition.AFTER_RECONSTRUCTION) {
      return Answer.YES;
    }
    return c == Condition.BEFORE_RECONSTRUCTION ? Answer.NO : null;
  }

  /** A reconstruction field without a year: yes/no words or a condition-like value. */
  private static Answer reconstructionAnswer(String value) {
    String v = foldField(value);
    if (v == null) {
      return null;
    }
    if (v.matches("true|ano|yes|ok|1")) {
      return Answer.YES;
    }
    if (v.matches("false|ne|no|0")) {
      return Answer.NO;
    }
    return implied(condition(value));
  }

  // --- energy class -----------------------------------------------------------------------------

  private static final Pattern ENERGY_LETTER =
      Pattern.compile("^(?:(?:trida|class|penb|enb)\\s*[:\\-]?\\s*)?([a-g])(?![\\p{L}\\d])");

  /** Czech class names, most specific first. */
  private static final List<Map.Entry<String, String>> ENERGY_NAMES =
      List.of(
          Map.entry("mimoradne nehospodarn", "G"),
          Map.entry("velmi nehospodarn", "F"),
          Map.entry("mimoradne usporn", "A"),
          Map.entry("velmi usporn", "B"),
          Map.entry("mene usporn", "D"),
          Map.entry("nehospodarn", "E"),
          Map.entry("usporn", "C"));

  /**
   * The PENB class of a field value ("G - Mimořádně nehospodárná", "C (vyhl. …)", "b"), or null.
   */
  public static String energyClass(String fieldValue) {
    String v = foldField(fieldValue);
    if (v == null) {
      return null;
    }
    Matcher m = ENERGY_LETTER.matcher(v);
    if (m.find()) {
      return m.group(1).toUpperCase(Locale.ROOT);
    }
    for (Map.Entry<String, String> e : ENERGY_NAMES) {
      if (v.contains(e.getKey())) {
        return e.getValue();
      }
    }
    return null;
  }

  // --- years ------------------------------------------------------------------------------------

  private static final Pattern YEAR = Pattern.compile("(?<!\\d)((?:18|19|20)\\d\\d)(?!\\d)");

  /** The latest plausible year in a value ("2025", "rekonstrukce 2019"), or null. */
  public static Integer year(String value) {
    if (value == null) {
      return null;
    }
    Integer best = null;
    Matcher m = YEAR.matcher(value);
    while (m.find()) {
      int y = Integer.parseInt(m.group(1));
      if (plausibleYear(y) && (best == null || y > best)) {
        best = y;
      }
    }
    return best;
  }

  private static boolean plausibleYear(int y) {
    return y >= 1900 && y <= Year.now(PRAGUE).getValue() + 1;
  }

  // =============================================================================================
  // Text
  // =============================================================================================

  /**
   * What the texts say.
   *
   * @param heating categories found (never OTHER), possibly empty
   * @param heatingPhrases the matched phrases as written, in order, without repeats
   * @param insulation YES, NO or UNKNOWN
   * @param reconstructed YES, NO or UNKNOWN
   * @param reconstructionYear the latest year named next to a YES phrase, or null
   * @param energyClass the first PENB class named, or null
   */
  public record TextFindings(
      Set<Heating> heating,
      List<String> heatingPhrases,
      Answer insulation,
      Answer reconstructed,
      Integer reconstructionYear,
      String energyClass) {}

  /**
   * Reads the texts (null and blank ones are skipped; each starts a new sentence). They are read as
   * they are stored: redacted with {@link PiiRedactor#redact} first, which changes nothing the
   * second time. So a detail read when it is fetched and the same detail reprocessed from the
   * stored (redacted) text give the same features (FIX-C).
   */
  public static TextFindings readText(String... texts) {
    StringBuilder sb = new StringBuilder();
    if (texts != null) {
      for (String t : texts) {
        String s = TextNormalizer.normalizeMultiline(PiiRedactor.redact(t));
        if (s != null) {
          if (!sb.isEmpty()) {
            sb.append('\n');
          }
          sb.append(s);
        }
      }
    }
    Doc doc = new Doc(sb.toString());
    Set<Heating> heating = EnumSet.noneOf(Heating.class);
    List<String> phrases = new ArrayList<>();
    readHeating(doc, heating, phrases);
    int[] year = {0};
    Answer reconstructed = readReconstruction(doc, year);
    return new TextFindings(
        heating,
        List.copyOf(phrases),
        readInsulation(doc),
        reconstructed,
        reconstructed == Answer.YES && year[0] > 0 ? year[0] : null,
        readEnergyClass(doc));
  }

  // --- word sets (folded) -----------------------------------------------------------------------

  private static final Set<String> NEGATION =
      Set.of(
          "ne",
          "neni",
          "nejsou",
          "nebyl",
          "nebyla",
          "nebylo",
          "nebyly",
          "nema",
          "nemaji",
          "nemel",
          "nemela",
          "bez",
          "chybi",
          "chybejici",
          "zadne",
          "zadny",
          "zadna",
          "nikoli",
          "nikoliv",
          "nebude",
          "nebudou",
          "ani");

  private static final Set<String> NEED =
      Set.of(
          "nutne",
          "nutna",
          "nutny",
          "nutno",
          "nutnou",
          "nutnost",
          "nutnosti",
          "potreba",
          "potrebuje",
          "potrebuji",
          "potrebovat",
          "treba",
          "vyzaduje",
          "vyzaduji",
          "vyzadovat",
          "vyzadujici",
          "vyzadujicim",
          "vyzadujiciho",
          "ceka",
          "cekaji",
          "nezbytne",
          "nezbytna",
          "nezbytny");

  /**
   * A need before a participle: "čeká" there is "awaits you" ("na vás čeká krásně zrekonstruovaný
   * byt"), not a need (FIX-C).
   */
  private static final Set<String> NEED_BEFORE_PARTICIPLE =
      NEED.stream()
          .filter(w -> !w.equals("ceka") && !w.equals("cekaji"))
          .collect(java.util.stream.Collectors.toUnmodifiableSet());

  /** "zateplený", "zateplená" (a participle), not "zateplení" (a noun). */
  private static boolean participle(String insulationWord) {
    return insulationWord.startsWith("zateplen") && !insulationWord.startsWith("zatepleni");
  }

  /** Plans, possibilities and futures that cancel a phrase after them. */
  private static final Set<String> HYPOTHETICAL =
      Set.of(
          "moznost",
          "moznosti",
          "mozne",
          "mozna",
          "lze",
          "priprava",
          "pripravu",
          "pripraven",
          "pripravena",
          "pripraveno",
          "pripravene",
          "planovane",
          "planovany",
          "planovana",
          "planovano",
          "planovanou",
          "planuje",
          "planujeme",
          "planuji",
          "vhodny",
          "vhodne",
          "vhodna",
          "vhodnou",
          "dotace",
          "dotaci",
          "dotacni",
          "projekt",
          "projektu",
          "zvazit",
          "zvazte",
          "doporucujeme",
          "doporucuji",
          "uvazovat",
          "uvazuje",
          "budouci",
          "budoucnu",
          "perspektivne",
          "by",
          "bude",
          "budou",
          "muze",
          "mohou",
          "muzete",
          "mohl",
          "mohla",
          "mohlo",
          "mohly",
          "misto",
          "namisto");

  /**
   * What cancels a heating phrase: negations and plans, but not the future tense ("dům bude vytápěn
   * tepelným čerpadlem" is how new builds describe their heating).
   */
  private static final Set<String> HEATING_SKIP =
      Set.of(
          "ne",
          "neni",
          "nejsou",
          "nebyl",
          "nebyla",
          "nebylo",
          "nema",
          "nemaji",
          "bez",
          "chybi",
          "zadne",
          "zadny",
          "zadna",
          "nikoli",
          "nikoliv",
          "ani",
          "moznost",
          "moznosti",
          "mozne",
          "mozna",
          "lze",
          "priprava",
          "pripravu",
          "pripraven",
          "pripravena",
          "pripraveno",
          "pripravene",
          "planovane",
          "planovany",
          "planovana",
          "planovano",
          "planuje",
          "vhodny",
          "vhodne",
          "vhodna",
          "dotace",
          "dotaci",
          "zvazit",
          "doporucujeme",
          "uvazovat",
          "budouci",
          "by",
          "misto",
          "namisto",
          "puvodne",
          "drive");

  /** A word right before a reconstruction phrase that makes it a wait ("k rekonstrukci"). */
  private static final Set<String> AWAITING = Set.of("k", "ke", "pred", "na", "pro");

  /** Words after a "po rekonstrukci" that make it a future ("po rekonstrukci vznikne …"). */
  private static final Set<String> FUTURE =
      Set.of(
          "bude",
          "budou",
          "muze",
          "mohou",
          "muzete",
          "lze",
          "vznikne",
          "vzniknou",
          "ziskate",
          "ziska",
          "nabidne",
          "nabidnou",
          "stane",
          "umozni",
          "by",
          "idealni",
          "poslouzi",
          "bylo",
          "mohl",
          "mohla",
          "mohlo",
          "si");

  /**
   * Words after an insulation phrase, anywhere in the rest of its clause, that make it a plan or a
   * future ("Zateplení je v plánu", "Zateplení fasády proběhne v příštím roce"; FIX-B).
   */
  private static final Set<String> INSULATION_AFTER_HYPO =
      Set.of(
          "by",
          "bude",
          "budou",
          "nebude",
          "nebudou",
          "planuje",
          "planuji",
          "planujeme",
          "planovano",
          "planovane",
          "planovana",
          "planu",
          "plan",
          "probehne",
          "probehnou",
          "chysta",
          "chystame",
          "pripravuje",
          "mozne",
          "mozna",
          "lze",
          "budouci",
          "budoucnu");

  /**
   * Words after an insulation phrase, anywhere in the rest of its clause, that say it is missing
   * ("Zateplení nebylo provedeno", "Zateplení zatím není", "Zateplení: ne"; FIX-B).
   */
  private static final Set<String> INSULATION_AFTER_NO =
      Set.of(
          "ne",
          "neni",
          "nejsou",
          "nebyl",
          "nebyla",
          "nebylo",
          "nebyly",
          "nema",
          "nemaji",
          "chybi",
          "neprobehl",
          "neprobehla",
          "neprobehlo",
          "neproveden",
          "neprovedena",
          "neprovedeno",
          "nerealizovano",
          "nutne",
          "nutna",
          "nutny",
          "nutno",
          "potreba",
          "nezbytne",
          "nezbytna",
          "musi",
          "ceka");

  /**
   * Words inside a reconstruction phrase ("Rekonstrukce nebyla provedena") that negate it: NO
   * (FIX-B).
   */
  private static final Set<String> INNER_NO =
      Set.of(
          "ne",
          "neni",
          "nejsou",
          "nebyl",
          "nebyla",
          "nebylo",
          "nebyly",
          "nema",
          "nemaji",
          "nemel",
          "nemela",
          "zadna",
          "zadne",
          "zadny",
          "nutna",
          "nutne",
          "nutny",
          "nutno",
          "musi",
          "musela",
          "musel",
          "potreba",
          "ceka",
          "cekaji",
          "vyzaduje",
          "nezbytne",
          "nezbytna");

  /**
   * Words inside a reconstruction phrase ("Rekonstrukce bude provedena v roce 2027") that make it a
   * plan or a future: nothing (FIX-B).
   */
  private static final Set<String> INNER_FUTURE =
      Set.of(
          "bude",
          "budou",
          "nebude",
          "nebudou",
          "planuje",
          "planuji",
          "planujeme",
          "planovana",
          "planovane",
          "planovany",
          "planovano",
          "planovanou",
          "planu",
          "plan",
          "probehne",
          "probehnou",
          "chysta",
          "pripravuje",
          "by",
          "muze",
          "mohou",
          "mela",
          "mel",
          "melo");

  /** Words that start a new clause inside a sentence; the scan after a phrase stops there. */
  private static final Set<String> CONJUNCTIONS =
      Set.of("a", "i", "ale", "nebo", "avsak", "vsak", "pricemz", "takze");

  // --- other objects, limits and wholes (FIX-C) -------------------------------------------------

  /** Two words that name another object: an outbuilding, a public pool, the neighbours' houses. */
  private static final String OTHER_PAIR =
      "hospodarsk\\p{L}*\\s+(?:budov|staven|objekt|stavb|cast)\\p{L}*"
          + "|vedlejsi\\p{L}*\\s+(?:budov|staven|objekt|stavb)\\p{L}*"
          + "|samostatn\\p{L}*\\s+(?:sklep|budov|stavb)\\p{L}*"
          + "|(?:mestsk|kryt|plaveck|verejn|obecn)\\p{L}*\\s+bazen\\p{L}*"
          + "|(?:sousedn|okolni|protejsi)\\p{L}*\\s+(?:dum|domy|domu|domem|domech|domum|budov"
          + "|objekt|panelak|stavb|zastavb)\\p{L}*";

  /** A word (any case) that names another object than the property. */
  private static final String OTHER_NOUN =
      "garaz\\p{L}*|stodol\\p{L}*|kuln(?:a|y|e|u|ou)|diln(?:a|y|e|u|ou)|pristav(?:ek|ku|kem|ky)"
          + "|(?:aqu|akv)a?park\\p{L}*|koupalist\\p{L}*|skol(?:a|y|e|u|ou|ka|ky|ce|ku|kou)"
          + "|nemocnic\\p{L}*|silnic\\p{L}*|komunikac\\p{L}*|vozovk\\p{L}*|chodnik\\p{L}*"
          + "|namesti|ulic(?:e|i)|lokalit(?:a|y|e|u|ou)|okoli|obec|obce|obci"
          + "|mest(?:o|a|e|em|u)|sidlist(?:e|i)|park|parku|parkem|parky|nadrazi|hriste"
          + "|kostel(?:a|e)?|zam(?:ek|ku)|radnic(?:e|i)|stadion\\p{L}*|sportovist\\p{L}*"
          + "|cyklostezk\\p{L}*";

  /** The head of a phrase, after it: "zrekonstruovaný aquapark", "rekonstrukce náměstí". */
  private static final Pattern OTHER_HEAD =
      Pattern.compile("(?:" + OTHER_PAIR + "|" + OTHER_NOUN + ")(?![\\p{L}])");

  /**
   * The subject of a phrase, before it, in the nominative: "lokalita prochází rozsáhlou
   * rekonstrukcí", "garáž je zateplená", "aquapark po rekonstrukci". Other cases are complements
   * ("dům s garáží po rekonstrukci").
   */
  private static final Pattern OTHER_SUBJECT =
      Pattern.compile(
          "(?<![\\p{L}])(?:"
              + OTHER_PAIR
              + "|garaz|stodola|kulna|dilna|pristavek|(?:aqu|akv)a?park|koupaliste|skola|skolka"
              + "|nemocnice|silnice|komunikace|vozovka|chodnik|namesti|ulice|lokalita|okoli|obec"
              + "|mesto|sidliste|park|nadrazi|hriste|kostel|zamek|radnice|stadion|sportoviste"
              + "|cyklostezka)(?![\\p{L}])");

  /** An adjective (or a participle) between a phrase and its head: "hospodářská", "městský". */
  private static final Pattern ADJECTIVE =
      Pattern.compile("\\p{L}{2,}(?:y|a|e|i|ou|ym|im|eho|iho|emu|imu|ych|ich|ymi|imi)");

  /** Prepositions: a noun after one is a place or a complement, not the subject or the head. */
  private static final Set<String> PREPOSITIONS =
      Set.of(
          "v",
          "ve",
          "na",
          "u",
          "k",
          "ke",
          "do",
          "od",
          "z",
          "ze",
          "s",
          "se",
          "za",
          "pred",
          "nad",
          "pod",
          "mezi",
          "vedle",
          "blizko",
          "pobliz",
          "nedaleko",
          "okolo",
          "kolem",
          "pri",
          "naproti",
          "smer",
          "smerem",
          "vcetne",
          "jako",
          "pro",
          "po",
          "o");

  /** The property itself: a "no" about one of these is about the whole. */
  private static final Set<String> PROPERTY =
      Set.of(
          "dum",
          "domu",
          "domem",
          "domek",
          "domku",
          "domecek",
          "rd",
          "byt",
          "bytu",
          "bytem",
          "jednotka",
          "jednotky",
          "objekt",
          "objektu",
          "objektem",
          "nemovitost",
          "nemovitosti",
          "chalupa",
          "chalupy",
          "chalupu",
          "chata",
          "chaty",
          "chatu",
          "vila",
          "vily",
          "vilu",
          "usedlost",
          "usedlosti");

  /** The property in the nominative: the subject of a "no" before it ("Dům není zateplený"). */
  private static final Set<String> PROPERTY_SUBJECT =
      Set.of(
          "dum",
          "domek",
          "domecek",
          "rd",
          "byt",
          "jednotka",
          "objekt",
          "nemovitost",
          "chalupa",
          "chata",
          "vila",
          "usedlost");

  /** For insulation, the façade is the whole too ("Fasáda není zateplená"). */
  private static final Set<String> INSULATION_WHOLE =
      union(PROPERTY, Set.of("fasada", "fasady", "fasadu", "fasadou", "fasade"));

  private static final Set<String> INSULATION_WHOLE_SUBJECT =
      union(PROPERTY_SUBJECT, Set.of("fasada"));

  /** Words that limit a "yes" to a part: "pouze jedna místnost", "částečně zateplený". */
  private static final Set<String> LIMITERS =
      Set.of(
          "pouze",
          "jen",
          "jenom",
          "jedine",
          "castecne",
          "castecna",
          "castecny",
          "castecnou",
          "castecneho",
          "castecnym",
          "castecnem",
          "castecnych",
          "nektere",
          "nekterych",
          "drobna",
          "drobne",
          "drobnou",
          "drobnych",
          "drobny",
          "mensi");

  /** "zbytek bytu v původním stavu": a "no" about the rest, not the whole. */
  private static final Set<String> REST =
      Set.of(
          "zbytek",
          "zbytku",
          "ostatni",
          "ostatnich",
          "zbyvajici",
          "zbyle",
          "zbyla",
          "zbyly",
          "zbylych");

  /** Parts of a building that may be insulated on their own. */
  private static final Set<String> INSULATION_PARTS =
      Set.of(
          "mistnost",
          "mistnosti",
          "mistnostech",
          "stena",
          "steny",
          "stenu",
          "stene",
          "stenou",
          "sten",
          "strop",
          "stropu",
          "stropy",
          "stropem",
          "podkrovi",
          "puda",
          "pudy",
          "pudu",
          "pude",
          "strecha",
          "strechy",
          "strechu",
          "strese",
          "strechou",
          "stit",
          "stitu",
          "stity",
          "stitem",
          "stitova",
          "stitove",
          "podlaha",
          "podlahy",
          "podlahu",
          "podlahou",
          "sklep",
          "sklepa",
          "sklepu",
          "pokoj",
          "pokoje",
          "pokoji",
          "loznice",
          "cast",
          "casti",
          "pudni",
          "prostory",
          "prostor");

  /** Parts of a property that may be reconstructed on their own. */
  private static final Set<String> RECONSTRUCTION_PARTS =
      Set.of(
          "koupelna",
          "koupelny",
          "koupelnu",
          "koupelne",
          "koupelnou",
          "koupelen",
          "kuchyn",
          "kuchyne",
          "kuchyni",
          "kuchynou",
          "kuchynska",
          "kuchynske",
          "kuchynsky",
          "wc",
          "zachod",
          "zachodu",
          "jadro",
          "jadra",
          "jadrem",
          "jadru",
          "strecha",
          "strechy",
          "strechu",
          "strese",
          "strechou",
          "krov",
          "krovu",
          "okna",
          "oken",
          "okny",
          "podlaha",
          "podlahy",
          "podlah",
          "podlahu",
          "rozvody",
          "rozvodu",
          "elektroinstalace",
          "elektroinstalaci",
          "mistnost",
          "mistnosti",
          "pokoj",
          "pokoje",
          "pokoji",
          "loznice",
          "obyvak",
          "obyvaku",
          "fasada",
          "fasady",
          "fasadu",
          "fasadou",
          "schodiste",
          "balkon",
          "balkonu",
          "lodzie",
          "sklep",
          "sklepa",
          "sklepu",
          "podkrovi",
          "puda",
          "pudy",
          "socialni",
          "zarizeni",
          "omitky",
          "omitek",
          "cast",
          "casti",
          "sklepni",
          "balkony",
          "balkonem",
          "lodzii",
          "chodba",
          "chodby",
          "chodbu",
          "chodbe",
          "prostory",
          "prostor",
          "stupacky",
          "stupacek",
          "elektrina",
          "elektriny",
          "vytah",
          "vytahy",
          "vchod",
          "vchody",
          "dvere",
          "terasa",
          "terasy");

  /** An ongoing reconstruction is no "yes" yet ("prochází kompletní rekonstrukcí"). */
  private static final Set<String> ONGOING =
      Set.of(
          "prochazi",
          "prochazeji",
          "probiha",
          "probihaji",
          "podstupuje",
          "podstupuji",
          "rekonstruuje",
          "rekonstruuji");

  /** Word starts of a financing context: "úvěr na rekonstrukci", "hypotéka", "půjčka". */
  private static final List<String> FINANCING =
      List.of("uver", "hypotek", "hypotecn", "pujck", "pujcek", "financov", "financuj", "splatk");

  /** "náklady na zateplení": costs, not a done thing. */
  private static final Set<String> COSTS = Set.of("naklady", "nakladu", "nakladum", "nakladech");

  private static Set<String> union(Set<String> a, Set<String> b) {
    Set<String> out = new HashSet<>(a);
    out.addAll(b);
    return Set.copyOf(out);
  }

  /**
   * True if a phrase is about another object than the property (FIX-C): its head after it
   * ("zrekonstruovaný aquapark", "zateplená hospodářská budova", "rekonstrukce náměstí"), its
   * subject before it ("lokalita prochází rozsáhlou rekonstrukcí"), or a financing context in its
   * clause ("úvěr na rekonstrukci", "pokryje náklady na zateplení").
   */
  private static boolean aboutAnotherObject(Doc doc, int start, int end) {
    List<String> after = doc.clauseWordsAfter(end, 4);
    return otherHead(after)
        || otherSubject(doc.wordsBefore(start, 4))
        || financing(doc.clauseWordsBefore(start, 6))
        || financing(after.subList(0, Math.min(3, after.size())));
  }

  /** The head after a phrase: up to two adjectives, then another object; a preposition stops. */
  private static boolean otherHead(List<String> after) {
    for (int i = 0; i < Math.min(3, after.size()); i++) {
      String w = after.get(i);
      if (PREPOSITIONS.contains(w)) {
        return false;
      }
      if (OTHER_HEAD.matcher(String.join(" ", after.subList(i, after.size()))).lookingAt()) {
        return true;
      }
      if (!ADJECTIVE.matcher(w).matches()) {
        return false;
      }
    }
    return false;
  }

  /**
   * The subject before a phrase: another object in the nominative, not right after a preposition
   * ("v klidné lokalitě" is a place), and no property word next to it ("dům i garáž").
   */
  private static boolean otherSubject(List<String> before) {
    // its own clause: back to a conjunction ("vlastní garáž a je zateplený" is about the house)
    int clause = 0;
    for (int i = before.size() - 1; i >= 0; i--) {
      if (CONJUNCTIONS.contains(before.get(i))) {
        clause = i + 1;
        break;
      }
    }
    String joined = String.join(" ", before);
    Matcher m = OTHER_SUBJECT.matcher(joined);
    boolean other = false;
    boolean[] consumed = new boolean[before.size()];
    while (m.find()) {
      int first = wordIndex(joined, m.start());
      int last = wordIndex(joined, m.end() - 1);
      for (int i = first; i <= last; i++) {
        consumed[i] = true;
      }
      boolean place =
          (first >= 1 && PREPOSITIONS.contains(before.get(first - 1)))
              || (first >= 2 && PREPOSITIONS.contains(before.get(first - 2)));
      other |= first >= clause && !place;
    }
    if (!other) {
      return false;
    }
    for (int i = 0; i < before.size(); i++) {
      if (!consumed[i] && PROPERTY.contains(before.get(i))) {
        return false;
      }
    }
    return true;
  }

  private static int wordIndex(String joined, int pos) {
    int spaces = 0;
    for (int i = 0; i < pos; i++) {
      if (joined.charAt(i) == ' ') {
        spaces++;
      }
    }
    return spaces;
  }

  /** A loan, a mortgage, financing, or "náklady na" right before the phrase. */
  private static boolean financing(List<String> words) {
    for (String w : words) {
      for (String start : FINANCING) {
        if (w.startsWith(start)) {
          return true;
        }
      }
    }
    int n = words.size();
    return n >= 2
        && COSTS.contains(words.get(n - 2))
        && (words.get(n - 1).equals("na") || words.get(n - 1).startsWith("spojen"));
  }

  /**
   * True if a "yes" is limited to a part: a limiting word before it in its clause ("pouze jedna
   * místnost má zateplení"), a part as its subject ("koupelna po rekonstrukci") or as its object
   * ("rekonstrukce koupelny", "zateplení střechy").
   */
  private static boolean limited(Doc doc, int start, int end, Set<String> parts) {
    if (containsAny(doc.wordsBefore(start, 6), LIMITERS)
        || containsAny(doc.wordsIn(start, end), LIMITERS)
        || containsAny(doc.clauseWordsAfter(end, 3), LIMITERS)) {
      return true; // pouze jedna místnost má zateplení, zateplený je jen strop
    }
    List<String> before = doc.wordsBefore(start, 3);
    if (containsAny(before, parts) && !containsAny(before, PROPERTY)) {
      return true;
    }
    List<String> after = doc.clauseWordsAfter(end, 1);
    return !after.isEmpty() && parts.contains(after.getFirst());
  }

  /**
   * True if a "no" is about the whole property: the property as the subject before it ("Dům není
   * zateplený", "Byt nebyl rekonstruován") or named in or after it ("nezateplená fasáda",
   * "Zateplení domu chybí"), and no part, limit or rest near it ("zbytek bytu v původním stavu",
   * "chodby domu jsou v původním stavu", "střecha domu není zateplená").
   */
  private static boolean whole(
      Doc doc, int start, int end, Set<String> subject, Set<String> property, Set<String> parts) {
    List<String> before = doc.wordsBefore(start, 4);
    if (containsAny(before, REST) || containsAny(before, LIMITERS)) {
      return false;
    }
    List<String> rest = new ArrayList<>(doc.wordsIn(start, end));
    rest.addAll(doc.clauseWordsAfter(end, 3));
    return (containsAny(before, subject) || containsAny(rest, property) || conditionOf(before))
        && !containsAny(before, parts)
        && !containsAny(rest, parts);
  }

  /** "Stav objektu: Před rekonstrukcí", "stav bytu: původní": the property's condition. */
  private static boolean conditionOf(List<String> before) {
    for (int i = 0; i + 1 < before.size(); i++) {
      if (before.get(i).equals("stav") && PROPERTY.contains(before.get(i + 1))) {
        return true;
      }
    }
    return false;
  }

  /**
   * What the phrases of one feature said (FIX-C). Any "yes" wins over a "no" about a part or
   * without a subject ("koupelna po rekonstrukci, zbytek v původním stavu" is YES). A "no" about
   * the whole property beats a limited "yes" ("Dům není zateplený, pouze jedna místnost má
   * zateplení" is NO); with an unlimited "yes" as well the text contradicts itself: UNKNOWN.
   */
  private static final class Votes {
    private boolean fullYes;
    private boolean limitedYes;
    private boolean wholeNo;
    private boolean otherNo;

    void yes(boolean limited) {
      if (limited) {
        limitedYes = true;
      } else {
        fullYes = true;
      }
    }

    void no(boolean whole) {
      if (whole) {
        wholeNo = true;
      } else {
        otherNo = true;
      }
    }

    Answer answer() {
      if (wholeNo) {
        return fullYes ? Answer.UNKNOWN : Answer.NO;
      }
      if (fullYes || limitedYes) {
        return Answer.YES;
      }
      return otherNo ? Answer.NO : Answer.UNKNOWN;
    }
  }

  // --- heating ----------------------------------------------------------------------------------

  private static final String L = "(?<![\\p{L}\\p{N}])";
  private static final String W = "\\p{L}*";

  /** A word that may link "vytápění" to its source: "vytápění je plynové", "topení z CZT". */
  private static final String LINK =
      "(?:(?:je|jsou|bylo|zajisten[oaeyi]|zajistuj[ei]|resen[oaeyi]|pomoci|prostrednictvim"
          + "|formou|na|z|ze)\\s+)?";

  /** "vytápění", "topení", "vytápěno", "topí se". */
  private static final String HEAT =
      "(?:vytap" + W + "|topen" + W + "|topi\\s+se|vytapi\\s+se|pritap" + W + ")";

  /**
   * An adjective between the words of a heating phrase ("plynový kondenzační kotel", "dálkovým
   * centrálním topením"), never a noun or "a": "plynový sporák a kotel" is a cooker and a boiler
   * (FIX-B).
   */
  private static final String ADJ =
      "\\p{L}{2,}(?:y|i|e|a|ou|ym|im|ymi|imi|eho|iho|emu|imu|ych|ich)\\s+";

  /** "dálkový", but not "dálkové ovládání / řízení / správa / přístup" (FIX-B). */
  private static final String DALKOV = "dalkov(?!\\p{L}*\\s+(?:ovlad|rizen|sprav|pristup))" + W;

  private static final Map<Heating, List<Pattern>> HEATING_TEXT =
      Map.of(
          Heating.GAS,
          patterns(
              L
                  + "plynov"
                  + W
                  + "\\s+(?:"
                  + ADJ
                  + "){0,2}?(?:kotl"
                  + W
                  + "|kotel|kotli"
                  + "|topen"
                  + W
                  + "|vytapen"
                  + W
                  + "|kamn"
                  + W
                  + "|topidl"
                  + W
                  + ")",
              L + "kondenzacn" + W + "\\s+(?:plynov" + W + "\\s+)?kot(?:el|l" + W + ")",
              L + "kot(?:el|l" + W + ")\\s+na\\s+(?:zemni\\s+)?plyn(?![\\p{L}])",
              // FIX-C: "Topení: Ústřední plynové", "ústřední - plynové"
              L + "ustredn" + W + "\\s*[-–,]?\\s*plynov" + W,
              L
                  + HEAT
                  + "(?:\\s*[:\\-–]\\s*|\\s+)"
                  + LINK
                  + "(?:zemnim\\s+)?plyn(?:em|ov"
                  + W
                  + ")?(?![\\p{L}])"),
          Heating.ELECTRIC,
          patterns(
              L + "elektrokot" + W,
              L
                  + "elektrick"
                  + W
                  + "\\s+(?:"
                  + ADJ
                  + ")?(?:kotl"
                  + W
                  + "|kotel|topen"
                  + W
                  + "|vytapen"
                  + W
                  + "|primotop"
                  + W
                  + "|topidl"
                  + W
                  + ")",
              L + "primotop" + W,
              L + "akumulacn" + W + "\\s+kam(?:n" + W + "|en)",
              L + "ustredn" + W + "\\s*[-–,]?\\s*elektrick" + W,
              L + "infra(?:panel" + W + "|topen" + W + "|\\s+panel" + W + ")",
              L
                  + HEAT
                  + "(?:\\s*[:\\-–]\\s*|\\s+)"
                  + LINK
                  + "(?:elektrin(?:ou|a|u|y)|elektrick"
                  + W
                  + ")"),
          Heating.HEAT_PUMP,
          patterns(L + "tepeln" + W + "\\s+cerpad" + W),
          Heating.SOLID_FUEL,
          patterns(
              L + "tuh(?:a|ych|ymi|e|ou|y)\\s+paliv" + W,
              L + "kot(?:el|l" + W + ")\\s+na\\s+(?:uhli|drevo|pelety|biomasu|stepku)",
              L + "kam(?:n" + W + "|en)\\s+na\\s+(?:drevo|uhli|pelety)",
              L + "pelet" + W,
              L + "zplynovac" + W + "\\s+kot" + W,
              L + "krbov" + W + "\\s+kam(?:n" + W + "|en)",
              L + "kachlov" + W + "\\s+kam(?:n" + W + "|en)",
              L + "teplovodn" + W + "\\s+krb" + W,
              L + HEAT + "\\s+" + LINK + "(?:uhlim|drevem|peletami)"),
          Heating.DISTRICT,
          patterns(
              // FIX-C: also "dálkový rozvod / zdroj / dodávka tepla"
              L
                  + DALKOV
                  + "\\s+(?:"
                  + ADJ
                  + "|(?:rozvod|zdroj|dodavk|privod)\\p{L}*\\s+)?(?:topen"
                  + W
                  + "|vytapen"
                  + W
                  + "|tepl"
                  + W
                  + ")",
              L + HEAT + "(?:\\s*[:\\-–]\\s*|\\s+)" + LINK + "(?:\\p{L}+\\s*[/,-]\\s*)?" + DALKOV,
              L + "czt(?![\\p{L}\\p{N}])",
              L + "ustredn" + W + "\\s*[-–,]?\\s*" + DALKOV,
              L + "(?:z|ze|na)\\s+teplarn" + W,
              L
                  + "centraln"
                  + W
                  + "\\s+(?:zasobovan"
                  + W
                  + "\\s+teplem|zdroj"
                  + W
                  + "\\s+tepl"
                  + W
                  + ")"),
          Heating.SOLAR,
          patterns(
              L + "solarn" + W + "\\s+(?:vytapen" + W + "|topen" + W + "|pritapen" + W + ")",
              L
                  + "(?:solarn"
                  + W
                  + "|fotovoltaick"
                  + W
                  + "|fotovoltaik"
                  + W
                  + "|fve)\\s+(?:\\p{L}+"
                  + "\\s+)?(?:pro|na|k)\\s+(?:\\p{L}+\\s+)?(?:vytapen"
                  + W
                  + "|topen"
                  + W
                  + "|pritapen"
                  + W
                  + ")",
              L
                  + HEAT
                  + "\\s+(?:je\\s+)?(?:pomoci\\s+|z\\s+|ze\\s+)?(?:solarn"
                  + W
                  + "|fotovolta"
                  + W
                  + "|fve)"),
          // FIX-C: central heating; it counts only while the text names no fuel or source
          Heating.CENTRAL,
          patterns(
              L + "(?:ustredn|centraln)" + W + "\\s+(?:" + ADJ + ")?(?:topen|vytapen)" + W,
              L + HEAT + "(?:\\s*[:\\-–]\\s*|\\s+)" + LINK + "(?:ustredn|centraln)" + W));

  private static void readHeating(Doc doc, Set<Heating> out, List<String> phrases) {
    List<int[]> ranges = new ArrayList<>();
    List<int[]> central = new ArrayList<>();
    for (Heating h : Heating.values()) {
      for (Pattern p : HEATING_TEXT.getOrDefault(h, List.of())) {
        Matcher m = p.matcher(doc.folded);
        while (m.find()) {
          if (negated(doc.wordsBefore(m.start(), 3), HEATING_SKIP)) {
            continue;
          }
          out.add(h);
          (h == Heating.CENTRAL ? central : ranges).add(new int[] {m.start(), m.end()});
        }
      }
    }
    // FIX-C: central heating only while no fuel or source is named; its phrases go with it
    dropCentralIfASourceIsKnown(out);
    if (out.contains(Heating.CENTRAL)) {
      ranges.addAll(central);
    }
    // overlapping matches ("vytápěn centrálním / dálkovým" + "dálkovým topením") make one phrase
    ranges.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(b[1], a[1]));
    int[] current = null;
    Set<String> seen = new LinkedHashSet<>();
    for (int[] r : ranges) {
      if (current != null && r[0] <= current[1]) {
        current[1] = Math.max(current[1], r[1]);
        continue;
      }
      if (current != null) {
        addPhrase(doc, current, seen, phrases);
      }
      current = new int[] {r[0], r[1]};
    }
    if (current != null) {
      addPhrase(doc, current, seen, phrases);
    }
  }

  private static void addPhrase(Doc doc, int[] range, Set<String> seen, List<String> phrases) {
    String key = doc.folded.substring(range[0], range[1]).replaceAll("\\s+", " ").strip();
    if (seen.add(key)) {
      phrases.add(doc.original(range[0], range[1]));
    }
  }

  // --- insulation -------------------------------------------------------------------------------

  private static final Pattern INSULATION =
      Pattern.compile(
          L
              + "(?:(ne)?zatepl"
              + W
              + "|tepeln"
              + W
              + "\\s+izolac"
              + W
              + "|(nizkoenergetick"
              + W
              + "|pasivn"
              + W
              + "\\s+(?:rodinn"
              + W
              + "\\s+)?(?:dum|domu|domek|domem|domy|standard"
              + W
              + ")))");

  private static Answer readInsulation(Doc doc) {
    Votes votes = new Votes();
    Matcher m = INSULATION.matcher(doc.folded);
    while (m.find()) {
      if (aboutAnotherObject(doc, m.start(), m.end())) {
        continue; // FIX-C: zateplená hospodářská budova, náklady na zateplení
      }
      boolean yes = false;
      boolean no = false;
      String word = doc.folded.substring(m.start(), m.end());
      List<String> before = doc.wordsBefore(m.start(), 3);
      // FIX-B: the rest of the clause, not only the first word ("Zateplení nebylo provedeno")
      String after =
          firstOf(
              doc.clauseWordsAfter(m.end(), 6),
              INSULATION_AFTER_NO,
              "no",
              INSULATION_AFTER_HYPO,
              "hypo");
      boolean lowEnergy = m.group(2) != null;
      if (m.group(1) != null) {
        no = true; // nezateplený, nezateplená fasáda
      } else if (lowEnergy) {
        if (!negated(before, NEGATION) && !containsAny(before, HYPOTHETICAL)) {
          yes = true;
        }
      } else if (word.startsWith("zateplit") || word.startsWith("zateplovat")) {
        // an infinitive: "je nutné zateplit" says it is not insulated; "lze zateplit" nothing
        if (containsAny(before, NEED)) {
          no = true;
        }
      } else if (negated(before, NEGATION)
          || containsAny(before, participle(word) ? NEED_BEFORE_PARTICIPLE : NEED)) {
        no = true; // není zateplený, bez zateplení, chybí zateplení, nutné zateplení
      } else if ("no".equals(after)) {
        no = true; // zateplení chybí, zateplení je nutné, Zateplení: ne, … nebylo provedeno
      } else if (containsAny(before, HYPOTHETICAL)
          || before.contains("k")
          || before.contains("ke")
          || "hypo".equals(after)) {
        // plánované zateplení, možnost zateplení, dům k zateplení, zateplení je v plánu
      } else {
        yes = true;
      }
      if (yes) {
        votes.yes(limited(doc, m.start(), m.end(), INSULATION_PARTS));
      } else if (no) {
        votes.no(
            whole(
                doc,
                m.start(),
                m.end(),
                INSULATION_WHOLE_SUBJECT,
                INSULATION_WHOLE,
                INSULATION_PARTS));
      }
    }
    return votes.answer();
  }

  // --- reconstruction ---------------------------------------------------------------------------

  private static final String REK = "rekonstrukc" + W;

  /** Month names as written in dates ("v říjnu", "od března", "listopad"), folded. */
  private static final String MONTH =
      "(?:led(?:en|na|nu)|unor(?:a|u)?|brez(?:en|na|nu)|dub(?:en|na|nu)|kvet(?:en|na|nu)"
          + "|cerven(?:ec|ce|ci)|cerv(?:en|na|nu)|srp(?:en|na|nu)|zari|rij(?:en|na|nu)"
          + "|listopad(?:u)?|prosin(?:ec|ce|ci))";

  /** A word, a number or a range ("2010–2015") between the words of a phrase. */
  private static final String TOKEN = "[^\\s.!?;,]+";

  private static final String DONE =
      "(?:probehl"
          + W
          + "|proveden"
          + W
          + "|provedl"
          + W
          + "|dokoncen"
          + W
          + "|realizovan"
          + W
          + "|uskutecn"
          + W
          + "|dosl"
          + W
          + ")";

  /** Phrases that say the property was reconstructed. */
  private static final List<Pattern> RECONSTRUCTED =
      patterns(
          // po rekonstrukci, po kompletní (a nákladné) rekonstrukci: adjectives only in between
          L + "po\\s+(?:\\p{L}+[eiy]\\s+(?:a\\s+)?){0,2}?" + REK,
          // zrekonstruovaný, rekonstruováno
          L + "z?rekonstruovan" + W,
          // prošel (v roce 2016 kompletní a vkusnou) rekonstrukcí
          L + "pros(?:el|la|lo|ly)\\s+(?:" + TOKEN + "\\s+){0,6}?" + REK,
          // rekonstrukce proběhla / byla provedena
          L + REK + "\\s+(?:" + TOKEN + "\\s+){0,3}?" + DONE,
          // proběhla (kompletní) rekonstrukce, byla provedena rekonstrukce
          L + DONE + "\\s+(?:" + TOKEN + "\\s+){0,3}?" + REK,
          // rekonstrukce v roce 2019, rekonstrukce (2019), rekonstrukce domu: 2019 (not "z roku");
          // FIX-C: rekonstrukce v říjnu 2025, rekonstrukce: rok 2019, rekonstrukce 10/2025
          L
              + REK
              + "(?:\\s+(?:domu|bytu|objektu|stavby|budovy))?\\s*(?:[:(]\\s*)?"
              + "(?:v\\s+(?:roce|r\\.)\\s*|roku\\s+|rok\\s+|(?:v\\s+)?"
              + MONTH
              + "\\s+|(?:0?[1-9]|1[0-2])\\s?/\\s?)?\\(?(?:19|20)\\d\\d(?!\\d)",
          // částečná / kompletní / celková rekonstrukce
          L + "(?:castecn|kompletn|celkov|rozsahl|nedavn|citliv|generaln)" + W + "\\s+" + REK);

  /** Phrases that say it was not (yet) reconstructed. */
  private static final List<Pattern> NOT_RECONSTRUCTED =
      patterns(
          L + "pred\\s+(?:\\p{L}+\\s+)?" + REK,
          L + "ke?\\s+(?:\\p{L}+\\s+)?" + REK,
          L + "(?:nutn|potreb|vyzad|ceka|nezbytn)" + W + "\\s+(?:\\p{L}+\\s+){0,2}?" + REK,
          L + REK + "\\s+(?:je\\s+|bude\\s+)?(?:nutn|potreb|nezbytn)" + W,
          L + "nez?rekonstruovan" + W,
          // v původním stavu (not "původní stavba")
          L + "puvodn" + W + "\\s+stav(?:u|e|em)?(?![\\p{L}])");

  /** Words before a year that make it the construction year, not the reconstruction's. */
  private static final Pattern BUILT =
      Pattern.compile("(?:postaven|vystavb|kolaudac|kolaudovan|z\\s+roku|rok\\w*\\s+vystavby)");

  /** How far around a phrase (in characters, within the sentence) a year is looked for. */
  private static final int YEAR_WINDOW = 45;

  private static Answer readReconstruction(Doc doc, int[] yearOut) {
    Votes votes = new Votes();
    int bestYear = 0;
    for (Pattern p : RECONSTRUCTED) {
      Matcher m = p.matcher(doc.folded);
      while (m.find()) {
        if (aboutAnotherObject(doc, m.start(), m.end())) {
          continue; // FIX-C: zrekonstruovaný aquapark, lokalita prochází rozsáhlou rekonstrukcí
        }
        List<String> before = doc.wordsBefore(m.start(), 3);
        List<String> after = doc.clauseWordsAfter(m.end(), 4);
        List<String> inside = doc.wordsIn(m.start(), m.end());
        boolean whole =
            whole(doc, m.start(), m.end(), PROPERTY_SUBJECT, PROPERTY, RECONSTRUCTION_PARTS);
        if (!before.isEmpty() && AWAITING.contains(before.getLast())) {
          continue; // k rekonstrukci (…), před kompletní rekonstrukcí: the NO phrases count it
        }
        if (negated(before, NEGATION)) {
          // není po rekonstrukci, nebyl rekonstruován (not "bez RK po rekonstrukci")
          votes.no(whole);
          continue;
        }
        // FIX-B: a negation, a need, a plan or a future inside the phrase itself
        if (containsAny(inside, INNER_NO)) {
          votes.no(whole); // rekonstrukce nebyla provedena, rekonstrukce musí být provedena
          continue;
        }
        if (containsAny(inside, INNER_FUTURE)) {
          continue; // rekonstrukce bude provedena v roce 2027
        }
        boolean participle =
            doc.folded.startsWith("rekonstruovan", m.start())
                || doc.folded.startsWith("zrekonstruovan", m.start());
        if (containsAny(before, participle ? NEED_BEFORE_PARTICIPLE : NEED)
            || containsAny(after.subList(0, Math.min(2, after.size())), NEED)) {
          votes.no(whole); // nutná kompletní rekonstrukce, kompletní rekonstrukce nutná
          continue;
        }
        if (containsAny(before, HYPOTHETICAL) || containsAny(after, FUTURE)) {
          continue; // bude zrekonstruován, po rekonstrukci vznikne …
        }
        if (containsAny(before, ONGOING)
            || containsAny(after.subList(0, Math.min(2, after.size())), ONGOING)) {
          continue; // FIX-C: prochází kompletní rekonstrukcí, kompletní rekonstrukce probíhá
        }
        votes.yes(limited(doc, m.start(), m.end(), RECONSTRUCTION_PARTS));
        bestYear = Math.max(bestYear, yearNear(doc, m.start(), m.end()));
      }
    }
    for (Pattern p : NOT_RECONSTRUCTED) {
      Matcher m = p.matcher(doc.folded);
      while (m.find()) {
        List<String> before = doc.wordsBefore(m.start(), 2);
        if (negated(before, NEGATION)) {
          continue; // bez nutnosti rekonstrukce, není nutná rekonstrukce
        }
        if (aboutAnotherObject(doc, m.start(), m.end())) {
          continue; // FIX-C: garáž k rekonstrukci
        }
        votes.no(whole(doc, m.start(), m.end(), PROPERTY_SUBJECT, PROPERTY, RECONSTRUCTION_PARTS));
      }
    }
    yearOut[0] = bestYear;
    return votes.answer();
  }

  /**
   * A year in running text: four digits not followed by an area, a price or more digits ("pozemek
   * 2000 m2", "za 1990 000 Kč" are no years; FIX-B).
   */
  private static final Pattern TEXT_YEAR =
      Pattern.compile(
          "(?<!\\d)((?:18|19|20)\\d\\d)(?!\\d|\\s*(?:m2|m²|m(?![\\p{L}])|kc|,-|tis|\\d))");

  /** The rest of a range after a year: "2015–2018", "2012 až 2015", "2022 a 2025" → the last. */
  private static final Pattern RANGE_END =
      Pattern.compile("^\\s*(?:[-–]|az|a|do)\\s*((?:19|20)\\d\\d)(?!\\d)");

  /** The start of a range before its last year: "2012 až ", "2022 a ", "2 000 - ". */
  private static final String RANGE_START =
      "(?:(?:18|19|20)\\d\\d|\\d\\s?\\d{3})\\s*(?:[-–]|az|a|do)\\s*";

  /**
   * What introduces a year: "v roce", "roku", "r.", "v letech" (FIX-B); "rok", "mezi lety", "na
   * přelomu let", a month ("v říjnu 2026"), a season ("v létě 2023"), a month number ("10/2025"),
   * "dokončená" (FIX-C); also before the last year of a range ("v letech 2012 až 2015").
   */
  private static final Pattern YEAR_INTRO =
      Pattern.compile(
          "(?:v\\s+roce|roku|(?<![\\p{L}])r\\.|(?:v|mezi)\\s+lety|v\\s+letech|letech"
              + "|(?<![\\p{L}])rok|na\\s+prelomu\\s+(?:let|roku)|(?<![\\p{L}])"
              + MONTH
              + "|v\\s+lete|na\\s+jare|na\\s+podzim|v\\s+zime|dokoncen\\p{L}*"
              + "|(?<![\\p{L}\\d])(?:0?[1-9]|1[0-2])\\s?/)\\s*\\(?\\s*(?:"
              + RANGE_START
              + ")?$");

  /** A relative clause after a comma: "…, která proběhla v roce 2020". */
  private static final Pattern RELATIVE =
      Pattern.compile("\\s*(?:ktera|ktery|ktere|kterou|kterym|kdy|jez)(?![\\p{L}])");

  /** "…, kdy prošel rekonstrukcí": the year before is the reconstruction's too. */
  private static final Pattern WHEN = Pattern.compile("^\\s*,?\\s*kdy(?![\\p{L}])");

  /** Only spaces and punctuation between a phrase and a year: "rekonstruováno 2018". */
  private static final Pattern ADJACENT = Pattern.compile("^[\\s:(\\-–]*$");

  /**
   * The year of a reconstruction phrase (FIX-B): in the phrase, else after it (same sentence, at
   * most {@value #YEAR_WINDOW} characters) when introduced ({@link #YEAR_INTRO}: "v roce", "roku",
   * a month, …) or right next to it, else before it when introduced so. Never a construction year
   * ("z roku", "postaven v roce 1919"; FIX-C), an area or a price; of a range the last year. 0 if
   * none.
   */
  private static int yearNear(Doc doc, int start, int end) {
    String text = doc.folded;
    int inside = 0;
    int insideEnd = -1;
    Matcher in = TEXT_YEAR.matcher(text).region(start, end).useTransparentBounds(true);
    while (in.find()) {
      int value = Integer.parseInt(in.group(1));
      if (plausibleYear(value) && value >= inside && !buildYear(doc, in.start(1), in.end(1))) {
        inside = value;
        insideEnd = in.end();
      }
    }
    if (inside > 0) {
      return rangeEnd(text, insideEnd, inside);
    }
    int sentenceEnd = Math.min(doc.sentenceEnd(end), end + YEAR_WINDOW);
    Matcher after = TEXT_YEAR.matcher(text).region(end, sentenceEnd).useTransparentBounds(true);
    while (after.find()) {
      String between = text.substring(end, after.start());
      int value = Integer.parseInt(after.group(1));
      // past a comma only a short tail ("…, dokončená v říjnu 2026") or a relative clause ("…,
      // která proběhla v roce 2020"), not another clause ("prošlo rekonstrukcí, horní patro bylo
      // upraveno v roce 2016"; FIX-C)
      int comma = between.lastIndexOf(',');
      if (plausibleYear(value)
          && !BUILT.matcher(between).find()
          && !buildYear(doc, after.start(1), after.end(1))
          && (comma < 0
              || doc.wordsIn(end + comma, after.start()).size() <= 3
              || RELATIVE.matcher(between.substring(comma + 1)).lookingAt())
          && (YEAR_INTRO.matcher(between).find() || ADJACENT.matcher(between).matches())) {
        return rangeEnd(text, after.end(), value);
      }
    }
    int sentenceStart = Math.max(doc.sentenceStart(start), start - YEAR_WINDOW);
    Matcher before =
        TEXT_YEAR.matcher(text).region(sentenceStart, start).useTransparentBounds(true);
    int found = 0;
    while (before.find()) {
      String lead = text.substring(sentenceStart, before.start());
      int value = Integer.parseInt(before.group(1));
      // a construction year only when governed by the construction word ("postaven v roce 1919"),
      // and not when the phrase says it happened then ("zkolaudován v roce 2015, kdy prošel …")
      if (plausibleYear(value)
          && (!buildYear(doc, before.start(1), before.end(1))
              || WHEN.matcher(text.substring(before.end(), start)).lookingAt())
          && YEAR_INTRO.matcher(lead).find()) {
        found = rangeEnd(text, before.end(), value);
      }
    }
    return found;
  }

  /**
   * A construction word right before a year, nothing but words in between: "postaven v roce 1919",
   * "postavený přibližně v roce 2021", "z roku 1919", "rok výstavby: 1975", "kolaudace 2008"
   * (FIX-C).
   */
  private static final Pattern BUILT_BEFORE_YEAR =
      Pattern.compile(
          "(?:postav(?:en|il)|vystaven|vystavb|vybudovan|kolaudac|kolaudovan|zkolaudovan"
              + "|z\\s+roku|rok\\p{L}*\\s+(?:vystavby|kolaudace))\\p{L}*[^\\d!?;,\\n•]{0,22}$");

  /** A construction word right after a year: "v roce 1919 postavený dům" (FIX-C). */
  private static final Pattern BUILT_AFTER_YEAR =
      Pattern.compile(
          "^\\s*(?:[-–]\\s*(?:18|19|20)\\d\\d\\s*)?,?\\s*(?:(?:byl|byla|bylo|je)\\s+)?"
              + "(?:postaven|vystaven|vybudovan|kolaudovan|zkolaudovan)");

  /**
   * True if the year at {@code [start, end)} is governed by a construction word ("Dům byl postaven
   * v roce 1919 a … prošel několika rekonstrukcemi"): a construction year, never the
   * reconstruction's (FIX-C). Looks at most 45 characters back, within the sentence.
   */
  private static boolean buildYear(Doc doc, int start, int end) {
    String text = doc.folded;
    int from = Math.max(doc.sentenceStart(start), start - 45);
    return BUILT_BEFORE_YEAR.matcher(text.substring(from, start)).find()
        || BUILT_AFTER_YEAR
            .matcher(text)
            .region(end, Math.min(text.length(), end + 40))
            .lookingAt();
  }

  /** {@code year}, or the last year of a range that starts with it ("2015–2018" → 2018). */
  private static int rangeEnd(String text, int yearEnd, int year) {
    Matcher m = RANGE_END.matcher(text).region(yearEnd, text.length());
    if (m.find()) {
      int last = Integer.parseInt(m.group(1));
      if (plausibleYear(last) && last >= year) {
        return last;
      }
    }
    return year;
  }

  // --- energy class in text ---------------------------------------------------------------------

  private static final Pattern ENERGY_TEXT =
      Pattern.compile(
          L
              + "(?i:penb|enb|energeticky\\s+stitek|energeticky\\s+prukaz"
              + "|prukaz\\s+energeticke\\s+narocnosti(?:\\s+budovy)?"
              + "|stitek\\s+energeticke\\s+narocnosti"
              + "(?:\\s+budovy)?|energeticka\\s+narocnost(?:\\s+budovy)?|energeticke\\s+narocnosti"
              + "(?:\\s+budovy)?|energetick\\p{L}*\\s+trid\\p{L}*|trid\\p{L}*\\s+energeticke"
              + "\\s+narocnosti(?:\\s+budovy)?|trid\\p{L}*\\s+penb)"
              + "(?:\\s*[:=\\-–]\\s*|\\s+)(?:(?i:je|tridy|trida|tride|tridu|spada\\s+do|do|v|ve)"
              + "\\s+)?([A-G])(?![\\p{L}\\p{N}])");

  private static String readEnergyClass(Doc doc) {
    Matcher m = ENERGY_TEXT.matcher(doc.foldedKeepCase);
    return m.find() ? m.group(1) : null;
  }

  // =============================================================================================
  // helpers
  // =============================================================================================

  private static List<Pattern> patterns(String... regexes) {
    return Arrays.stream(regexes).map(Pattern::compile).toList();
  }

  private static boolean containsAny(List<String> words, Set<String> set) {
    for (String w : words) {
      if (set.contains(w)) {
        return true;
      }
    }
    return false;
  }

  /**
   * True if {@code before} (the words right before a phrase) negates it. "bez" counts only right
   * before the phrase: "bez rekonstrukce", not "byt bez RK po rekonstrukci" (FIX-B).
   */
  private static boolean negated(List<String> before, Set<String> negations) {
    for (int i = 0; i < before.size(); i++) {
      String w = before.get(i);
      if (negations.contains(w) && (!w.equals("bez") || i == before.size() - 1)) {
        return true;
      }
    }
    return false;
  }

  /** The label of the set that the first word of {@code words} found in either set belongs to. */
  private static String firstOf(
      List<String> words, Set<String> first, String firstLabel, Set<String> second, String label) {
    for (String w : words) {
      if (first.contains(w)) {
        return firstLabel;
      }
      if (second.contains(w)) {
        return label;
      }
    }
    return null;
  }

  /** A field value folded: lower case, no diacritics, "_" as space, spaces collapsed. */
  private static String foldField(String value) {
    String v = TextNormalizer.normalizeToNull(value);
    if (v == null) {
      return null;
    }
    return fold(v, true).replace('_', ' ').replaceAll("\\s+", " ").strip();
  }

  /**
   * Folds {@code s} character by character (so positions stay the same): diacritics removed,
   * optionally lower case, every whitespace a space except line breaks ({@code \n}).
   */
  static String fold(String s, boolean lower) {
    char[] out = new char[s.length()];
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      char f;
      if (c == '\n' || c == '\r') {
        f = '\n';
      } else if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
        f = ' ';
      } else if (c < 128) {
        f = c;
      } else {
        String d = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
        f = d.isEmpty() ? c : d.charAt(0);
      }
      out[i] = lower ? Character.toLowerCase(f) : f;
    }
    return new String(out);
  }

  /** A text with its folded forms and sentence ends. */
  private static final class Doc {
    /** "r." (roku) is an abbreviation, not a sentence end: "po rekonstrukci r. 2008" (FIX-B). */
    private static final Pattern SENTENCE_END =
        Pattern.compile("[!?;\\n•]|(?<!\\d)(?<!\\br)\\.(?!\\d)|(?<!\\br)\\.(?=\\s)");

    private static final Pattern CLAUSE_END = Pattern.compile("[,()–]|\\s-\\s");
    private static final Pattern WORD = Pattern.compile("\\p{L}+");

    final String original;
    final String folded;
    final String foldedKeepCase;
    private final int[] ends;
    private final int[] clauseEnds;

    Doc(String text) {
      this.original = text;
      this.folded = fold(text, true);
      this.foldedKeepCase = fold(text, false);
      List<Integer> found = new ArrayList<>();
      Matcher m = SENTENCE_END.matcher(folded);
      while (m.find()) {
        found.add(m.start());
      }
      this.ends = found.stream().mapToInt(Integer::intValue).toArray();
      Matcher c = CLAUSE_END.matcher(folded);
      while (c.find()) {
        found.add(c.start());
      }
      this.clauseEnds = found.stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    /** The original text of a folded range, whitespace collapsed. */
    String original(int start, int end) {
      return original.substring(start, end).replaceAll("\\s+", " ").strip();
    }

    /** Start of the sentence that contains {@code pos}. */
    int sentenceStart(int pos) {
      return start(ends, pos);
    }

    /** End (exclusive) of the sentence that contains {@code pos}. */
    int sentenceEnd(int pos) {
      return end(ends, pos);
    }

    /** Up to {@code n} words right before {@code pos} in its clause (commas end a clause). */
    List<String> wordsBefore(int pos, int n) {
      List<String> words = new ArrayList<>();
      Matcher w = WORD.matcher(folded.substring(start(clauseEnds, pos), pos));
      while (w.find()) {
        words.add(w.group());
      }
      return words.subList(Math.max(0, words.size() - n), words.size());
    }

    /** Up to {@code n} words right after {@code pos} in its clause. */
    List<String> wordsAfter(int pos, int n) {
      List<String> words = new ArrayList<>();
      Matcher w = WORD.matcher(folded.substring(pos, Math.max(pos, end(clauseEnds, pos))));
      while (w.find() && words.size() < n) {
        words.add(w.group());
      }
      return words;
    }

    /**
     * Up to {@code n} words after {@code pos} in its clause, up to a conjunction ("a", "ale", …)
     * that starts a new clause without a comma: "Byt je po rekonstrukci a můžete se nastěhovat".
     */
    List<String> clauseWordsAfter(int pos, int n) {
      List<String> words = new ArrayList<>();
      for (String w : wordsAfter(pos, n)) {
        if (CONJUNCTIONS.contains(w)) {
          break;
        }
        words.add(w);
      }
      return words;
    }

    /**
     * Up to {@code n} words right before {@code pos} in its clause, back to a conjunction that
     * starts the clause without a comma ("Financování je možné a dům je zateplený"; FIX-C).
     */
    List<String> clauseWordsBefore(int pos, int n) {
      List<String> words = wordsBefore(pos, n);
      for (int i = words.size() - 1; i >= 0; i--) {
        if (CONJUNCTIONS.contains(words.get(i))) {
          return words.subList(i + 1, words.size());
        }
      }
      return words;
    }

    /** The words between {@code start} and {@code end}. */
    List<String> wordsIn(int start, int end) {
      List<String> words = new ArrayList<>();
      Matcher w = WORD.matcher(folded.substring(start, end));
      while (w.find()) {
        words.add(w.group());
      }
      return words;
    }

    private static int start(int[] boundaries, int pos) {
      int start = 0;
      for (int e : boundaries) {
        if (e >= pos) {
          break;
        }
        start = e + 1;
      }
      return start;
    }

    private int end(int[] boundaries, int pos) {
      for (int e : boundaries) {
        if (e >= pos) {
          return e;
        }
      }
      return folded.length();
    }
  }
}
