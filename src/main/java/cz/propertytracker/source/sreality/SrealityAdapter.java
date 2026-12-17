package cz.propertytracker.source.sreality;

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
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * sreality.cz (docs/PLAN.md §10.5): sale of flats and houses in Moravskoslezský kraj through the
 * site's JSON API, FULL mode only. <b>Disabled by default</b>: sreality's robots.txt and terms
 * forbid crawling, so the bean exists (the watchlist must recognise sreality URLs) but the {@code
 * HostPolicy} refuses every request unless the owner sets {@code SOURCES_SREALITY_ENABLED} or
 * {@code WATCHLIST_SREALITY_ENABLED}.
 *
 * <ul>
 *   <li><b>Search</b> {@code /api/v1/estates/search?category_main_cb={1|2}&category_type_cb=1
 *       &locality_region_id=12&limit=2500&offset=0&lang=cs}: one request per partition (MSK has
 *       about 2,000 flats and 1,500 houses; {@code offset + limit} must stay at most 10,000).
 *   <li><b>Guards</b>, because the API silently ignores parameters it does not know: the items
 *       fetched must equal {@code pagination.total}, every item must be in region 12 (and in the
 *       partition's category), and the total must be within ±20% of the previous complete run's. A
 *       failed guard sets {@code incompleteReason}, so the run never marks listings missing. Items
 *       outside the region or category are not emitted.
 *   <li><b>Detail</b> {@code /api/v1/estates/{hash_id}}: see {@link SrealityDetail}; the API's JSON
 *       404 is {@link DetailResult.NotFound} with {@code http_404}.
 * </ul>
 *
 * Every URL is fetched from {@code tracker.sources.sreality.base-url}; stored URLs are the public
 * {@code https://www.sreality.cz/detail/…} pages, which people open (machines cannot: they sit
 * behind the consent wall).
 */
@Component
public class SrealityAdapter implements SourceAdapter {

  public static final String CODE = "sreality";
  public static final String HOST = "www.sreality.cz";

  public static final Partition FLATS = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSES = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");

  /** Items per search request; the API honours values above 999. */
  static final int LIMIT = 2500;

  /** The API refuses {@code offset + limit} above this; the one request uses offset 0. */
  static final int MAX_WINDOW = 10_000;

  /** Largest accepted change of {@code pagination.total} against the previous complete run. */
  static final double MAX_TOTAL_CHANGE = 0.20;

  /** {@code /detail/prodej/{category}/…/{hash_id}} of a web URL. */
  private static final Pattern WEB_DETAIL =
      Pattern.compile(
          "/detail/prodej/([a-z-]+)/((?:[^/?#]+/){1,3})([1-9][0-9]{0,18})/?",
          Pattern.CASE_INSENSITIVE);

  private static final Map<Partition, Integer> MAIN_CATEGORY =
      Map.of(
          FLATS, SrealityCategories.MAIN_FLAT,
          HOUSES, SrealityCategories.MAIN_HOUSE);

  private static final Logger log = LoggerFactory.getLogger(SrealityAdapter.class);

  private final URI baseUrl;

  @Autowired
  public SrealityAdapter(TrackerProperties properties) {
    this(baseUrl(properties));
  }

  /** An adapter that fetches from {@code baseUrl} (tests: a fake session or WireMock). */
  public SrealityAdapter(URI baseUrl) {
    this.baseUrl = baseUrl == null ? URI.create(SrealityFields.PUBLIC_BASE) : baseUrl;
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

  @Override
  public List<Partition> partitions() {
    return List.of(FLATS, HOUSES);
  }

  @Override
  public Set<CrawlMode> modes() {
    return Set.of(CrawlMode.FULL);
  }

  // --- crawl ------------------------------------------------------------------------------------

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    Integer main = MAIN_CATEGORY.get(p);
    if (main == null || m != CrawlMode.FULL) {
      throw new IllegalArgumentException(
          "sreality crawls " + MAIN_CATEGORY.keySet() + " in FULL only");
    }
    if (ctx.maxPages() < 1) {
      return new CrawlResult(null, 0, 0, false, 0, "max-pages");
    }
    URI uri = searchUri(main);
    HttpResponse r;
    try {
      r = ctx.http().get(uri);
    } catch (FetchFailedException e) {
      return new CrawlResult(null, 0, 0, false, 0, "fetch-failed: " + uri);
    }
    if (r.status() != 200) {
      return new CrawlResult(null, 0, 0, false, 0, "unexpected-status " + r.status() + ": " + uri);
    }
    JsonNode root = SrealityJson.object(r.text());
    JsonNode results = root == null ? null : root.get("results");
    if (results == null || !results.isArray()) {
      return new CrawlResult(null, 0, 0, false, 1, "unparseable: " + uri);
    }
    JsonNode pagination = root.get("pagination");
    Integer total = SrealityFields.integer(pagination, "total");

    Set<String> scanned = new HashSet<>();
    int parseErrors = 0;
    int outsideRegion = 0;
    int otherCategory = 0;
    int emitted = 0;
    for (JsonNode item : results) {
      String id = SrealityFields.hashId(item);
      if (id == null) {
        parseErrors++;
        log.warn("sreality partition={} item without a valid hash_id skipped", p);
        continue;
      }
      if (!scanned.add(id)) {
        continue;
      }
      Integer region = SrealityFields.integer(item.get("locality"), "region_id");
      if (region == null || region != SrealityFields.REGION_ID_MSK) {
        outsideRegion++;
        continue;
      }
      Integer itemMain = SrealityFields.codeValue(item, "category_main_cb");
      Integer itemType = SrealityFields.codeValue(item, "category_type_cb");
      if (!main.equals(itemMain)
          || (itemType != null && itemType != SrealityCategories.TYPE_SALE)) {
        otherCategory++;
        continue;
      }
      try {
        sink.accept(SrealityFields.summary(item, p.type(), null, ctx::pseudonymize));
        emitted++;
      } catch (RuntimeException e) {
        parseErrors++;
        log.warn("sreality partition={} item {} skipped error=\"{}\"", p, id, e.getMessage());
      }
    }

    List<String> problems = new ArrayList<>();
    if (total == null) {
      problems.add("no-total");
    } else {
      if (total > LIMIT) {
        problems.add("total-exceeds-limit: " + total + " > " + LIMIT);
      }
      if (results.size() != total) {
        problems.add("count-mismatch: fetched " + results.size() + " of total " + total);
      }
      OptionalInt previous = ctx.previousSiteTotal(p);
      if (previous.isPresent()
          && previous.getAsInt() > 0
          && Math.abs(total - previous.getAsInt()) > MAX_TOTAL_CHANGE * previous.getAsInt()) {
        problems.add("total-jump: " + total + " vs previous " + previous.getAsInt() + " (±20%)");
      }
    }
    if (outsideRegion > 0) {
      problems.add(
          "region-mismatch: "
              + outsideRegion
              + " items outside locality_region_id "
              + SrealityFields.REGION_ID_MSK);
    }
    if (otherCategory > 0) {
      problems.add(
          "category-mismatch: "
              + otherCategory
              + " items not category_main_cb "
              + main
              + "/category_type_cb "
              + SrealityCategories.TYPE_SALE);
    }
    boolean reachedEnd = total != null && results.size() >= total;
    String incomplete = problems.isEmpty() ? null : String.join("; ", problems);
    log.info(
        "sreality partition={} siteTotal={} results={} scanned={} emitted={} parseErrors={}"
            + " reachedEnd={} reason=\"{}\"",
        p,
        total,
        results.size(),
        scanned.size(),
        emitted,
        parseErrors,
        reachedEnd,
        incomplete);
    return new CrawlResult(total, 1, scanned.size(), reachedEnd, parseErrors, incomplete);
  }

  private URI searchUri(int main) {
    return baseUrl.resolve(
        "/api/v1/estates/search?category_main_cb="
            + main
            + "&category_type_cb="
            + SrealityCategories.TYPE_SALE
            + "&locality_region_id="
            + SrealityFields.REGION_ID_MSK
            + "&limit="
            + LIMIT
            + "&offset=0&lang=cs");
  }

  // --- detail -----------------------------------------------------------------------------------

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    String id = ref.externalId();
    if (id == null || !SrealityFields.HASH_ID.matcher(id).matches()) {
      return new DetailResult.Error("not a sreality hash_id: " + id, null);
    }
    URI uri = baseUrl.resolve("/api/v1/estates/" + id);
    HttpResponse r = ctx.http().get(uri);
    return SrealityDetail.parse(r, ref, ctx::pseudonymize);
  }

  // --- recognize --------------------------------------------------------------------------------

  /**
   * {@code https://www.sreality.cz/detail/prodej/{byt|dum}/…/{hash_id}} (also {@code sreality.cz},
   * http, a trailing slash, a query or fragment) → the listing; the type hint comes from the
   * category segment ({@code byt} → FLAT, {@code dum} → HOUSE, others UNKNOWN). The canonical URL
   * is https on {@code www.sreality.cz}, without query, fragment or trailing slash, {@code %2B}
   * decoded to {@code +} ("3+kk"). Pure parsing: works while the source is disabled.
   */
  @Override
  public BuildingFeatures buildingFeatures(String payloadJson, String title, String description) {
    return SrealityFeatures.fromPayload(payloadJson, title, description);
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    if (url == null || url.getHost() == null) {
      return Optional.empty();
    }
    String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(Locale.ROOT);
    String host = url.getHost().toLowerCase(Locale.ROOT);
    if (!(scheme.equals("https") || scheme.equals("http"))
        || !(host.equals(HOST) || host.equals("sreality.cz"))) {
      return Optional.empty();
    }
    String path = url.getRawPath();
    if (path == null) {
      return Optional.empty();
    }
    Matcher m = WEB_DETAIL.matcher(path.replace("%2B", "+").replace("%2b", "+"));
    if (!m.matches()) {
      return Optional.empty();
    }
    String category = m.group(1).toLowerCase(Locale.ROOT);
    PropertyType hint =
        switch (category) {
          case "byt" -> PropertyType.FLAT;
          case "dum" -> PropertyType.HOUSE;
          default -> PropertyType.UNKNOWN;
        };
    String id = m.group(3);
    String canonical =
        SrealityFields.PUBLIC_BASE + "/detail/prodej/" + category + "/" + m.group(2) + id;
    return Optional.of(new UrlMatch(id, canonical, hint));
  }
}
