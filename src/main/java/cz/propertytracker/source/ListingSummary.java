package cz.propertytracker.source;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What an adapter knows about one listing, from a list card or a detail page. Adapters build it
 * with {@link #builder(String, String, PropertyType)}.
 *
 * <p>{@code null} in any optional component means "unknown / not observed" and never overwrites a
 * stored value. Adapters never put personal data here: no person names, phones or e-mails.
 *
 * @param externalId the source's stable listing ID (idnes 24-hex, RE/MAX numeric, bazos numeric,
 *     bezrealitky numeric, sreality hash_id); required
 * @param url absolute URL of the listing for people; required
 * @param type FLAT, HOUSE or UNKNOWN; required
 * @param subtype source sub-type text, e.g. "Rodinný dům", "Chata nebo chalupa"
 * @param title listing title as shown
 * @param disposition canonical: {@code N+kk}, {@code N+M}, {@code atyp} or {@code garsoniera}
 * @param usableAreaM2 usable floor area in m², {@code > 0}
 * @param landAreaM2 land area in m², {@code > 0}
 * @param locality address parts; region {@code "MSK"}, district = Česká pošta okres name
 * @param location WGS84 point
 * @param price asking price; {@code null} = not observed (see {@link Price})
 * @param state ACTIVE, RESERVED or SOLD as the source shows it; never null (defaults to ACTIVE)
 * @param agencyName agency (legal entity) name; only if it looks like a company, never a person
 * @param agencyRef normalised agency reference ("číslo zakázky"): trimmed, upper case, leading
 *     {@code IDNES-} or {@code ID } stripped, leading zeros kept
 * @param sellerKind AGENCY, PRIVATE or UNKNOWN; null = not observed
 * @param sellerGroupHash {@code CrawlContext.pseudonymize(...)} of a seller grouping ID (bazos
 *     phone_id); never the raw ID
 * @param sourceCreatedAt when the source says the listing was created
 * @param expiresAt when the source says the listing expires (bazos {@code unavailable_after})
 */
public record ListingSummary(
    String externalId,
    String url,
    PropertyType type,
    String subtype,
    String title,
    String disposition,
    BigDecimal usableAreaM2,
    BigDecimal landAreaM2,
    Locality locality,
    GeoPoint location,
    Price price,
    ListingState state,
    String agencyName,
    String agencyRef,
    SellerKind sellerKind,
    String sellerGroupHash,
    Instant sourceCreatedAt,
    Instant expiresAt) {

  /** Canonical disposition forms. The same rule is a CHECK constraint on {@code listing}. */
  public static final Pattern DISPOSITION_PATTERN =
      Pattern.compile("[1-9][0-9]?\\+(kk|[1-9][0-9]?)|atyp|garsoniera");

  public ListingSummary {
    externalId = requireText(externalId, "externalId");
    url = requireText(url, "url");
    Objects.requireNonNull(type, "type");
    subtype = blankToNull(subtype);
    title = blankToNull(title);
    disposition = blankToNull(disposition);
    if (disposition != null && !DISPOSITION_PATTERN.matcher(disposition).matches()) {
      throw new IllegalArgumentException("non-canonical disposition: " + disposition);
    }
    requirePositive(usableAreaM2, "usableAreaM2");
    requirePositive(landAreaM2, "landAreaM2");
    state = state == null ? ListingState.ACTIVE : state;
    agencyName = blankToNull(agencyName);
    agencyRef = blankToNull(agencyRef);
    sellerGroupHash = blankToNull(sellerGroupHash);
  }

  /** Starts a summary; {@code state} defaults to ACTIVE, every other component to null. */
  public static Builder builder(String externalId, String url, PropertyType type) {
    return new Builder(externalId, url, type);
  }

  /** A builder pre-filled with this summary's values. */
  public Builder toBuilder() {
    return new Builder(externalId, url, type)
        .subtype(subtype)
        .title(title)
        .disposition(disposition)
        .usableAreaM2(usableAreaM2)
        .landAreaM2(landAreaM2)
        .locality(locality)
        .location(location)
        .price(price)
        .state(state)
        .agencyName(agencyName)
        .agencyRef(agencyRef)
        .sellerKind(sellerKind)
        .sellerGroupHash(sellerGroupHash)
        .sourceCreatedAt(sourceCreatedAt)
        .expiresAt(expiresAt);
  }

  private static String requireText(String s, String name) {
    if (s == null || s.isBlank()) {
      throw new IllegalArgumentException(name + " is required");
    }
    return s.strip();
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  private static void requirePositive(BigDecimal value, String name) {
    if (value != null && value.signum() <= 0) {
      throw new IllegalArgumentException(name + " must be > 0, got " + value);
    }
  }

  /** Fluent builder for {@link ListingSummary}. Not thread-safe. */
  public static final class Builder {
    private final String externalId;
    private final String url;
    private final PropertyType type;
    private String subtype;
    private String title;
    private String disposition;
    private BigDecimal usableAreaM2;
    private BigDecimal landAreaM2;
    private Locality locality;
    private GeoPoint location;
    private Price price;
    private ListingState state = ListingState.ACTIVE;
    private String agencyName;
    private String agencyRef;
    private SellerKind sellerKind;
    private String sellerGroupHash;
    private Instant sourceCreatedAt;
    private Instant expiresAt;

    private Builder(String externalId, String url, PropertyType type) {
      this.externalId = externalId;
      this.url = url;
      this.type = type;
    }

    public Builder subtype(String subtype) {
      this.subtype = subtype;
      return this;
    }

    public Builder title(String title) {
      this.title = title;
      return this;
    }

    public Builder disposition(String disposition) {
      this.disposition = disposition;
      return this;
    }

    public Builder usableAreaM2(BigDecimal usableAreaM2) {
      this.usableAreaM2 = usableAreaM2;
      return this;
    }

    public Builder landAreaM2(BigDecimal landAreaM2) {
      this.landAreaM2 = landAreaM2;
      return this;
    }

    public Builder locality(Locality locality) {
      this.locality = locality;
      return this;
    }

    public Builder location(GeoPoint location) {
      this.location = location;
      return this;
    }

    public Builder price(Price price) {
      this.price = price;
      return this;
    }

    public Builder state(ListingState state) {
      this.state = state;
      return this;
    }

    public Builder agencyName(String agencyName) {
      this.agencyName = agencyName;
      return this;
    }

    public Builder agencyRef(String agencyRef) {
      this.agencyRef = agencyRef;
      return this;
    }

    public Builder sellerKind(SellerKind sellerKind) {
      this.sellerKind = sellerKind;
      return this;
    }

    public Builder sellerGroupHash(String sellerGroupHash) {
      this.sellerGroupHash = sellerGroupHash;
      return this;
    }

    public Builder sourceCreatedAt(Instant sourceCreatedAt) {
      this.sourceCreatedAt = sourceCreatedAt;
      return this;
    }

    public Builder expiresAt(Instant expiresAt) {
      this.expiresAt = expiresAt;
      return this;
    }

    /**
     * Validates and builds.
     *
     * @throws IllegalArgumentException if a value breaks a canonical form (adapters count this as a
     *     parse error)
     */
    public ListingSummary build() {
      return new ListingSummary(
          externalId,
          url,
          type,
          subtype,
          title,
          disposition,
          usableAreaM2,
          landAreaM2,
          locality,
          location,
          price,
          state,
          agencyName,
          agencyRef,
          sellerKind,
          sellerGroupHash,
          sourceCreatedAt,
          expiresAt);
    }
  }
}
