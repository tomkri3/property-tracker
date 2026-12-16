package cz.propertytracker.web;

import cz.propertytracker.crawl.SourceRegistry;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.watchlist.WatchedListing;
import cz.propertytracker.watchlist.WatchedListing.PricePoint;
import cz.propertytracker.watchlist.WatchlistService;
import cz.propertytracker.watchlist.WatchlistService.AlreadyWatchedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The properties list ({@code /}, htmx filtering and paging) and the property page ({@code
 * /property/{id}}) with watch / unwatch.
 */
@Controller
public class PropertyController {

  /** {@code watchlist.added_via} of the web UI. */
  public static final String VIA_WEB = "web";

  /**
   * One observed price for the history table.
   *
   * @param label the listing ("idnes #12")
   */
  public record HistoryRow(Instant observedAt, String label, Long priceCzk, boolean onRequest) {}

  private final PropertyQueries queries;
  private final BargainQueries bargains;
  private final PropertyFlagQueries flagQueries;
  private final WatchlistService watchlist;
  private final SourceRegistry registry;
  private final Format fmt;

  public PropertyController(
      PropertyQueries queries,
      BargainQueries bargains,
      PropertyFlagQueries flagQueries,
      WatchlistService watchlist,
      SourceRegistry registry,
      Format fmt) {
    this.queries = queries;
    this.bargains = bargains;
    this.flagQueries = flagQueries;
    this.watchlist = watchlist;
    this.registry = registry;
    this.fmt = fmt;
  }

  @GetMapping("/")
  public String properties(
      @RequestParam MultiValueMap<String, String> params,
      HttpServletRequest request,
      HttpServletResponse response,
      Model model) {
    PropertyFilter filter = PropertyFilter.parse(params);
    if (!PropertyFilter.hasMaxPrice(params)) {
      filter = filter.withMaxPrice(queries.interestMaxPrice(filter.type()));
    }
    model.addAttribute("filter", filter);
    ResultPage<PropertyRow> page = queries.search(filter);
    model.addAttribute("page", page);
    model.addAttribute(
        "bargains",
        bargains.byProperty(page.rows().stream().map(PropertyRow::propertyId).toList()));
    model.addAttribute(
        "flags",
        flagQueries.byProperty(page.rows().stream().map(PropertyRow::propertyId).toList()));
    response.setHeader("Vary", "HX-Request");
    if (Htmx.partial(request)) {
      return "properties :: results";
    }
    model.addAttribute("dispositionOptions", queries.dispositions());
    model.addAttribute(
        "sourceOptions", registry.all().stream().map(SourceAdapter::code).sorted().toList());
    model.addAttribute("heatingOptions", PropertyFilter.HEATING);
    model.addAttribute("energyOptions", PropertyFilter.ENERGY_CLASSES);
    return "properties";
  }

  @GetMapping("/property/{id}")
  public String property(
      @PathVariable long id, Model model, jakarta.servlet.http.HttpServletResponse response) {
    Optional<PropertyRow> found = queries.find(id);
    List<PropertyListing> listings = queries.listings(id);
    if (found.isEmpty()) {
      if (listings.isEmpty()) {
        // a deleted id: the matching was rebuilt and the listing moved to another property
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "property-missing";
      }
      // a property that is not in v_property (every listing of it is no sale): still a page
      model.addAttribute("listings", listings);
      return "property-untracked";
    }
    PropertyRow property = found.get();
    Map<Long, List<PricePoint>> history =
        queries.priceHistory(listings.stream().map(PropertyListing::listingId).toList());

    List<PriceChart.Input> inputs = new ArrayList<>();
    List<HistoryRow> rows = new ArrayList<>();
    for (PropertyListing l : listings) {
      String label = label(l);
      List<PricePoint> points = history.getOrDefault(l.listingId(), List.of());
      inputs.add(new PriceChart.Input(label, points, l.chartEnd()));
      points.forEach(
          p -> rows.add(new HistoryRow(p.observedAt(), label, p.priceCzk(), p.priceOnRequest())));
    }
    rows.sort(
        Comparator.comparing(HistoryRow::observedAt).reversed().thenComparing(HistoryRow::label));

    model.addAttribute("p", property);
    model.addAttribute("plotKind", property.plot() ? queries.plotKind(id) : null);
    model.addAttribute("listings", listings);
    model.addAttribute("chart", PriceChart.of(inputs));
    model.addAttribute("history", rows);
    model.addAttribute("watched", listings.stream().anyMatch(PropertyListing::watched));
    model.addAttribute("watchable", best(listings).isPresent());
    return "property";
  }

  /**
   * Watches the best active listing of the property (cheapest first) through the watchlist; a
   * property one of whose listings is watched already answers like a 409.
   */
  @PostMapping("/property/{id}/watch")
  public String watch(@PathVariable long id, RedirectAttributes redirect) {
    find(id);
    List<PropertyListing> listings = queries.listings(id);
    Optional<PropertyListing> watched =
        listings.stream().filter(PropertyListing::watched).findFirst();
    Optional<PropertyListing> best = best(listings);
    Flash flash;
    if (watched.isPresent()) {
      // one watched listing per property is enough (a second click, a stale page)
      flash = Flash.refused(new AlreadyWatchedException(watched.get().listingId()));
    } else if (best.isEmpty()) {
      flash = Flash.error("No active listing of this property to watch.");
    } else {
      try {
        WatchedListing added = watchlist.add(best.get().url(), null, VIA_WEB);
        flash = Flash.added(added);
      } catch (RuntimeException e) {
        flash = Flash.refused(e);
        if (flash == null) {
          throw e;
        }
      }
    }
    redirect.addFlashAttribute(Flash.ATTRIBUTE, flash);
    return "redirect:/property/" + id;
  }

  /** Stops watching every watched listing of the property. */
  @PostMapping("/property/{id}/unwatch")
  public String unwatch(@PathVariable long id, RedirectAttributes redirect) {
    find(id);
    int removed = 0;
    for (PropertyListing l : queries.listings(id)) {
      if (l.watched() && watchlist.remove(l.listingId())) {
        removed++;
      }
    }
    redirect.addFlashAttribute(
        Flash.ATTRIBUTE,
        removed == 0
            ? Flash.error("No listing of this property was on the watchlist.")
            : Flash.ok("Removed from the watchlist."));
    return "redirect:/property/" + id;
  }

  private PropertyRow find(long id) {
    return queries
        .find(id)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no such property"));
  }

  /** The listing to watch: ACTIVE, cheapest first (the order of {@code listings}). */
  static Optional<PropertyListing> best(List<PropertyListing> listings) {
    return listings.stream().filter(l -> "ACTIVE".equals(l.status())).findFirst();
  }

  private String label(PropertyListing l) {
    return fmt.source(l.source()) + " #" + l.listingId();
  }
}
