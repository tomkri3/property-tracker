package cz.propertytracker.source;

/**
 * Values of {@code listing.removal_evidence} and of the {@code evidence} in {@link DetailResult}.
 */
public final class RemovalEvidence {

  /** idnes detail page "Nabídka již není aktivní" (HTTP 200). */
  public static final String IDNES_INACTIVE_PAGE = "idnes_inactive_page";

  /** Detail returned 404 (bezrealitky, idnes purged, sreality, RE/MAX bogus ID). */
  public static final String HTTP_404 = "http_404";

  /** Detail returned 410 Gone (RE/MAX, bazos). */
  public static final String HTTP_410 = "http_410";

  /** bazos detail 301-redirects to a category page ({@code /inzeraty/<slug>/}). */
  public static final String BAZOS_REDIRECT_GONE = "bazos_redirect_gone";

  /** RE/MAX "Prodáno" badge on the card or detail page. */
  public static final String REMAX_SOLD_BADGE = "remax_sold_badge";

  /**
   * bezrealitky detail still answers 200 but the advert has {@code active=false} or is archived.
   */
  public static final String BEZREALITKY_INACTIVE = "bezrealitky_inactive";

  /** Removed at or after the source's own expiry ({@code expires_at}); not a probable sale. */
  public static final String EXPIRED = "expired";

  /** Not seen in 2 COMPLETE FULL runs and every detail check failed. */
  public static final String ABSENT_2_RUNS = "absent_2_runs";

  private RemovalEvidence() {}
}
