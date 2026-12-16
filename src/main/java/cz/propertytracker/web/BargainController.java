package cz.propertytracker.web;

import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The bargains page ({@code /bargains}): properties priced far below their comparables or cut from
 * their peak price ({@code v_bargain}), biggest discount first. The interest set by default, {@code
 * scope=all} for every active property. Properties with a red flag are hidden unless {@code
 * flagged=true}.
 */
@Controller
public class BargainController {

  private static final Set<String> TYPES = Set.of("FLAT", "HOUSE", "LAND");

  private final BargainQueries queries;
  private final PropertyFlagQueries flags;

  public BargainController(BargainQueries queries, PropertyFlagQueries flags) {
    this.queries = queries;
    this.flags = flags;
  }

  @GetMapping("/bargains")
  public String bargains(
      @RequestParam(defaultValue = "interest") String scope,
      @RequestParam(required = false) String type,
      @RequestParam(defaultValue = "any") String kind,
      @RequestParam(defaultValue = "false") boolean flagged,
      @RequestParam(defaultValue = "1") int page,
      HttpServletResponse response,
      Model model) {
    boolean all = "all".equals(scope);
    String typeFilter = type != null && TYPES.contains(type) ? type : null;
    String kindFilter = BargainQueries.KINDS.contains(kind) ? kind : "any";
    int pageNo = Math.clamp(page, 1, 10_000);
    ResultPage<BargainQueries.Row> result =
        queries.search(all, typeFilter, kindFilter, flagged, pageNo);
    model.addAttribute("all", all);
    model.addAttribute("type", typeFilter);
    model.addAttribute("kind", kindFilter);
    model.addAttribute("showFlagged", flagged);
    model.addAttribute("page", result);
    model.addAttribute(
        "flags",
        flags.byProperty(result.rows().stream().map(r -> r.property().propertyId()).toList()));
    response.setHeader("Cache-Control", "no-store");
    return "bargains";
  }
}
