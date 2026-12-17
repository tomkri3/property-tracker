package cz.propertytracker.crawl.testing;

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
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A scriptable {@link SourceAdapter} for runner, lifecycle and API tests. Partitions SALE/FLAT/MSK
 * and SALE/HOUSE/MSK; host {@code localhost}. Set {@link #crawl} and {@link #detail} per test and
 * call {@link #reset()} before each.
 */
public class FakeAdapter implements SourceAdapter {

  public static final Partition FLAT = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  public static final Partition HOUSE = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");

  /** What {@link #crawl} does. */
  @FunctionalInterface
  public interface Crawl {
    CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink);
  }

  /** What {@link #fetchDetail} does. */
  @FunctionalInterface
  public interface Detail {
    DetailResult fetch(ListingRef ref, CrawlContext ctx);
  }

  private final String code;
  private final Set<CrawlMode> modes;
  private volatile Crawl crawl;
  private volatile Detail detail;
  private final List<ListingRef> detailCalls = Collections.synchronizedList(new ArrayList<>());
  private final List<CrawlContext> contexts = Collections.synchronizedList(new ArrayList<>());

  public FakeAdapter(String code, Set<CrawlMode> modes) {
    this.code = code;
    this.modes = Set.copyOf(modes);
    reset();
  }

  /** Back to "complete, empty partitions" and "every detail is an Error". */
  public final void reset() {
    crawl = (p, m, ctx, sink) -> new CrawlResult(0, 1, 0, true, 0, null);
    detail = (ref, ctx) -> new DetailResult.Error("fake: no detail scripted", null);
    detailCalls.clear();
    contexts.clear();
  }

  public void onCrawl(Crawl crawl) {
    this.crawl = crawl;
  }

  public void onDetail(Detail detail) {
    this.detail = detail;
  }

  /** The refs {@link #fetchDetail} was called with, in order. */
  public List<ListingRef> detailCalls() {
    synchronized (detailCalls) {
      return List.copyOf(detailCalls);
    }
  }

  /** The contexts {@link #crawl} was called with, in order. */
  public List<CrawlContext> contexts() {
    synchronized (contexts) {
      return List.copyOf(contexts);
    }
  }

  @Override
  public String code() {
    return code;
  }

  @Override
  public Set<String> hosts() {
    return Set.of("localhost");
  }

  @Override
  public List<Partition> partitions() {
    return List.of(FLAT, HOUSE);
  }

  @Override
  public Set<CrawlMode> modes() {
    return modes;
  }

  @Override
  public CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink) {
    contexts.add(ctx);
    return crawl.crawl(p, m, ctx, sink);
  }

  @Override
  public DetailResult fetchDetail(ListingRef ref, CrawlContext ctx) {
    detailCalls.add(ref);
    return detail.fetch(ref, ctx);
  }

  @Override
  public Optional<UrlMatch> recognize(URI url) {
    return Optional.empty();
  }
}
