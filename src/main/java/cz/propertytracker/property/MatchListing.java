package cz.propertytracker.property;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/**
 * The values of one listing that the matcher compares, plus the matcher's stored state (property,
 * relist, input hash). Immutable; build it with {@link #builder(long)}.
 */
final class MatchListing {

  static final String ACTIVE = "ACTIVE";
  static final String MISSING = "MISSING";
  static final String REMOVED = "REMOVED";
  static final String SOLD_CONFIRMED = "SOLD_CONFIRMED";
  static final String NOT_SALE = "NOT_SALE";

  final long id;
  final String source;
  final String type;
  final String status;
  final String disposition;
  final BigDecimal usableArea;
  final BigDecimal landArea;
  final Integer floorNp;
  final String city;
  final Double lat;
  final Double lon;
  final boolean approximateLocation;
  final String agencyRef;
  final String agencyName;
  final Long priceCzk;
  final boolean priceOnRequest;
  final Instant firstSeenAt;
  final Instant removedAt;
  final Instant sourceCreatedAt;
  final String lastDetailStatus;

  /**
   * The first observation already said sold or gone (a RE/MAX card): it matches by reference only.
   */
  final boolean soldBeforeTracking;

  /**
   * Whether {@link #appearedAt()} is when the listing appeared: false for a listing first seen in
   * its source's first crawl without an earlier portal date (it was already on the market).
   */
  final boolean appearanceKnown;

  /** Stored matcher state: the current property, relist and input hash (null = none). */
  final Long propertyId;

  final Instant relistedAt;
  final Long relistedAsListingId;
  final String storedInputHash;

  /** Derived comparison keys. */
  final String refKey;

  final String agencyKey;
  final String cityKey;

  /**
   * The street named by the title ("ul. X"), the street of the locality text; either may be null.
   */
  final java.util.List<String> titleStreet;

  final java.util.List<String> localityStreet;

  /** The disposition for comparison: garsoniera, 1+kk and 1+0 are one. */
  final String dispKey;

  private MatchListing(Builder b) {
    this.id = b.id;
    this.source = Objects.requireNonNull(b.source, "source");
    this.type = Objects.requireNonNull(b.type, "type");
    this.status = Objects.requireNonNull(b.status, "status");
    this.disposition = b.disposition;
    this.usableArea = b.usableArea;
    this.landArea = b.landArea;
    this.floorNp = b.floorNp;
    this.city = b.city;
    this.lat = b.lat;
    this.lon = b.lon;
    this.approximateLocation = b.approximateLocation;
    this.agencyRef = b.agencyRef;
    this.agencyName = b.agencyName;
    this.priceCzk = b.priceCzk;
    this.priceOnRequest = b.priceOnRequest;
    this.firstSeenAt = Objects.requireNonNull(b.firstSeenAt, "firstSeenAt");
    this.removedAt = b.removedAt;
    this.sourceCreatedAt = b.sourceCreatedAt;
    this.lastDetailStatus = b.lastDetailStatus;
    this.soldBeforeTracking = b.soldBeforeTracking;
    this.appearanceKnown = b.appearanceKnown;
    this.propertyId = b.propertyId;
    this.relistedAt = b.relistedAt;
    this.relistedAsListingId = b.relistedAsListingId;
    this.storedInputHash = b.storedInputHash;
    this.refKey = AgencyKeys.refKey(agencyRef);
    this.agencyKey = AgencyKeys.agencyKey(agencyName);
    this.cityKey = AgencyKeys.cityKey(city);
    this.dispKey = AgencyKeys.dispositionKey(disposition);
    this.titleStreet = AgencyKeys.streetInTitle(b.title);
    this.localityStreet = AgencyKeys.streetInLocality(b.localityText, cityKey);
  }

  static Builder builder(long id) {
    return new Builder(id);
  }

  /** ACTIVE or MISSING: still on the market. */
  boolean active() {
    return ACTIVE.equals(status) || MISSING.equals(status);
  }

  /** REMOVED or SOLD_CONFIRMED with a removal date. */
  boolean gone() {
    return (REMOVED.equals(status) || SOLD_CONFIRMED.equals(status)) && removedAt != null;
  }

  /** A flat, house or plot that is a sale: only such listings are ever matched. */
  boolean matchable() {
    return ("FLAT".equals(type) || "HOUSE".equals(type) || "LAND".equals(type))
        && !NOT_SALE.equals(lastDetailStatus);
  }

  boolean hasLocation() {
    return lat != null && lon != null;
  }

  /** An exact location (not from an approximate source). */
  boolean preciseLocation() {
    return hasLocation() && !approximateLocation;
  }

  /**
   * When the listing appeared: the earlier of the first sighting and the portal's own listing date
   * (a listing we only started to crawl late may be older than its first sighting).
   */
  Instant appearedAt() {
    return sourceCreatedAt != null && sourceCreatedAt.isBefore(firstSeenAt)
        ? sourceCreatedAt
        : firstSeenAt;
  }

  /** The reference when it is long enough to be compared ({@code min-ref-length}), else null. */
  String significantRef(int minLength) {
    return refKey != null && refKey.length() >= minLength ? refKey : null;
  }

  /**
   * Hash of every value the matcher reads (and of the settings): a listing whose hash differs from
   * the one stored with its assignment is matched again.
   */
  String inputHash(String settingsFingerprint) {
    String s =
        String.join(
            "|",
            settingsFingerprint,
            source,
            type,
            status,
            str(disposition),
            plain(usableArea),
            plain(landArea),
            str(floorNp),
            str(city),
            str(lat),
            str(lon),
            String.valueOf(approximateLocation),
            str(agencyRef),
            str(agencyName),
            str(priceCzk),
            String.valueOf(priceOnRequest),
            str(firstSeenAt),
            str(removedAt),
            str(sourceCreatedAt),
            String.valueOf(NOT_SALE.equals(lastDetailStatus)),
            String.valueOf(soldBeforeTracking),
            str(titleStreet),
            str(localityStreet),
            String.valueOf(appearanceKnown));
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(d, 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String str(Object o) {
    return o == null ? "" : o.toString();
  }

  private static String plain(BigDecimal d) {
    return d == null ? "" : d.stripTrailingZeros().toPlainString();
  }

  @Override
  public String toString() {
    return "MatchListing[" + id + " " + source + " " + type + " " + status + "]";
  }

  /** Builder; source, type, status and firstSeenAt are required. */
  static final class Builder {
    private final long id;
    private String source;
    private String type;
    private String status = ACTIVE;
    private String disposition;
    private BigDecimal usableArea;
    private BigDecimal landArea;
    private Integer floorNp;
    private String city;
    private Double lat;
    private Double lon;
    private boolean approximateLocation;
    private String agencyRef;
    private String agencyName;
    private Long priceCzk;
    private boolean priceOnRequest;
    private Instant firstSeenAt;
    private Instant removedAt;
    private Instant sourceCreatedAt;
    private String lastDetailStatus;
    private boolean soldBeforeTracking;
    private String title;
    private String localityText;
    private boolean appearanceKnown = true;
    private Long propertyId;
    private Instant relistedAt;
    private Long relistedAsListingId;
    private String storedInputHash;

    private Builder(long id) {
      this.id = id;
    }

    Builder source(String v) {
      source = v;
      return this;
    }

    Builder type(String v) {
      type = v;
      return this;
    }

    Builder status(String v) {
      status = v;
      return this;
    }

    Builder disposition(String v) {
      disposition = v;
      return this;
    }

    Builder usableArea(BigDecimal v) {
      usableArea = v;
      return this;
    }

    Builder landArea(BigDecimal v) {
      landArea = v;
      return this;
    }

    Builder floorNp(Integer v) {
      floorNp = v;
      return this;
    }

    Builder city(String v) {
      city = v;
      return this;
    }

    Builder location(Double lat, Double lon) {
      this.lat = lat;
      this.lon = lon;
      return this;
    }

    Builder approximateLocation(boolean v) {
      approximateLocation = v;
      return this;
    }

    Builder agencyRef(String v) {
      agencyRef = v;
      return this;
    }

    Builder agencyName(String v) {
      agencyName = v;
      return this;
    }

    Builder price(Long czk, boolean onRequest) {
      priceCzk = czk;
      priceOnRequest = onRequest;
      return this;
    }

    Builder firstSeenAt(Instant v) {
      firstSeenAt = v;
      return this;
    }

    Builder removedAt(Instant v) {
      removedAt = v;
      return this;
    }

    Builder sourceCreatedAt(Instant v) {
      sourceCreatedAt = v;
      return this;
    }

    Builder lastDetailStatus(String v) {
      lastDetailStatus = v;
      return this;
    }

    Builder titleAndLocality(String title, String localityText) {
      this.title = title;
      this.localityText = localityText;
      return this;
    }

    Builder soldBeforeTracking(boolean v) {
      soldBeforeTracking = v;
      return this;
    }

    Builder appearanceKnown(boolean v) {
      appearanceKnown = v;
      return this;
    }

    Builder stored(Long propertyId, Instant relistedAt, Long relistedAs, String inputHash) {
      this.propertyId = propertyId;
      this.relistedAt = relistedAt;
      this.relistedAsListingId = relistedAs;
      this.storedInputHash = inputHash;
      return this;
    }

    MatchListing build() {
      return new MatchListing(this);
    }
  }
}
