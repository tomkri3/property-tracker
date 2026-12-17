package cz.propertytracker.source.idnes;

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
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.SaleOffer;
import java.net.URI;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * reality.idnes.cz (docs/PLAN.md §10.1): sale of flats, houses and building plots in
 * Moravskoslezský kraj, FULL mode only.
 *
 * <ul>
 *   <li><b>Lists</b> {@code /s/prodej/byty|domy/moravskoslezsky-kraj/?page=N} (building plots:
 *       {@code /s/prodej/pozemky/stavebni-pozemek/moravskoslezsky-kraj/}, the site's own
 *       building-plot category, so no other kind is listed) (page 0 without the parameter), 24
 *       cards per page plus a "Tip regionu" card at position 0 that repeats a regular listing.
 *       Paging stops when {@code a.paging__item.next} is missing. A page past the end answers 302
 *       to the last page: the landing page is parsed and paging stops there.
 *   <li><b>Tip cards</b> are not emitted while paging; at the end of the crawl, those whose listing
 *       never showed up as a regular card are emitted, so none is lost and none is sent twice.
 *   <li><b>Details</b> {@code /detail/…/<id>/}: inline {@code dataLayer} "viewDetail" object plus
 *       the parameter table; "Nabídka již není aktivní" (HTTP 200) is {@link
 *       DetailResult.Inactive}, 404 is {@link DetailResult.NotFound}; a wrong slug 301-redirects to
 *       the canonical URL.
 * </ul>
 *
 * Every URL is fetched from {@code tracker.sources.idnes.base-url}; stored URLs are always the
 * public {@code https://reality.idnes.cz} ones.
 */
@Component
public class IdnesAdapter implements SourceAdapter {

  public static final String CODE = "idnes";
  public static final String HOST = "reality.idnes.cz";

  public static final Partition FLATS = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSES = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");
  public static final Partition LANDS = new Partition(OfferType.SALE, PropertyType.LAND, "MSK");

  private static final Map<Partition, String> LIST_PATHS =
      Map.of(
          FLATS, "/s/prodej/byty/moravskoslezsky-kraj/",
          HOUSES, "/s/prodej/domy/moravskoslezsky-kraj/",
          LANDS, "/s/prodej/pozemky/stavebni-pozemek/moravskoslezsky-kraj/");

  private static final Pattern PAGE_PARAM = Pattern.compile("(?:^|&)page=(\\d+)(?:&|$)");

  private static final Logger log = LoggerFactory.getLogger(IdnesAdapter.class);

  private final URI baseUrl;

  @Autowired
  public IdnesAdapter(TrackerProperties properties) {
    this(baseUrl(properties));
  }

  /** An adapter that fetches from {@code baseUrl} (tests: a fake session or WireMock). */
  public IdnesAdapter(URI baseUrl) {
    this.baseUrl = baseUrl == null ? URI.create(IdnesFields.PUBLIC_BASE) : baseUrl;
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

  /**
   * Flats, houses, then building plots. The detail queue takes the partitions in turns, whatever
   * this order.
   */
  @Override
  public List<Partition> partitions() {
    return List.of(FLATS, HOUSES, LANDS);
  }

  @Override
  public Set<CrawlMode> modes() {
    return Set.of(CrawlMode.FULL);
  }

  // --- crawl ------------------------------------------------------------------------------------

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    String listPath = LIST_PATHS.get(p);
    if (listPath == null || m != CrawlMode.FULL) {
      throw new IllegalArgumentException("idnes crawls " + LIST_PATHS.keySet() + " in FULL only");
    }
    Integer siteTotal = null;
    int pages = 0;
    int parseErrors = 0;
    boolean reachedEnd = false;
    String incomplete = null;
    Set<String> scanned = new HashSet<>();
    Set<String> regular = new HashSet<>();
    Map<String, ListingSummary> tips = new LinkedHashMap<>();
    int tipCards = 0;

    for (int page = 0; ; page++) {
      if (pages >= ctx.maxPages()) {
        incomplete = "max-pages";
        break;
      }
      URI uri = pageUri(listPath, page);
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
      Integer landed = pageNumber(r.finalUri(), listPath);
      boolean redirected = landed == null || landed != page;
      if (redirected && (landed == null || landed > page)) {
        incomplete = "unexpected-redirect: " + uri + " -> " + r.finalUri();
        break;
      }
      IdnesListPage lp = IdnesListPage.parse(r.text(), r.finalUri(), p.type(), ctx::pseudonymize);
      pages++;
      parseErrors += lp.parseErrors();
      if (siteTotal == null) {
        siteTotal = lp.siteTotal();
        if (siteTotal == null) {
          parseErrors++;
          log.warn("idnes partition={} no site total on {}", p, uri);
        }
      }
      for (IdnesListPage.Card card : lp.cards()) {
        scanned.add(card.id());
        if (card.tip()) {
          tipCards++;
          tips.putIfAbsent(card.id(), card.summary());
        } else if (regular.add(card.id())) {
          sink.accept(card.summary());
        }
      }
      if (redirected) {
        // past the end: idnes redirected to the (current) last page, which was parsed above
        log.info("idnes partition={} page {} redirected to page {}", p, page, landed);
        reachedEnd = !lp.hasNext();
        if (!reachedEnd) {
          incomplete = "redirected: " + uri + " -> " + r.finalUri();
        }
        break;
      }
      if (!lp.hasNext()) {
        reachedEnd = true;
        break;
      }
      if (lp.cards().isEmpty()) {
        incomplete = "empty-page: " + uri;
        break;
      }
    }

    int tipOnly = 0;
    for (Map.Entry<String, ListingSummary> tip : tips.entrySet()) {
      if (!regular.contains(tip.getKey())) {
        sink.accept(tip.getValue());
        tipOnly++;
      }
    }
    log.info(
        "idnes partition={} pages={} siteTotal={} scanned={} regular={} tipCards={} tipOnly={}"
            + " reachedEnd={} parseErrors={} reason=\"{}\"",
        p,
        pages,
        siteTotal,
        scanned.size(),
        regular.size(),
        tipCards,
        tipOnly,
        reachedEnd,
        parseErrors,
        incomplete);
    return new CrawlResult(siteTotal, pages, scanned.size(), reachedEnd, parseErrors, incomplete);
  }

  private URI pageUri(String listPath, int page) {
    return baseUrl.resolve(page == 0 ? listPath : listPath + "?page=" + page);
  }

  /** The page number a list URI shows (0 without {@code page}); null if it is another path. */
  static Integer pageNumber(URI uri, String listPath) {
    if (uri == null || !listPath.equals(uri.getRawPath())) {
      return null;
    }
    String query = uri.getRawQuery();
    if (query == null || query.isEmpty()) {
      return 0;
    }
    Matcher m = PAGE_PARAM.matcher(query);
    return m.find() ? Integer.valueOf(m.group(1)) : 0;
  }

  // --- detail -----------------------------------------------------------------------------------

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    String path = detailPath(ref);
    if (path == null) {
      return new DetailResult.Error("not an idnes listing: " + ref.url(), null);
    }
    URI uri = baseUrl.resolve(path);
    HttpResponse r = ctx.http().get(uri);
    if (r.status() == 404) {
      // FIX-B: only idnes's own error page proves the listing is gone, not any 404
      return IdnesDetailPage.isNotFoundPage(r.text())
          ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
          : new DetailResult.Error("HTTP 404 without the site's error page for " + uri, 404);
    }
    if (r.status() == 410) {
      return new DetailResult.NotFound(410, RemovalEvidence.HTTP_410);
    }
    if (r.status() != 200) {
      return new DetailResult.Error("unexpected HTTP status for " + uri, r.status());
    }
    return IdnesDetailPage.parse(r.text(), r.finalUri(), ref, ctx::pseudonymize);
  }

  /** The detail path to fetch: the ref's URL path, else a slug-less path the site redirects. */
  private String detailPath(ListingRef ref) {
    try {
      Optional<UrlMatch> match =
          ref.url() == null ? Optional.empty() : recognize(URI.create(ref.url()));
      if (match.isPresent() && match.get().externalId().equals(ref.externalId())) {
        return URI.create(match.get().canonicalUrl()).getRawPath();
      }
    } catch (IllegalArgumentException e) {
      // fall back to the ID
    }
    String id = ref.externalId() == null ? "" : ref.externalId().toLowerCase(Locale.ROOT);
    if (!IdnesFields.ID.matcher(id).matches()) {
      return null;
    }
    String type =
        switch (ref.type()) {
          case HOUSE -> "dum";
          case LAND -> "pozemek";
          default -> "byt";
        };
    return "/detail/prodej/" + type + "/x/" + id + "/";
  }

  // --- recognize --------------------------------------------------------------------------------

  /**
   * {@code https://reality.idnes.cz/detail/…/<24 hex>/} → the listing; the type hint comes from the
   * path ({@code byt} → FLAT, {@code dum} → HOUSE, {@code pozemek} → LAND). The canonical URL is
   * https, without query or fragment, with a trailing slash.
   */
  @Override
  public BuildingFeatures buildingFeatures(String payloadJson, String title, String description) {
    return IdnesFeatures.fromPayload(payloadJson, title, description);
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    if (url == null || url.getHost() == null) {
      return Optional.empty();
    }
    String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
    if (!(scheme.equals("https") || scheme.equals("http"))
        || !url.getHost().toLowerCase(Locale.ROOT).equals(HOST)) {
      return Optional.empty();
    }
    String path = url.getRawPath();
    if (path == null) {
      return Optional.empty();
    }
    Matcher m = IdnesFields.DETAIL_PATH.matcher(path);
    if (!m.matches()) {
      return Optional.empty();
    }
    String id = m.group(2).toLowerCase(Locale.ROOT);
    List<String> segments = List.of(m.group(1).split("/"));
    if (SaleOffer.isRentalOffer(segments.getFirst())) {
      // FIX-B: sales only ("/detail/pronajem/…"); FIX-D: the offer segment only, not a locality
      return Optional.empty();
    }
    PropertyType hint =
        segments.contains("byt")
            ? PropertyType.FLAT
            : segments.contains("dum")
                ? PropertyType.HOUSE
                : segments.contains("pozemek") ? PropertyType.LAND : PropertyType.UNKNOWN;
    String canonical = IdnesFields.PUBLIC_BASE + "/detail/" + m.group(1) + id + "/";
    return Optional.of(new UrlMatch(id, canonical, hint));
  }
}
