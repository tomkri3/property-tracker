package cz.propertytracker.watchlist;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.crawl.http.HttpResponse;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A stand-in for the sreality adapter (built by another package) with the same code and URL form:
 * {@code https://www.sreality.cz/detail/prodej/{byt|dum}/…/{hash_id}}. Its {@code fetchDetail}
 * really requests {@code <base-url>/api/v1/estates/{hash_id}} through the session, so a wrongly
 * allowed fetch would show up on WireMock (unless the host policy refuses it first).
 */
public class TestSrealityAdapter implements SourceAdapter {

  static final Pattern DETAIL = Pattern.compile("^/detail/[^/]+/([^/]+)/(?:[^/]+/)*(\\d+)/?$");

  private final URI baseUrl;
  private final List<ListingRef> detailCalls = Collections.synchronizedList(new ArrayList<>());

  public TestSrealityAdapter(TrackerProperties properties) {
    this.baseUrl = properties.source(code()).baseUrl();
  }

  /** The refs {@link #fetchDetail} was called with. */
  public List<ListingRef> detailCalls() {
    synchronized (detailCalls) {
      return List.copyOf(detailCalls);
    }
  }

  public void reset() {
    detailCalls.clear();
  }

  @Override
  public String code() {
    return "sreality";
  }

  @Override
  public Set<String> hosts() {
    return Set.of("www.sreality.cz");
  }

  @Override
  public List<Partition> partitions() {
    return List.of(
        new Partition(OfferType.SALE, PropertyType.FLAT, "MSK"),
        new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK"));
  }

  @Override
  public Set<CrawlMode> modes() {
    return Set.of(CrawlMode.FULL);
  }

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    throw new UnsupportedOperationException("test adapter: no crawl");
  }

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    detailCalls.add(ref);
    HttpResponse r = ctx.http().get(baseUrl.resolve("/api/v1/estates/" + ref.externalId()));
    if (r.status() == 404) {
      return new DetailResult.NotFound(404, RemovalEvidence.HTTP_404);
    }
    return new DetailResult.Error("test adapter parses nothing", r.status());
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    if (url == null || url.getHost() == null || url.getRawPath() == null) {
      return Optional.empty();
    }
    String host = url.getHost().toLowerCase(Locale.ROOT);
    if (!host.equals("www.sreality.cz") && !host.equals("sreality.cz")) {
      return Optional.empty();
    }
    Matcher m = DETAIL.matcher(url.getRawPath());
    if (!m.matches()) {
      return Optional.empty();
    }
    PropertyType hint =
        switch (m.group(1)) {
          case "byt" -> PropertyType.FLAT;
          case "dum" -> PropertyType.HOUSE;
          default -> PropertyType.UNKNOWN;
        };
    return Optional.of(
        new UrlMatch(m.group(2), "https://www.sreality.cz" + url.getRawPath(), hint));
  }
}
