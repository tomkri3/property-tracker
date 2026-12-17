package cz.propertytracker.api.admin;

import cz.propertytracker.property.PropertyMatchingService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Property matching (behind {@code ApiTokenFilter}, like every {@code /api/**} path). No HTTP
 * request to any listing site and no {@code crawl_run} row.
 *
 * <ul>
 *   <li>{@code POST /api/admin/match-properties?full=true}: matches every listing again; 200 with
 *       the counts ({@link PropertyMatchingService.Report}). Idempotent: a second call changes
 *       nothing ({@code listingsMoved}, {@code matchesChanged}, {@code relistsChanged} 0).
 *   <li>{@code POST /api/admin/match-properties} ({@code full=false}): only the listings without a
 *       property or with values changed since their last match, as after a crawl.
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminPropertyController {

  private final PropertyMatchingService matching;

  public AdminPropertyController(PropertyMatchingService matching) {
    this.matching = matching;
  }

  @PostMapping("/match-properties")
  public PropertyMatchingService.Report match(@RequestParam(defaultValue = "false") boolean full) {
    return full ? matching.rebuild() : matching.matchChanged("admin");
  }
}
