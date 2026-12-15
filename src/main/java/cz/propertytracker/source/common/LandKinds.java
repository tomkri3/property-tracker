package cz.propertytracker.source.common;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What kind of plot a title, a category or a "Druh pozemku" value says (docs/CONTRACTS.md, "Land").
 * The sites never agree on names, so the kind is derived from Czech keywords:
 *
 * <ul>
 *   <li>{@link Kind#BUILDING}: stored as {@link #SUBTYPE_BUILDING} in {@code listing.subtype}
 *       (stavební pozemek/parcela, pozemek k bydlení/výstavbě/zastavění, vhodný ke stavbě, "pro
 *       bydlení", RD). A building signal anywhere in the text wins over a garden or forest mention
 *       ("pozemek se zahradou, vhodný ke stavbě");
 *   <li>{@link Kind#OTHER}: the text says the object itself is another kind: orná půda, pole,
 *       louka, les, zahrada, sad, vinice, rybník/vodní plocha, zemědělský pozemek, trvalý travní
 *       porost, pastvina. Such a plot is stored with {@link #SUBTYPE_OTHER} (never dropped);
 *   <li>{@link Kind#UNKNOWN}: anything else ("pozemek", "investiční pozemek", "komerční"); the
 *       subtype stays null.
 * </ul>
 *
 * A kind word is only read as the object: after "prodej" in the genitive ("prodej louky"), or as
 * the value / first words of the text in the nominative ("Louka", "Zahrada 400 m2"). Place and
 * street names ("Louky", "Loučka", "Lesní", "Zahrádky", "Sady") and descriptions ("s výhledem na
 * les", "přiléhá k lesu", "pozemek u lesa") are not.
 */
public final class LandKinds {

  /** The one canonical value of {@code listing.subtype} for a building plot. */
  public static final String SUBTYPE_BUILDING = "stavebni";

  /** A plot whose text says it is another kind (field, meadow, forest, garden, ...). */
  public static final String SUBTYPE_OTHER = "ostatni";

  /** Result of {@link #classify}. */
  public enum Kind {
    BUILDING,
    OTHER,
    UNKNOWN;

    /** The value for {@code listing.subtype}; null when ambiguous. */
    public String subtype() {
      return switch (this) {
        case BUILDING -> SUBTYPE_BUILDING;
        case OTHER -> SUBTYPE_OTHER;
        case UNKNOWN -> null;
      };
    }
  }

  private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

  private static final Pattern BUILDING =
      Pattern.compile(
          "\\bstaveb\\w*\\s+(?:pozem|parcel|misto|lokalit)|\\bstavebni\\b"
              + "|\\bpozem\\w*\\s+(?:k|ke)\\s+(?:bydlen|vystavb|zastavb|stavb)"
              + "|\\bparcel\\w*\\s+(?:k|ke)\\s+(?:bydlen|vystavb|stavb)"
              + "|\\bvhodn\\w*\\s+(?:k|ke|pro)\\s+(?:vystavb|zastavb|stavb|bydlen)"
              + "|\\bpro\\s+(?:bydlen|vystavbu|stavbu)|\\bpozem\\w*\\s*/\\s*bydlen"
              + "|\\bk\\s+vystavb|\\bbydlen|\\brd\\b",
          FLAGS);

  /** "prodej louky", "prodám pole 500 m2", "k prodeji zahrada": the genitive after a sale word. */
  private static final String SALE = "(?:prodej|k\\s+prodeji)";

  /** The verbs take the accusative: "prodám louku", "nabízím ornou půdu". */
  private static final String SALE_VERB = "(?:prodam|prodame|nabizim|nabizime|koupe)";

  private static final String ACCUSATIVE =
      "(?:louku|les|zahradu|pole|sad|vinici|chmelnici|rybnik|vodni\\s+plochu|ornou\\s+pudu"
          + "|zemedelskou\\s+pudu|zemedelsky\\s+pozemek|zemedelske\\s+pozemky|pastvinu"
          + "|trvaly\\s+travni\\s+porost|lesni\\s+pozemek|ovocny\\s+sad)";

  private static final String GENITIVE =
      "(?:louky|luk|lesa|lesu|zahrady|zahrad|pole|poli|sadu|vinice|vinic|chmelnice|rybnika|rybniku"
          + "|vodni\\s+plochy|orne\\s+pudy|zemedelskych\\s+pozemku|zemedelskeho\\s+pozemku"
          + "|zemedelske\\s+pudy|travniho\\s+porostu|pastviny|pastvin|lesniho\\s+pozemku"
          + "|ovocneho\\s+sadu)";

  /** The value of a "Druh pozemku" field or the first words of a title, nominative. */
  private static final String NOMINATIVE =
      "(?:louka|les|zahrada|pole|sad|vinice|chmelnice|rybnik|vodni\\s+plocha|orna\\s+puda"
          + "|zemedelsky\\s+pozemek|zemedelske\\s+pozemky|zemedelska\\s+puda"
          + "|trvaly\\s+travni\\s+porost|pastvina|lesni\\s+pozemek|ovocny\\s+sad)";

  private static final Pattern OTHER =
      Pattern.compile(
          "^\\s*"
              + SALE
              + "\\s+"
              + GENITIVE
              + "(?![\\p{L}])"
              + "|^\\s*"
              + SALE_VERB
              + "\\s+"
              + ACCUSATIVE
              + "(?![\\p{L}])"
              + "|^\\s*(?:zahrady|lesy|pole)\\s*$" // plural, only as a whole field value
              + "|^\\s*"
              + NOMINATIVE
              + "(?:\\s*[-–,:(/]|\\s+\\d|\\s*$)",
          FLAGS);

  private LandKinds() {}

  /** Lower case without diacritics, whitespace collapsed, underscores as spaces. */
  static String fold(String text) {
    if (text == null) {
      return "";
    }
    String s = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    return s.toLowerCase(Locale.ROOT).replace('_', ' ').replaceAll("\\s+", " ").strip();
  }

  /** The kind a short text (title, category, "Druh pozemku") says. */
  public static Kind classify(String text) {
    String s = fold(text);
    if (s.isEmpty()) {
      return Kind.UNKNOWN;
    }
    if (BUILDING.matcher(s).find()) {
      return Kind.BUILDING;
    }
    return OTHER.matcher(s).find() ? Kind.OTHER : Kind.UNKNOWN;
  }
}
