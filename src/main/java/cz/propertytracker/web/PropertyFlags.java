package cz.propertytracker.web;

import java.util.List;
import java.util.Map;

/**
 * Red flags and the renovation state of one property ({@code v_property_flags}, R__65), found in
 * the titles and descriptions of its listings.
 *
 * @param flags flag names in a fixed order: SHARE, DEMOLITION, AUCTION, LIFELONG_TENANCY, EASEMENT,
 *     RENTAL
 * @param renovation {@code NEEDS}, {@code DONE} or null
 */
public record PropertyFlags(long propertyId, List<String> flags, String renovation) {

  private static final Map<String, String> LABELS =
      Map.of(
          "SHARE", "share sale",
          "DEMOLITION", "demolition",
          "AUCTION", "auction / insolvency",
          "LIFELONG_TENANCY", "lifelong tenancy",
          "EASEMENT", "easement",
          "RENTAL", "rental");

  public PropertyFlags {
    flags = List.copyOf(flags);
  }

  public boolean flagged() {
    return !flags.isEmpty();
  }

  /** The red badges' texts, in the order of {@link #flags}. */
  public List<String> flagLabels() {
    return flags.stream().map(f -> LABELS.getOrDefault(f, f.toLowerCase())).toList();
  }

  /** The neutral renovation badge text, or null. */
  public String renovationLabel() {
    return switch (renovation == null ? "" : renovation) {
      case "NEEDS" -> "needs renovation";
      case "DONE" -> "renovated";
      default -> null;
    };
  }
}
