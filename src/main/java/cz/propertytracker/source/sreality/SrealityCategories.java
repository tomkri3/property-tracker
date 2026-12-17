package cz.propertytracker.source.sreality;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.common.Dispositions;
import cz.propertytracker.source.common.TextNormalizer;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The sreality codebooks the adapter reads: {@code category_main_cb} (flat, house) and {@code
 * category_sub_cb} (the flat's disposition or the house's sub-type).
 *
 * <p>Every codebook value in the JSON carries its display name ({@code {"name": "3+kk", "value":
 * 6}}). The table maps the known values; a value missing from it, or whose name differs from the
 * table's, is mapped from the name instead, so a wrong or new table entry never stores a wrong
 * disposition.
 *
 * <table>
 *   <caption>category_sub_cb</caption>
 *   <tr><th>value</th><th>name</th><th>stored as</th><th>evidence</th></tr>
 *   <tr><td>2..9</td><td>1+kk, 1+1, 2+kk, 2+1, 3+kk, 3+1, 4+kk, 4+1</td><td>disposition</td>
 *       <td>fixtures</td></tr>
 *   <tr><td>10, 11</td><td>5+kk, 5+1</td><td>disposition</td><td>codebook</td></tr>
 *   <tr><td>12</td><td>6 a více</td><td>disposition null (not canonical)</td><td>codebook</td></tr>
 *   <tr><td>16</td><td>Atypický</td><td>disposition {@code atyp}</td><td>fixtures</td></tr>
 *   <tr><td>47</td><td>Pokoj</td><td>disposition null</td><td>codebook</td></tr>
 *   <tr><td>33, 37, 43</td><td>Chata, Rodinný, Chalupa</td><td>subtype</td><td>fixtures</td></tr>
 *   <tr><td>35, 39, 40, 44, 54</td><td>Památka/jiné, Vila, Na klíč, Zemědělská usedlost,
 *       Vícegenerační dům</td><td>subtype</td><td>codebook</td></tr>
 * </table>
 *
 * "fixtures": seen in the 2026-12-09 MSK lists; "codebook": the public sreality codebook, not in
 * the fixtures (the name check above guards them).
 */
final class SrealityCategories {

  /** {@code category_main_cb} of flats. */
  static final int MAIN_FLAT = 1;

  /** {@code category_main_cb} of houses. */
  static final int MAIN_HOUSE = 2;

  /** {@code category_type_cb} of a sale ("Prodej"). */
  static final int TYPE_SALE = 1;

  /**
   * One {@code category_sub_cb} value.
   *
   * @param type the main category it belongs to
   * @param name sreality's display name
   */
  record Sub(PropertyType type, String name) {}

  /** The known {@code category_sub_cb} values (see the class comment). */
  static final Map<Integer, Sub> SUB =
      Map.ofEntries(
          Map.entry(2, new Sub(PropertyType.FLAT, "1+kk")),
          Map.entry(3, new Sub(PropertyType.FLAT, "1+1")),
          Map.entry(4, new Sub(PropertyType.FLAT, "2+kk")),
          Map.entry(5, new Sub(PropertyType.FLAT, "2+1")),
          Map.entry(6, new Sub(PropertyType.FLAT, "3+kk")),
          Map.entry(7, new Sub(PropertyType.FLAT, "3+1")),
          Map.entry(8, new Sub(PropertyType.FLAT, "4+kk")),
          Map.entry(9, new Sub(PropertyType.FLAT, "4+1")),
          Map.entry(10, new Sub(PropertyType.FLAT, "5+kk")),
          Map.entry(11, new Sub(PropertyType.FLAT, "5+1")),
          Map.entry(12, new Sub(PropertyType.FLAT, "6 a více")),
          Map.entry(16, new Sub(PropertyType.FLAT, "Atypický")),
          Map.entry(47, new Sub(PropertyType.FLAT, "Pokoj")),
          Map.entry(33, new Sub(PropertyType.HOUSE, "Chata")),
          Map.entry(35, new Sub(PropertyType.HOUSE, "Památka/jiné")),
          Map.entry(37, new Sub(PropertyType.HOUSE, "Rodinný")),
          Map.entry(39, new Sub(PropertyType.HOUSE, "Vila")),
          Map.entry(40, new Sub(PropertyType.HOUSE, "Na klíč")),
          Map.entry(43, new Sub(PropertyType.HOUSE, "Chalupa")),
          Map.entry(44, new Sub(PropertyType.HOUSE, "Zemědělská usedlost")),
          Map.entry(54, new Sub(PropertyType.HOUSE, "Vícegenerační dům")));

  private static final Pattern MARKS = Pattern.compile("\\p{M}+");
  private static final Pattern NOT_SLUG = Pattern.compile("[^a-z0-9+]+");

  private SrealityCategories() {}

  /** FLAT for {@code category_main_cb} 1, HOUSE for 2, else UNKNOWN. */
  static PropertyType type(Integer mainValue) {
    if (mainValue == null) {
      return PropertyType.UNKNOWN;
    }
    return switch (mainValue) {
      case MAIN_FLAT -> PropertyType.FLAT;
      case MAIN_HOUSE -> PropertyType.HOUSE;
      default -> PropertyType.UNKNOWN;
    };
  }

  /** The {@code category_main_cb} of a partition type. */
  static int mainValue(PropertyType type) {
    return switch (type) {
      case FLAT -> MAIN_FLAT;
      case HOUSE -> MAIN_HOUSE;
      case LAND, UNKNOWN -> throw new IllegalArgumentException("no sreality category for " + type);
    };
  }

  /** The web URL segment of a main category: {@code byt}, {@code dum}; null otherwise. */
  static String webSegment(PropertyType type) {
    return switch (type) {
      case FLAT -> "byt";
      case HOUSE -> "dum";
      case LAND, UNKNOWN -> null; // sreality stays disabled and is not crawled for plots
    };
  }

  /**
   * The display name of a {@code category_sub_cb}: the table's when the JSON name agrees with it
   * (or is missing), else the JSON name; null if neither is known.
   */
  static String subName(Integer value, String jsonName) {
    String name = TextNormalizer.normalizeToNull(jsonName);
    Sub known = value == null ? null : SUB.get(value);
    if (known != null && (name == null || slug(name).equals(slug(known.name())))) {
      return known.name();
    }
    return name;
  }

  /** The canonical disposition of a flat's {@code category_sub_cb}, or null. */
  static String disposition(Integer value, String jsonName) {
    return Dispositions.canonical(subName(value, jsonName)).orElse(null);
  }

  /** The sub-type of a house ({@code Rodinný}, {@code Chata}, …), or null. */
  static String subtype(Integer value, String jsonName) {
    return subName(value, jsonName);
  }

  /**
   * A web URL slug: lower case, no diacritics, runs of other characters as one hyphen; {@code +}
   * stays ("3+kk", "rodinny", "pamatka-jine", "6-a-vice").
   */
  static String slug(String name) {
    String s = Normalizer.normalize(TextNormalizer.normalize(name), Normalizer.Form.NFD);
    s = MARKS.matcher(s).replaceAll("").toLowerCase(Locale.ROOT);
    s = NOT_SLUG.matcher(s).replaceAll("-");
    int start = 0;
    int end = s.length();
    while (start < end && s.charAt(start) == '-') {
      start++;
    }
    while (end > start && s.charAt(end - 1) == '-') {
      end--;
    }
    return s.substring(start, end);
  }
}
