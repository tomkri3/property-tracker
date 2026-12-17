package cz.propertytracker.crawl;

import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.listing.ListingLifecycleService.ReprocessCounts;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Reprocesses stored details without HTTP (FEAT): for every listing with a {@code listing_detail}
 * row, the building features are read again from the stored payload, title and description by its
 * adapter ({@link SourceAdapter#buildingFeatures}, else the text alone) and the top floor is
 * recomputed from the stored floors and description. Disabled sources are reprocessed too: no
 * request is made.
 */
@Service
public class DetailReprocessor {

  /** The {@code source} value that means every adapter. */
  public static final String ALL = "all";

  private final SourceRegistry sources;
  private final ListingLifecycleService lifecycle;

  public DetailReprocessor(SourceRegistry sources, ListingLifecycleService lifecycle) {
    this.sources = sources;
    this.lifecycle = lifecycle;
  }

  /**
   * The totals and the counts per source.
   *
   * @param source what was asked: a source code or {@code all}
   */
  public record Report(
      String source,
      int listings,
      int changed,
      int featuresChanged,
      int topFloorChanged,
      int errors,
      List<ReprocessCounts> sources) {}

  /**
   * Reprocesses one source, or every adapter for {@code all}.
   *
   * @throws IllegalArgumentException for an unknown source code
   */
  public Report reprocess(String source) {
    String code = source == null ? "" : source.strip().toLowerCase(Locale.ROOT);
    List<SourceAdapter> adapters =
        ALL.equals(code)
            ? sources.all()
            : List.of(
                sources
                    .find(code)
                    .orElseThrow(() ->
                        new IllegalArgumentException(
                            "unknown source: " + source + " (a source code or " + ALL + ")")));
    List<ReprocessCounts> counts =
        adapters.stream()
            .map(adapter -> lifecycle.reprocessDetails(adapter.code(), reader(adapter)))
            .toList();
    return new Report(
        code,
        counts.stream().mapToInt(ReprocessCounts::listings).sum(),
        counts.stream().mapToInt(ReprocessCounts::changed).sum(),
        counts.stream().mapToInt(ReprocessCounts::featuresChanged).sum(),
        counts.stream().mapToInt(ReprocessCounts::topFloorChanged).sum(),
        counts.stream().mapToInt(ReprocessCounts::errors).sum(),
        counts);
  }

  /** The adapter's own reading of a stored detail, else the text alone. */
  static ListingLifecycleService.FeatureReader reader(SourceAdapter adapter) {
    return (payload, title, description) -> {
      BuildingFeatures f = adapter.buildingFeatures(payload, title, description);
      return f != null ? f : BuildingFeatureExtractor.fromText(title, description);
    };
  }
}
