package cz.propertytracker.source.bazos;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.FetchOptions;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.geo.PostcodeRegistry;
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
import cz.propertytracker.source.UpsertOutcome;
import cz.propertytracker.source.UrlMatch;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import java.net.URI;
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
 * reality.bazos.cz (docs/PLAN.md §10.4): sale of flats, houses and plots, filtered to
 * Moravskoslezský kraj by PSČ ({@link PostcodeRegistry}); FULL and NEWEST modes.
 *
 * <ul>
 *   <li><b>Lists</b> {@code /prodam/byt|dum|pozemek/} and {@code /prodam/byt|dum|pozemek/<offset>/}
 *       (offsets 40, 80, …; 40 cards per page). Only these plain category paths: robots.txt
 *       disallows the search and filter parameters, so the lists cover <b>the whole country</b> and
 *       {@code siteTotal} is the national total of the header. Order: the active TOP (paid) ads
 *       first, about 5–8 pages, then everything else newest first. Paging stops on a page with 0
 *       cards, a 404 (past the end), or when the next offset reaches the header total.
 *   <li><b>FULL</b> pages through everything; {@code itemsScanned} counts every distinct card
 *       nationally, so the completeness check compares it with the national total. Only MSK cards
 *       go to the sink.
 *   <li><b>NEWEST</b> pages through the TOP block (pages whose cards all carry a TOP badge), then
 *       on until a page outside it where the sink answered UNCHANGED or DUPLICATE_IN_RUN for every
 *       MSK card (a page without MSK cards counts as known), plus one more page. It then reports
 *       {@code reachedEnd = false} with the reason "newest-stop: …": a NEWEST run is never
 *       COMPLETE, and only COMPLETE FULL runs mark listings MISSING (the runner checks the mode as
 *       well). {@code tracker.sources.bazos.newest-max-pages} caps it.
 *   <li><b>Details</b> {@code /inzerat/<id>/<slug>.php}, fetched without following redirects: 200
 *       (or a 404 that still renders the ad, i.e. a wrong slug) → {@link DetailResult.Active} with
 *       the canonical URL; 410 → {@link DetailResult.NotFound} {@code http_410}; a 301 to {@code
 *       /inzeraty/…} (a category page) → {@link DetailResult.NotFound} {@code bazos_redirect_gone};
 *       a 404 without the ad → {@code http_404}.
 * </ul>
 *
 * Every URL is fetched from {@code tracker.sources.bazos.base-url}; stored URLs are always the
 * public {@code https://reality.bazos.cz} ones.
 */
@Component
public class BazosAdapter implements SourceAdapter {

  public static final String CODE = "bazos";
  public static final String HOST = "reality.bazos.cz";

  public static final Partition FLATS = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSES = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");
  public static final Partition LANDS = new Partition(OfferType.SALE, PropertyType.LAND, "MSK");

  /** Cards per list page; offsets step by this. */
  static final int PAGE_SIZE = 40;

  /** Most cards with an unreadable location (percent of the scanned) in a complete crawl. */
  static final double MAX_UNREADABLE_PCT = 1.0;

  /** Default of {@code tracker.sources.bazos.newest-max-pages}. */
  static final int DEFAULT_NEWEST_MAX_PAGES = 25;

  private static final Map<Partition, String> LIST_PATHS =
      Map.of(FLATS, "/prodam/byt/", HOUSES, "/prodam/dum/", LANDS, "/prodam/pozemek/");

  private static final Logger log = LoggerFactory.getLogger(BazosAdapter.class);

  private final URI baseUrl;
  private final PostcodeRegistry registry;
  private final int newestMaxPages;

  @Autowired
  public BazosAdapter(
      TrackerProperties properties, PostcodeRegistry registry, BazosProperties settings) {
    this(baseUrl(properties), registry, settings.newestMaxPages());
  }

  /** An adapter that fetches from {@code baseUrl} (tests: a fake session or WireMock). */
  public BazosAdapter(URI baseUrl) {
    this(baseUrl, PostcodeRegistry.shared(), DEFAULT_NEWEST_MAX_PAGES);
  }

  public BazosAdapter(URI baseUrl, PostcodeRegistry registry, int newestMaxPages) {
    this.baseUrl = baseUrl == null ? URI.create(BazosFields.PUBLIC_BASE) : baseUrl;
    this.registry = registry;
    this.newestMaxPages = newestMaxPages;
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
    return Set.of(CrawlMode.FULL, CrawlMode.NEWEST);
  }

  // --- crawl ------------------------------------------------------------------------------------

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    String listPath = LIST_PATHS.get(p);
    if (listPath == null || !modes().contains(m)) {
      throw new IllegalArgumentException(
          "bazos crawls " + LIST_PATHS.keySet() + " in FULL or NEWEST only");
    }
    boolean newest = m == CrawlMode.NEWEST;
    Integer siteTotal = null;
    int pages = 0;
    int parseErrors = 0;
    boolean reachedEnd = false;
    String incomplete = null;
    Set<String> scanned = new HashSet<>();
    Set<String> emitted = new HashSet<>();
    int mskCards = 0;
    int unreadable = 0;
    int topPages = 0;
    boolean stopAfterNext = false;

    for (int offset = 0; ; offset += PAGE_SIZE) {
      if (pages >= ctx.maxPages()) {
        incomplete = "max-pages";
        break;
      }
      if (newest && pages >= newestMaxPages) {
        incomplete = "newest-max-pages";
        break;
      }
      URI uri = pageUri(listPath, offset);
      HttpResponse r;
      try {
        r = ctx.http().get(uri);
      } catch (FetchFailedException e) {
        incomplete = "fetch-failed: " + uri;
        break;
      }
      if (r.status() != 200 && r.status() != 404) {
        incomplete = "unexpected-status " + r.status() + ": " + uri;
        break;
      }
      if (!uri.getRawPath().equals(r.finalUri().getRawPath())) {
        incomplete = "unexpected-redirect: " + uri + " -> " + r.finalUri();
        break;
      }
      BazosListPage lp =
          BazosListPage.parse(r.text(), r.finalUri(), p.type(), registry, ctx::pseudonymize);
      pages++;
      parseErrors += lp.parseErrors();
      // FIX-B: a location that cannot be read is not "outside MSK" but a parse error
      unreadable += lp.unreadablePlaces();
      parseErrors += lp.unreadablePlaces();
      if (siteTotal == null && r.status() == 200) {
        siteTotal = lp.siteTotal();
        if (siteTotal == null) {
          parseErrors++;
          log.warn("bazos partition={} no site total on {}", p, uri);
        }
      }
      if (r.status() == 200
          && lp.rangeStart() != null
          && lp.rangeStart() != offset + 1
          && !lp.cards().isEmpty()) {
        incomplete =
            "unexpected-page: " + uri + " shows from " + lp.rangeStart() + ", not " + (offset + 1);
        break;
      }

      boolean allKnown = true;
      for (BazosListPage.Card card : lp.cards()) {
        scanned.add(card.id());
        if (!card.msk()) {
          continue;
        }
        mskCards++;
        UpsertOutcome outcome =
            emitted.add(card.id()) ? sink.accept(card.summary()) : UpsertOutcome.DUPLICATE_IN_RUN;
        allKnown &= outcome == UpsertOutcome.UNCHANGED || outcome == UpsertOutcome.DUPLICATE_IN_RUN;
      }

      if (r.status() == 404 || lp.cards().isEmpty()) {
        // past the end: bazos answers 404 with 0 cards
        reachedEnd = true;
        break;
      }
      Integer total = lp.siteTotal() != null ? lp.siteTotal() : siteTotal;
      if (total != null && offset + PAGE_SIZE >= total) {
        reachedEnd = true;
        break;
      }
      if (newest) {
        boolean topPage = lp.cards().stream().allMatch(BazosListPage.Card::top);
        if (topPage) {
          topPages++;
        }
        if (stopAfterNext) {
          incomplete = "newest-stop: offset " + (offset - PAGE_SIZE) + " was known";
          break;
        }
        if (!topPage && allKnown) {
          stopAfterNext = true;
        }
      }
    }
    if (newest && reachedEnd) {
      // a NEWEST run is never COMPLETE, even when it happened to reach the end
      reachedEnd = false;
      incomplete = "newest: reached the end of the list";
    }
    if (incomplete == null && tooManyUnreadable(unreadable, scanned.size())) {
      incomplete = "unreadable-locations: " + unreadable + " of " + scanned.size() + " cards";
    }

    log.info(
        "bazos partition={} mode={} pages={} topPages={} siteTotal={} scanned={} msk={} emitted={}"
            + " unreadableLocations={} reachedEnd={} parseErrors={} reason=\"{}\"",
        p,
        m,
        pages,
        topPages,
        siteTotal,
        scanned.size(),
        mskCards,
        emitted.size(),
        unreadable,
        reachedEnd,
        parseErrors,
        incomplete);
    return new CrawlResult(siteTotal, pages, scanned.size(), reachedEnd, parseErrors, incomplete);
  }

  /**
   * FIX-B: more than {@value #MAX_UNREADABLE_PCT}% of the scanned cards without a readable PSČ or
   * okres makes the crawl incomplete. The lists are national and filtered to MSK by location, so a
   * markup change that hides the location would otherwise look like a COMPLETE run with no MSK ads.
   */
  static boolean tooManyUnreadable(int unreadable, int scanned) {
    return unreadable > 0 && unreadable * 100.0 > MAX_UNREADABLE_PCT * scanned;
  }

  private URI pageUri(String listPath, int offset) {
    return baseUrl.resolve(offset == 0 ? listPath : listPath + offset + "/");
  }

  // --- detail -----------------------------------------------------------------------------------

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    String path = detailPath(ref);
    if (path == null) {
      return new DetailResult.Error("not a bazos ad: " + ref.url(), null);
    }
    URI uri = baseUrl.resolve(path);
    HttpResponse r = ctx.http().get(uri, FetchOptions.NO_REDIRECTS);
    // at most one redirect to the same ad (a moved slug); a category page means it is gone
    for (int hop = 0; isRedirect(r.status()); hop++) {
      String location = r.header("Location").orElse(null);
      if (location == null) {
        return new DetailResult.Error("redirect without Location from " + uri, r.status());
      }
      URI target = uri.resolve(location.strip());
      String targetPath = target.getRawPath() == null ? "" : target.getRawPath();
      if (targetPath.startsWith("/inzeraty/")) {
        return new DetailResult.NotFound(r.status(), RemovalEvidence.BAZOS_REDIRECT_GONE);
      }
      if (hop > 0 || !ref.externalId().equals(BazosFields.idFromPath(targetPath))) {
        return new DetailResult.Error("unexpected redirect to " + target, r.status());
      }
      uri = baseUrl.resolve(targetPath);
      r = ctx.http().get(uri, FetchOptions.NO_REDIRECTS);
    }
    return switch (r.status()) {
      case 200, 404 -> BazosDetailPage.parse(r, ref, registry, ctx::pseudonymize);
      case 410 -> new DetailResult.NotFound(410, RemovalEvidence.HTTP_410);
      default -> new DetailResult.Error("unexpected HTTP status for " + uri, r.status());
    };
  }

  private static boolean isRedirect(int status) {
    return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
  }

  /** The detail path to fetch: the ref's URL path, else {@code /inzerat/<id>/}. */
  private String detailPath(ListingRef ref) {
    try {
      Optional<UrlMatch> match =
          ref.url() == null ? Optional.empty() : recognize(URI.create(ref.url()));
      if (match.isPresent() && match.get().externalId().equals(ref.externalId())) {
        // the stored URL ends in x.php; any slug is served as the ad
        return URI.create(ref.url()).getRawPath();
      }
    } catch (IllegalArgumentException e) {
      // fall back to the ID
    }
    String id = ref.externalId();
    if (id == null || !id.matches("[0-9]{1,12}")) {
      return null;
    }
    return "/inzerat/" + id + "/";
  }

  // --- recognize --------------------------------------------------------------------------------

  /**
   * {@code https://reality.bazos.cz/inzerat/<id>/<slug>.php} → the ad. The canonical URL is https,
   * without query or fragment; the type hint is FLAT, HOUSE or LAND only when the slug makes it
   * obvious ("prodej-bytu-…", "rodinny-dum-…", "stavebni-pozemek-…"), else UNKNOWN.
   */
  @Override
  public BuildingFeatures buildingFeatures(String payloadJson, String title, String description) {
    // bazos has no structured parameters: the title and the description are all there is
    return BuildingFeatureExtractor.fromText(title, description);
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
    Matcher m = BazosFields.DETAIL_PATH.matcher(path);
    if (!m.matches()) {
      return Optional.empty();
    }
    String slug = m.group(2) == null || m.group(2).isEmpty() ? null : m.group(2);
    // FIX-D: the slug is the seller's free text ("pronajem-bytu-…" on a sale,
    // "…-vhodny-k-pronajmu"),
    // so it never decides the offer; the detail page does (SaleOffer)
    return Optional.of(
        new UrlMatch(m.group(1), BazosFields.publicUrl(path), BazosFields.typeFromSlug(slug)));
  }
}
