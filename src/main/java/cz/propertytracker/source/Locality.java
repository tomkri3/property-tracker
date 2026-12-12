package cz.propertytracker.source;

/**
 * Where a listing is. Every component may be null (unknown).
 *
 * @param text the source's address text as shown (street, part, municipality), no personal data
 * @param city municipality name, e.g. "Ostrava"
 * @param district okres in Česká pošta spelling, e.g. "Ostrava-město", "Frýdek-Místek"
 * @param region region code, {@code "MSK"} for Moravskoslezský kraj
 * @param postcode PSČ as 5 digits without a space, e.g. {@code "70030"}
 */
public record Locality(String text, String city, String district, String region, String postcode) {

  public Locality {
    text = blankToNull(text);
    city = blankToNull(city);
    district = blankToNull(district);
    region = blankToNull(region);
    postcode = blankToNull(postcode);
    if (postcode != null && !postcode.matches("\\d{5}")) {
      throw new IllegalArgumentException("postcode must be 5 digits, got: " + postcode);
    }
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
