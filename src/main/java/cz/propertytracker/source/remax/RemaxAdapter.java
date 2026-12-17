package cz.propertytracker.source.remax;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * www.remax-czech.cz (docs/PLAN.md §10.3): sale of flats and houses in Moravskoslezský kraj.
 *
 * <ul>
 *   <li><b>Lists</b> {@code /reality/byty|domy-a-vily/prodej/moravskoslezky-kraj/?stranka=N} (page
 *       1 without the parameter, as the site links it), 21 cards per page, active (newest first),
 *       then reserved, then sold. Paging stops on the last page: no "další" link, or the page shows
 *       the last position of the header total.
 *   <li><b>FULL</b> crawls the default lists, which include sold listings: their cards are emitted
 *       with state SOLD (lifecycle: SOLD_CONFIRMED, {@code remax_sold_badge}) and no price, so the
 *       last asking price stays. Cards do not show reservations.
 *   <li><b>RECONCILE</b> crawls the same lists with {@code ?reserved=1}, which <i>hides</i>
 *       reserved listings (the parameter names are inverted); after a COMPLETE run the lifecycle
 *       marks the ACTIVE listings it did not see as reserved (rule 9).
 *   <li>Items with equal sort keys swap places between requests, so one can be seen twice and
 *       another missed. Cards are deduplicated by ID, and a unique count that differs from the
 *       header total sets {@code incompleteReason}, so such a run is never COMPLETE (and never
 *       marks listings MISSING or reserved).
 *   <li><b>Details</b> {@code /reality/detail/<id>/<slug>}: a wrong slug 301-redirects to the
 *       canonical URL; 410 "Nemovitost nenalezena" (withdrawn or sold long ago) and 404 (unknown
 *       ID) are {@link DetailResult.NotFound}; the sold badge is {@link DetailResult.Sold}.
 * </ul>
 *
 * Every URL is fetched from {@code tracker.sources.remax.base-url}; stored URLs are always the
 * public {@code https://www.remax-czech.cz} ones.
 */
@Component
public class RemaxAdapter implements SourceAdapter {

  public static final String CODE = "remax";
  public static final String HOST = "www.remax-czech.cz";

  public static final Partition FLATS = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSES = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");
  public static final Partition LANDS = new Partition(OfferType.SALE, PropertyType.LAND, "MSK");

  private static final Map<Partition, String> LIST_PATHS =
      Map.of(
          FLATS, "/reality/byty/prodej/moravskoslezky-kraj/",
          HOUSES, "/reality/domy-a-vily/prodej/moravskoslezky-kraj/",
          LANDS, "/reality/pozemky/prodej/moravskoslezky-kraj/");

  /** Query parameter that hides reserved listings (RECONCILE). */
  static final String HIDE_RESERVED = "reserved";

  private static final String PAGE = "stranka";

  private static final Set<String> HOSTS = Set.of(HOST, "remax-czech.cz");

  private static final Logger log = LoggerFactory.getLogger(RemaxAdapter.class);

  private final URI baseUrl;

  @Autowired
  public RemaxAdapter(TrackerProperties properties) {
    this(baseUrl(properties));
  }

  /** An adapter that fetches from {@code baseUrl} (tests: a fake session or WireMock). */
  public RemaxAdapter(URI baseUrl) {
    this.baseUrl = baseUrl == null ? URI.create(RemaxFields.PUBLIC_BASE) : baseUrl;
  }

  private static URI baseUrl(TrackerProperties properties) {
    TrackerProperties.Source s =
        properties.sources() == null ? null : properties.sources().get(CODE);
    return s == null ? null : s.baseUrl();
  }

  @Override
  public String code() {
    return CODE;
  }

  @Override
  public Set<String> hosts() {
    return Set.of(HOST);
  }

  /** Flats, houses, then plots. The detail queue takes the partitions in turns. */
  @Override
  public List<Partition> partitions() {
    return List.of(FLATS, HOUSES, LANDS);
  }

  @Override
  public Set<CrawlMode> modes() {
    return Set.of(CrawlMode.FULL, CrawlMode.RECONCILE);
  }

  // --- crawl ------------------------------------------------------------------------------------

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    String listPath = LIST_PATHS.get(p);
    if (listPath == null || !modes().contains(m)) {
      throw new IllegalArgumentException(
          "remax crawls " + LIST_PATHS.keySet() + " in " + modes() + " only");
    }
    boolean hideReserved = m == CrawlMode.RECONCILE;
    Integer siteTotal = null;
    int pages = 0;
    int parseErrors = 0;
    int sold = 0;
    boolean reachedEnd = false;
    String incomplete = null;
    Set<String> scanned = new HashSet<>();

    for (int page = 1; ; page++) {
      if (pages >= ctx.maxPages()) {
        incomplete = "max-pages";
        break;
      }
      URI uri = pageUri(listPath, page, hideReserved);
      HttpResponse r;
      try {
        r = ctx.http().get(uri);
      } catch (FetchFailedException e) {
        incomplete = "fetch-failed: " + uri;
        break;
      }
      if (r.status() != 200) {
        incomplete = "unexpected-status " + r.status() + ": " + uri;
        break;
      }
      Integer landed = pageNumber(r.finalUri(), listPath, hideReserved);
      if (landed == null || landed > page) {
        incomplete = "unexpected-redirect: " + uri + " -> " + r.finalUri();
        break;
      }
      RemaxListPage lp = RemaxListPage.parse(r.text(), r.finalUri(), p.type(), p.region());
      pages++;
      parseErrors += lp.parseErrors();
      if (siteTotal == null) {
        siteTotal = lp.siteTotal();
        if (siteTotal == null) {
          parseErrors++;
          log.warn("remax partition={} mode={} no site total on {}", p, m, uri);
        }
      }
      int fresh = 0;
      for (RemaxListPage.Card card : lp.cards()) {
        if (scanned.add(card.id())) {
          fresh++;
          sold += card.sold() ? 1 : 0;
          sink.accept(card.summary());
        }
      }
      // FIX-B: a card whose ID parsed but whose body did not is scanned (a parse error is
      // already counted), so one bad card does not keep the partition PARTIAL for good
      for (String id : lp.unparsedIds()) {
        if (scanned.add(id)) {
          fresh++;
        }
      }
      if (landed < page) {
        // past the end: the site redirected to the (current) last page, which was parsed above
        log.info("remax partition={} mode={} page {} redirected to page {}", p, m, page, landed);
        reachedEnd = lp.isLast();
        if (!reachedEnd) {
          incomplete = "redirected: " + uri + " -> " + r.finalUri();
        }
        break;
      }
      if (lp.isLast()) {
        reachedEnd = true;
        break;
      }
      if (lp.cards().isEmpty()) {
        incomplete = "empty-page: " + uri;
        break;
      }
      if (fresh == 0) {
        // a "next" link but nothing new: never loop over the same cards
        incomplete = "no-new-cards: " + uri;
        break;
      }
    }

    if (incomplete == null && reachedEnd && siteTotal != null && scanned.size() != siteTotal) {
      incomplete = "unique-count: scanned " + scanned.size() + " of " + siteTotal;
    }
    log.info(
        "remax partition={} mode={} pages={} siteTotal={} scanned={} sold={} reachedEnd={}"
            + " parseErrors={} reason=\"{}\"",
        p,
        m,
        pages,
        siteTotal,
        scanned.size(),
        sold,
        reachedEnd,
        parseErrors,
        incomplete);
    return new CrawlResult(siteTotal, pages, scanned.size(), reachedEnd, parseErrors, incomplete);
  }

  /** Page 1 without {@code stranka} (as the site links it); RECONCILE adds {@code reserved=1}. */
  private URI pageUri(String listPath, int page, boolean hideReserved) {
    StringBuilder query = new StringBuilder();
    if (hideReserved) {
      query.append(HIDE_RESERVED).append("=1");
    }
    if (page > 1) {
      query.append(query.isEmpty() ? "" : "&").append(PAGE).append('=').append(page);
    }
    return baseUrl.resolve(query.isEmpty() ? listPath : listPath + "?" + query);
  }

  /**
   * The page number a list URI shows (1 without {@code stranka}); null if it is another path or
   * does not match the mode ({@code reserved=1} present exactly for RECONCILE).
   */
  static Integer pageNumber(URI uri, String listPath, boolean hideReserved) {
    if (uri == null || !listPath.equals(uri.getRawPath())) {
      return null;
    }
    Map<String, String> query = new HashMap<>();
    String raw = uri.getRawQuery();
    if (raw != null) {
      for (String pair : raw.split("&")) {
        int eq = pair.indexOf('=');
        if (eq > 0) {
          query.putIfAbsent(pair.substring(0, eq), pair.substring(eq + 1));
        }
      }
    }
    if (hideReserved != "1".equals(query.get(HIDE_RESERVED))) {
      return null;
    }
    String page = query.get(PAGE);
    if (page == null || page.isEmpty()) {
      return 1;
    }
    try {
      return Integer.valueOf(page);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  // --- detail -----------------------------------------------------------------------------------

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    String path = detailPath(ref);
    if (path == null) {
      return new DetailResult.Error("not a RE/MAX listing: " + ref.url(), null);
    }
    URI uri = baseUrl.resolve(path);
    HttpResponse r = ctx.http().get(uri);
    if (r.status() == 404) {
      // FIX-D: only RE/MAX's own not-found page is a removal; any other 404 (a proxy, a CDN, a
      // wrong path) could otherwise turn an active listing REMOVED
      return RemaxDetailPage.isNotFoundPage(r.text())
          ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
          : new DetailResult.Error("HTTP 404 without the RE/MAX not-found page: " + uri, 404);
    }
    if (r.status() == 410) {
      return new DetailResult.NotFound(410, RemovalEvidence.HTTP_410);
    }
    if (r.status() != 200) {
      return new DetailResult.Error("unexpected HTTP status for " + uri, r.status());
    }
    return RemaxDetailPage.parse(r.text(), r.finalUri(), ref);
  }

  /**
   * The slug {@code PiiRedactor.redactUrl} puts in place of a slug with a phone or e-mail; it is
   * not the listing's slug, so the detail is fetched without one (FIX-D).
   */
  static final String REDACTED_SLUG = "x";

  /**
   * The detail path to fetch: the ref's URL path, else {@code /reality/detail/<id>/} (also when the
   * stored slug is the redacted {@value #REDACTED_SLUG}; the site redirects a slug-less path to the
   * listing's own).
   */
  private String detailPath(ListingRef ref) {
    try {
      Optional<UrlMatch> match =
          ref.url() == null ? Optional.empty() : recognize(URI.create(ref.url()));
      if (match.isPresent() && match.get().externalId().equals(ref.externalId())) {
        String path = URI.create(match.get().canonicalUrl()).getRawPath();
        if (!path.endsWith("/" + REDACTED_SLUG)) {
          return path;
        }
      }
    } catch (IllegalArgumentException e) {
      // fall back to the ID
    }
    String id = ref.externalId() == null ? "" : ref.externalId().strip();
    return id.matches("\\d{1,12}") ? "/reality/detail/" + id + "/" : null;
  }

  // --- recognize --------------------------------------------------------------------------------

  /**
   * {@code https://www.remax-czech.cz/reality/detail/<id>[/<slug>]} → the listing; the type hint
   * comes from the slug ({@code prodej-bytu-…} → FLAT, {@code prodej-domu-…} → HOUSE, {@code
   * prodej-pozemku-…} → LAND). The canonical URL is https on {@code www.remax-czech.cz}, without
   * query or fragment: {@code /reality/detail/<id>/<slug>} (as the site links it, no trailing
   * slash), or {@code /reality/detail/<id>/} without a slug.
   */
  @Override
  public BuildingFeatures buildingFeatures(String payloadJson, String title, String description) {
    return RemaxFeatures.fromPayload(payloadJson, title, description);
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    if (url == null || url.getHost() == null) {
      return Optional.empty();
    }
    String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
    if (!(scheme.equals("https") || scheme.equals("http"))
        || !HOSTS.contains(url.getHost().toLowerCase(Locale.ROOT))) {
      return Optional.empty();
    }
    String path = url.getRawPath();
    if (path == null) {
      return Optional.empty();
    }
    Matcher m = RemaxFields.DETAIL_PATH.matcher(path);
    if (!m.matches()) {
      return Optional.empty();
    }
    String id = m.group(1);
    String slug = m.group(2) == null ? "" : m.group(2);
    // FIX-D: the slug never decides the offer ("…-moznost-pronajmu" is a sale); the page does
    String canonical = RemaxFields.PUBLIC_BASE + "/reality/detail/" + id + "/" + slug;
    return Optional.of(new UrlMatch(id, canonical, RemaxFields.typeFromSlug(slug)));
  }
}
