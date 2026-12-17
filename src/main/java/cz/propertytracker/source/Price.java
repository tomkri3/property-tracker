package cz.propertytracker.source;

/**
 * An observed asking price. A {@code null} Price (in {@link ListingSummary#price()}) means "not
 * observed" and never overwrites a stored price.
 *
 * <p>Invariant: {@code onRequest == (czk == null)}. A text price such as "Dohodou", "V textu" or
 * "Cena na vyžádání" is {@link #onRequest(String)} with the text as {@code note}.
 *
 * @param czk whole Czech crowns, {@code >= 0}; null exactly when {@code onRequest}
 * @param onRequest the source shows no number
 * @param note optional short source text about the price (e.g. "Dohodou", "+ provize"); may be null
 */
public record Price(Long czk, boolean onRequest, String note) {

  public Price {
    if (onRequest != (czk == null)) {
      throw new IllegalArgumentException(
          "onRequest must be true exactly when czk is null; use a null Price for 'not observed'");
    }
    if (czk != null && czk < 0) {
      throw new IllegalArgumentException("czk must be >= 0, got " + czk);
    }
    if (note != null && note.isBlank()) {
      note = null;
    }
  }

  /** A numeric price. */
  public static Price of(long czk) {
    return new Price(czk, false, null);
  }

  /** No number shown; {@code note} is the source text, e.g. "Cena na vyžádání" (may be null). */
  public static Price onRequest(String note) {
    return new Price(null, true, note);
  }
}
