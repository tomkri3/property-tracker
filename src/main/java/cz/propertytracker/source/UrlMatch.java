package cz.propertytracker.source;

import java.util.Objects;

/**
 * A URL recognised by {@link SourceAdapter#recognize}.
 *
 * @param externalId the listing's external ID
 * @param canonicalUrl the URL to store and fetch (normalised: https, no query or fragment unless
 *     the source needs them)
 * @param typeHint FLAT or HOUSE if the URL tells, else UNKNOWN
 */
public record UrlMatch(String externalId, String canonicalUrl, PropertyType typeHint) {

  public UrlMatch {
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(canonicalUrl, "canonicalUrl");
    typeHint = typeHint == null ? PropertyType.UNKNOWN : typeHint;
  }
}
