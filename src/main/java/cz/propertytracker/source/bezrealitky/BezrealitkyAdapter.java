package cz.propertytracker.source.bezrealitky;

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
import cz.propertytracker.source.common.SaleOffer;
import java.net.URI;
import java.util.HashSet;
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
 * www.bezrealitky.cz (docs/PLAN.md §10.2): sale of flats and houses in Moravskoslezský kraj, FULL
 * mode only. Owners list their own property there, so every listing is {@code PRIVATE}.
 *
 * <ul>
 *   <li><b>Lists</b> {@code /vypis/nabidka-prodej/byt|dum/moravskoslezsky-kraj} (page 1 without a
 *       parameter, as the site links it; then {@code ?page=N}), 15 adverts per page, read from the
 *       {@code __NEXT_DATA__} Apollo cache ({@link BezrealitkyListPage}). The robots-disallowed
 *       GraphQL API is never used. Paging stops at ceil(totalCount / 15) of the latest page. A page
 *       past the end answers 307 to the last page: the landing page is parsed and paging stops.
 *   <li><b>Import types</b> {@code OHNEMAKLER} and {@code INVESTUJ_DO_POLE} are scanned (they are
 *       in the total) but never emitted. Almost every plot of the land list is an {@code
 *       INVESTUJ_DO_POLE} import (field investment offers), so few plots are stored. The list cards
 *       carry no plot kind ({@code landType} is UNDEFINED there); a detail page has it.
 *   <li><b>Details</b> {@code /nemovitosti-byty-domy/<id>-<slug>}; a bare ID answers 308 to the
 *       slug URL. A removed (or unknown) advert answers 404 with the Next.js {@code /_error} page:
 *       {@link DetailResult.NotFound}.
 * </ul>
 *
 * Every URL is fetched from {@code tracker.sources.bezrealitky.base-url}; stored URLs are always
 * the public {@code https://www.bezrealitky.cz} ones.
 */
@Component
public class BezrealitkyAdapter implements SourceAdapter {

  public static final String CODE = "bezrealitky";
  public static final String HOST = "www.bezrealitky.cz";

  public static final Partition FLATS = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSES = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");
  public static final Partition LANDS = new Partition(OfferType.SALE, PropertyType.LAND, "MSK");

  /** Adverts per list page (the query's {@code limit}); used when a page does not say. */
  static final int PAGE_SIZE = 15;

  private static final Map<Partition, String> LIST_PATHS =
      Map.of(
          FLATS, "/vypis/nabidka-prodej/byt/moravskoslezsky-kraj",
          HOUSES, "/vypis/nabidka-prodej/dum/moravskoslezsky-kraj",
          LANDS, "/vypis/nabidka-prodej/pozemek/moravskoslezsky-kraj");

  /** The estate type each partition's list query must ask for. */
  private static final Map<Partition, String> ESTATE_TYPES =
      Map.of(FLATS, "BYT", HOUSES, "DUM", LANDS, "POZEMEK");

  /** The list query's {@code offerType} of a sale. */
  static final String SALE_OFFER = "PRODEJ";

  /** The list query's {@code regionId} per partition region (docs/PLAN.md §10.2). */
  private static final Map<String, String> REGION_IDS = Map.of("MSK", "497");

  private static final Pattern PAGE_PARAM = Pattern.compile("(?:^|&)page=(\\d+)(?:&|$)");

  /** Hosts whose detail URLs {@link #recognize} accepts. */
  private static final Set<String> RECOGNIZED_HOSTS = Set.of(HOST, "bezrealitky.cz");

  private static final Logger log = LoggerFactory.getLogger(BezrealitkyAdapter.class);

  private final URI baseUrl;

  @Autowired
  public BezrealitkyAdapter(TrackerProperties properties) {
    this(baseUrl(properties));
  }

  /** An adapter that fetches from {@code baseUrl} (tests: a fake session or WireMock). */
  public BezrealitkyAdapter(URI baseUrl) {
    this.baseUrl = baseUrl == null ? URI.create(BezrealitkyFields.PUBLIC_BASE) : baseUrl;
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
   * Flats, houses, then plots. The detail queue takes the partitions in turns, whatever this order.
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
      throw new IllegalArgumentException(
          "bezrealitky crawls " + LIST_PATHS.keySet() + " in FULL only");
    }
    Integer siteTotal = null;
    int pages = 0;
    int parseErrors = 0;
    boolean reachedEnd = false;
    String incomplete = null;
    Set<String> scanned = new HashSet<>();
    Set<String> sent = new HashSet<>();
    int excluded = 0;

    for (int page = 1; ; page++) {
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
      BezrealitkyListPage lp;
      try {
        lp = BezrealitkyListPage.parse(r.text(), p.type(), p.region());
      } catch (RuntimeException e) {
        parseErrors++;
        incomplete = "unparseable-page: " + uri;
        log.warn("bezrealitky partition={} page {} not parsed: {}", p, uri, e.getMessage());
        break;
      }
      if (!expectedList(lp, p)) {
        parseErrors++;
        incomplete =
            "unexpected-list "
                + lp.estateTypes()
                + " "
                + lp.offerTypes()
                + " region "
                + lp.regionId()
                + ": "
                + uri;
        break;
      }
      pages++;
      parseErrors += lp.parseErrors();
      if (lp.totalCount() == null) {
        parseErrors++;
        incomplete = "no-total: " + uri;
        log.warn("bezrealitky partition={} no totalCount on {}", p, uri);
        break;
      }
      if (siteTotal == null) {
        siteTotal = lp.totalCount();
      }
      for (BezrealitkyListPage.Card card : lp.cards()) {
        scanned.add(card.id());
        if (card.excluded()) {
          excluded++;
        } else if (sent.add(card.id())) {
          sink.accept(card.summary());
        }
      }
      int lastPage = lastPage(lp.totalCount(), lp.limit());
      if (redirected) {
        // past the end: the site redirected to the (current) last page, which was parsed above
        log.info("bezrealitky partition={} page {} redirected to page {}", p, page, landed);
        reachedEnd = landed >= lastPage;
        if (!reachedEnd) {
          incomplete = "redirected: " + uri + " -> " + r.finalUri();
        }
        break;
      }
      if (page >= lastPage) {
        reachedEnd = true;
        break;
      }
      if (lp.cards().isEmpty()) {
        incomplete = "empty-page: " + uri;
        break;
      }
    }

    log.info(
        "bezrealitky partition={} pages={} siteTotal={} scanned={} sent={} excluded={}"
            + " reachedEnd={} parseErrors={} reason=\"{}\"",
        p,
        pages,
        siteTotal,
        scanned.size(),
        sent.size(),
        excluded,
        reachedEnd,
        parseErrors,
        incomplete);
    return new CrawlResult(siteTotal, pages, scanned.size(), reachedEnd, parseErrors, incomplete);
  }

  /**
   * True if the list query is the partition's: its estate type, a sale ({@code PRODEJ}) and its
   * region (FIX-B: the offer and the region were not checked). A missing argument is not held
   * against the page.
   */
  static boolean expectedList(BezrealitkyListPage lp, Partition p) {
    if (!lp.estateTypes().isEmpty() && !lp.estateTypes().contains(ESTATE_TYPES.get(p))) {
      return false;
    }
    if (!lp.offerTypes().isEmpty() && !lp.offerTypes().equals(List.of(SALE_OFFER))) {
      return false;
    }
    return lp.regionId() == null || lp.regionId().equals(REGION_IDS.get(p.region()));
  }

  /** ceil(total / page size); 0 for an empty list. */
  static int lastPage(int totalCount, Integer limit) {
    int size = limit == null || limit <= 0 ? PAGE_SIZE : limit;
    return (Math.max(totalCount, 0) + size - 1) / size;
  }

  private URI pageUri(String listPath, int page) {
    return baseUrl.resolve(page == 1 ? listPath : listPath + "?page=" + page);
  }

  /** The page number a list URI shows (1 without {@code page}); null if it is another path. */
  static Integer pageNumber(URI uri, String listPath) {
    if (uri == null || !listPath.equals(uri.getRawPath())) {
      return null;
    }
    String query = uri.getRawQuery();
    if (query == null || query.isEmpty()) {
      return 1;
    }
    Matcher m = PAGE_PARAM.matcher(query);
    return m.find() ? Integer.valueOf(m.group(1)) : 1;
  }

  // --- detail -----------------------------------------------------------------------------------

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    String path = detailPath(ref);
    if (path == null) {
      return new DetailResult.Error("not a bezrealitky listing: " + ref.url(), null);
    }
    URI uri = baseUrl.resolve(path);
    HttpResponse r = ctx.http().get(uri);
    if (r.status() == 404) {
      // a removed or unknown advert: the Next.js error page "Inzerát nenalezen"
      return BezrealitkyDetailPage.isErrorPage(r.text())
          ? new DetailResult.NotFound(404, RemovalEvidence.HTTP_404)
          : new DetailResult.Error("HTTP 404 without the site's error page for " + uri, 404);
    }
    if (r.status() == 410) {
      return new DetailResult.NotFound(410, RemovalEvidence.HTTP_410);
    }
    if (r.status() != 200) {
      return new DetailResult.Error("unexpected HTTP status for " + uri, r.status());
    }
    return BezrealitkyDetailPage.parse(r.text(), ref);
  }

  /** The detail path to fetch: the ref's URL path, else the bare-ID path the site redirects. */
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
    String id = ref.externalId();
    if (id == null || !BezrealitkyFields.ID.matcher(id).matches()) {
      return null;
    }
    return BezrealitkyFields.DETAIL_PREFIX + id;
  }

  // --- recognize --------------------------------------------------------------------------------

  /**
   * {@code https://www.bezrealitky.cz/nemovitosti-byty-domy/<id>-<slug>} or the bare {@code <id>} →
   * the advert. The type hint is the estate word after the offer in the slug ({@code
   * nabidka-prodej-bytu-…} → FLAT, {@code …-domu-…} → HOUSE, {@code …-pozemku-…} → LAND), else
   * UNKNOWN. The canonical URL is https on www, without query, fragment or trailing slash.
   */
  @Override
  public BuildingFeatures buildingFeatures(String payloadJson, String title, String description) {
    return BezrealitkyFeatures.fromPayload(payloadJson, title, description);
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    if (url == null || url.getHost() == null) {
      return Optional.empty();
    }
    String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
    if (!(scheme.equals("https") || scheme.equals("http"))
        || !RECOGNIZED_HOSTS.contains(url.getHost().toLowerCase(Locale.ROOT))) {
      return Optional.empty();
    }
    String path = url.getRawPath();
    if (path == null) {
      return Optional.empty();
    }
    Matcher m = BezrealitkyFields.DETAIL_PATH.matcher(path);
    if (!m.matches()) {
      return Optional.empty();
    }
    String id = m.group(1);
    String slug = m.group(2) == null ? null : m.group(2).toLowerCase(Locale.ROOT);
    if (SaleOffer.slugNamesRentalOffer(slug)) {
      // FIX-B: sales only ("…-nabidka-pronajem-bytu-…"); FIX-D: the leading offer words only
      return Optional.empty();
    }
    String uri = slug == null || slug.isEmpty() ? id : id + "-" + slug;
    return Optional.of(
        new UrlMatch(
            id,
            BezrealitkyFields.PUBLIC_BASE + BezrealitkyFields.DETAIL_PREFIX + uri,
            typeHint(slug)));
  }

  /**
   * The estate word after the offer word of a slug: "bytu"/"byt" → FLAT, "domu"/"dum" → HOUSE,
   * "pozemku"/"pozemek" → LAND.
   */
  static PropertyType typeHint(String slug) {
    if (slug == null) {
      return PropertyType.UNKNOWN;
    }
    List<String> words = List.of(slug.split("-"));
    for (int i = 0; i + 1 < words.size(); i++) {
      String word = words.get(i);
      if (word.equals("prodej") || word.equals("pronajem") || word.equals("podnajem")) {
        return switch (words.get(i + 1)) {
          case "byt", "bytu" -> PropertyType.FLAT;
          case "dum", "domu" -> PropertyType.HOUSE;
          case "pozemek", "pozemku" -> PropertyType.LAND;
          default -> PropertyType.UNKNOWN;
        };
      }
    }
    return PropertyType.UNKNOWN;
  }
}
