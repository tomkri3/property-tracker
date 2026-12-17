package cz.propertytracker.source;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * What a detail page adds to a summary.
 *
 * @param fields the summary fields as read on the detail page (same externalId as the ref); null
 *     components mean "not on the page" and never overwrite stored values
 * @param floorNp flats: floor as NP, ground floor = 1 (idnes "2. patro (3. NP)" gives 3)
 * @param floorsTotal above-ground floors of the building, {@code > 0}
 * @param undergroundFloors floors below ground, {@code >= 0}
 * @param descriptionText the listing description as plain text; redacted centrally before storage
 * @param payloadJson a JSON object with selected, sanitised source fields for later re-parsing (no
 *     personal data), at most {@link #MAX_PAYLOAD_BYTES} bytes in UTF-8; may be null
 * @param canonicalUrl the canonical listing URL if the page names one (e.g. after a slug redirect)
 * @param features heating, insulation, reconstruction, condition and energy class (FEAT); null =
 *     not read (never overwrites stored values)
 */
public record ListingDetail(
    ListingSummary fields,
    Integer floorNp,
    Integer floorsTotal,
    Integer undergroundFloors,
    String descriptionText,
    String payloadJson,
    String canonicalUrl,
    BuildingFeatures features) {

  /** Upper bound of {@link #payloadJson()} in UTF-8 bytes (64 KiB). */
  public static final int MAX_PAYLOAD_BYTES = 64 * 1024;

  public ListingDetail {
    Objects.requireNonNull(fields, "fields");
    if (floorsTotal != null && floorsTotal <= 0) {
      throw new IllegalArgumentException("floorsTotal must be > 0, got " + floorsTotal);
    }
    if (undergroundFloors != null && undergroundFloors < 0) {
      throw new IllegalArgumentException(
          "undergroundFloors must be >= 0, got " + undergroundFloors);
    }
    if (descriptionText != null && descriptionText.isBlank()) {
      descriptionText = null;
    }
    if (payloadJson != null && payloadJson.isBlank()) {
      payloadJson = null;
    }
    if (payloadJson != null
        && payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
      throw new IllegalArgumentException("payloadJson exceeds " + MAX_PAYLOAD_BYTES + " bytes");
    }
    if (canonicalUrl != null && canonicalUrl.isBlank()) {
      canonicalUrl = null;
    }
    if (features != null && features.isEmpty()) {
      features = null;
    }
  }

  /** A detail without building features (none read). */
  public ListingDetail(
      ListingSummary fields,
      Integer floorNp,
      Integer floorsTotal,
      Integer undergroundFloors,
      String descriptionText,
      String payloadJson,
      String canonicalUrl) {
    this(
        fields,
        floorNp,
        floorsTotal,
        undergroundFloors,
        descriptionText,
        payloadJson,
        canonicalUrl,
        null);
  }

  /** This detail with {@code features} instead of its own. */
  public ListingDetail withFeatures(BuildingFeatures features) {
    return new ListingDetail(
        fields,
        floorNp,
        floorsTotal,
        undergroundFloors,
        descriptionText,
        payloadJson,
        canonicalUrl,
        features);
  }
}
