package cz.propertytracker.web;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The "Changes" page ({@code /changes}): events of the last 7, 14 or 30 days, grouped by day. */
@Controller
public class ChangesController {

  /** Selectable periods in days; the first is the default. */
  public static final List<Integer> PERIODS = List.of(7, 14, 30);

  private final ChangesQueries queries;
  private final Clock clock;

  public ChangesController(ChangesQueries queries, ObjectProvider<Clock> clock) {
    this.queries = queries;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
  }

  @GetMapping("/changes")
  public String changes(
      @RequestParam(defaultValue = "interest") String scope,
      @RequestParam(defaultValue = "7") String days,
      @RequestParam(defaultValue = "all") String type,
      HttpServletResponse response,
      Model model) {
    boolean all = "all".equals(scope);
    int period = PERIODS.stream().filter(p -> p.toString().equals(days)).findFirst().orElse(7);
    String typeKey = InboxQueries.typeOrNull(type);
    List<ChangesQueries.Change> rows =
        queries.recent(Instant.now(clock), period, !all, typeKey, null);
    Map<LocalDate, List<ChangesQueries.Change>> byDay = new LinkedHashMap<>();
    for (ChangesQueries.Change c : rows) {
      byDay
          .computeIfAbsent(
              c.at().atZone(Format.ZONE).toLocalDate(), d -> new java.util.ArrayList<>())
          .add(c);
    }
    model.addAttribute("all", all);
    model.addAttribute("days", period);
    model.addAttribute("periods", PERIODS);
    model.addAttribute("type", typeKey == null ? "all" : typeKey);
    model.addAttribute("byDay", byDay);
    model.addAttribute("count", rows.size());
    model.addAttribute("capped", rows.size() >= ChangesQueries.MAX_ROWS);
    response.setHeader("Cache-Control", "no-store");
    return "changes";
  }
}
