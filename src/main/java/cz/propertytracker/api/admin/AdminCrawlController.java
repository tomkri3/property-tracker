package cz.propertytracker.api.admin;

import cz.propertytracker.crawl.CrawlRejectedException;
import cz.propertytracker.crawl.CrawlRunRepository;
import cz.propertytracker.crawl.CrawlRunView;
import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.DetailReprocessor;
import cz.propertytracker.source.CrawlMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Manual crawl control (behind {@code ApiTokenFilter}, like every {@code /api/**} path).
 *
 * <ul>
 *   <li>{@code POST /api/admin/crawl?source=&mode=FULL|NEWEST|RECONCILE&detailCap=}: 202 with the
 *       run ids, the run continues in the background; 400 for an unknown or disabled source, an
 *       unsupported or unknown mode or a negative cap; 409 while the source is running.
 *   <li>{@code GET /api/admin/runs?limit=}: recent {@code crawl_run} rows, newest first (default
 *       50, at most 500).
 *   <li>{@code GET /api/admin/runs/{id}}: one run, 404 if unknown.
 *   <li>{@code POST /api/admin/reprocess-details?source=<code>|all}: 200 with counts; re-reads the
 *       building features and the top floor of every listing with a stored detail from its stored
 *       payload and description, without any HTTP request ({@link DetailReprocessor}); 400 for an
 *       unknown source.
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminCrawlController {

  static final int DEFAULT_LIMIT = 50;
  static final int MAX_LIMIT = 500;

  private final CrawlRunner runner;
  private final CrawlRunRepository runs;
  private final DetailReprocessor reprocessor;

  public AdminCrawlController(
      CrawlRunner runner, CrawlRunRepository runs, DetailReprocessor reprocessor) {
    this.runner = runner;
    this.runs = runs;
    this.reprocessor = reprocessor;
  }

  /** Response of a started crawl. */
  public record CrawlStarted(String source, CrawlMode mode, List<Long> runIds, int detailCap) {}

  @PostMapping("/crawl")
  public ResponseEntity<CrawlStarted> crawl(
      @RequestParam String source,
      @RequestParam(required = false) String mode,
      @RequestParam(required = false) Integer detailCap) {
    CrawlMode m = parseMode(mode);
    if (detailCap != null && detailCap < 0) {
      throw new IllegalArgumentException("detailCap must be >= 0");
    }
    CrawlRunner.StartedRun started = runner.start(source.strip(), m, detailCap);
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .body(
            new CrawlStarted(
                started.source(), started.mode(), started.runIds(), started.detailCap()));
  }

  @GetMapping("/runs")
  public List<CrawlRunView> runs(@RequestParam(required = false) Integer limit) {
    int n = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
    return runs.recent(n);
  }

  @GetMapping("/runs/{id}")
  public ResponseEntity<CrawlRunView> run(@PathVariable long id) {
    return runs.find(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PostMapping("/reprocess-details")
  public DetailReprocessor.Report reprocessDetails(@RequestParam String source) {
    return reprocessor.reprocess(source);
  }

  private static CrawlMode parseMode(String mode) {
    if (mode == null || mode.isBlank()) {
      return CrawlMode.FULL;
    }
    try {
      return CrawlMode.valueOf(mode.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("unknown mode: " + mode + " (FULL, NEWEST, RECONCILE)");
    }
  }

  @ExceptionHandler(CrawlRejectedException.class)
  ResponseEntity<Map<String, Object>> rejected(CrawlRejectedException e) {
    HttpStatus status =
        e.reason() == CrawlRejectedException.Reason.BUSY
            ? HttpStatus.CONFLICT
            : HttpStatus.BAD_REQUEST;
    return error(status, e.reason().name().toLowerCase(Locale.ROOT), e.getMessage());
  }

  @ExceptionHandler({IllegalArgumentException.class, MethodArgumentTypeMismatchException.class})
  ResponseEntity<Map<String, Object>> badRequest(Exception e) {
    return error(HttpStatus.BAD_REQUEST, "bad_request", e.getMessage());
  }

  private static ResponseEntity<Map<String, Object>> error(
      HttpStatus status, String error, String message) {
    return ResponseEntity.status(status)
        .body(
            Map.of(
                "status",
                status.value(),
                "error",
                error,
                "message",
                message == null ? "" : message));
  }
}
