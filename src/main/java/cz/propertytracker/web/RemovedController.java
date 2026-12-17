package cz.propertytracker.web;

import cz.propertytracker.web.RemovedQueries.Kind;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Removed ({@code /removed}): last asking price, days on market, evidence. Listings sold before
 * tracking are left out. Three lists, each with its own pager ({@code page}, {@code epage}, {@code
 * rpage}): probably sold (no other listing of the property is on the market), still listed
 * elsewhere (another listing of the property is ACTIVE or MISSING) and relisted (a re-post
 * followed).
 */
@Controller
public class RemovedController {

  static final int PAGE_SIZE = 50;

  /** Builds the pager links so that moving in one list keeps the page of the others. */
  public record Links(int sold, int elsewhere, int relisted) {

    public String sold(int page) {
      return build(page, elsewhere, relisted, "removed");
    }

    public String elsewhere(int page) {
      return build(sold, page, relisted, "elsewhere");
    }

    public String relisted(int page) {
      return build(sold, elsewhere, page, "relisted");
    }

    private static String build(int page, int epage, int rpage, String anchor) {
      StringBuilder url = new StringBuilder("/removed?page=").append(page);
      url.append("&epage=").append(epage).append("&rpage=").append(rpage);
      return url.append('#').append(anchor).toString();
    }
  }

  private final RemovedQueries queries;

  public RemovedController(RemovedQueries queries) {
    this.queries = queries;
  }

  @GetMapping("/removed")
  public String removed(
      @RequestParam(required = false) String page,
      @RequestParam(required = false) String epage,
      @RequestParam(required = false) String rpage,
      Model model) {
    int sold = pageNumber(page);
    int elsewhere = pageNumber(epage);
    int relisted = pageNumber(rpage);
    model.addAttribute("removed", queries.page(Kind.PROBABLY_SOLD, sold, PAGE_SIZE));
    model.addAttribute("elsewhere", queries.page(Kind.LISTED_ELSEWHERE, elsewhere, PAGE_SIZE));
    model.addAttribute("relisted", queries.page(Kind.RELISTED, relisted, PAGE_SIZE));
    model.addAttribute("links", new Links(sold, elsewhere, relisted));
    return "removed";
  }

  private static int pageNumber(String value) {
    return value != null && value.matches("[0-9]{1,5}") ? Math.max(1, Integer.parseInt(value)) : 1;
  }
}
