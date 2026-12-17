package cz.propertytracker.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Display texts for the templates ({@code ${@fmt.czk(x)}}): English labels, Czech data as stored.
 * Every method takes null and returns plain text; Thymeleaf escapes it ({@code th:text}).
 */
@Component("fmt")
public class Format {

  private final WebProperties web;

  public Format(WebProperties web) {
    this.web = web;
  }

  /** The Metabase link of the navigation, or null when none is configured. */
  public String metabaseUrl() {
    return web.metabaseUrl().isEmpty() ? null : web.metabaseUrl();
  }

  /** Dates are shown as Europe/Prague calendar dates. */
  public static final ZoneId ZONE = ZoneId.of("Europe/Prague");

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private static final char NBSP = ' ';

  private static final Map<String, String> HEATING =
      Map.of(
          "GAS", "gas",
          "ELECTRIC", "electric",
          "HEAT_PUMP", "heat pump",
          "SOLID_FUEL", "solid fuel",
          "DISTRICT", "district heating",
          "SOLAR", "solar",
          "CENTRAL", "central (fuel unknown)",
          "OTHER", "other");

  private static final Map<String, String> EVIDENCE =
      Map.of(
          "idnes_inactive_page", "idnes page says inactive",
          "http_404", "page gone (404)",
          "http_410", "page gone (410)",
          "bazos_redirect_gone", "bazos ad redirects to its category",
          "remax_sold_badge", "RE/MAX marks it sold",
          "expired", "expired on the site (probably not a sale)",
          "absent_2_runs", "missing from 2 complete crawls");

  private static final Map<String, String> SOURCES =
      Map.of(
          "idnes", "idnes",
          "bezrealitky", "bezrealitky",
          "remax", "RE/MAX",
          "bazos", "bazos",
          "sreality", "sreality");

  private static final Map<String, String> STATUS =
      Map.of(
          "ACTIVE", "active",
          "MISSING", "missing",
          "REMOVED", "removed",
          "SOLD_CONFIRMED", "sold (confirmed)");

  // --- prices ------------------------------------------------------------------------------------

  /** "6 510 000 Kč", or "–". */
  public String czk(Long amount) {
    return amount == null ? "–" : czkText(amount);
  }

  /** The price, "on request" or "unknown". */
  public String price(Long amount, boolean onRequest) {
    if (amount != null) {
      return czkText(amount);
    }
    return onRequest ? "on request" : "unknown";
  }

  /** "85 000 Kč/m²", or "". */
  public String perM2(BigDecimal amount) {
    return amount == null
        ? ""
        : group(amount.setScale(0, RoundingMode.HALF_UP).toPlainString()) + NBSP + "Kč/m²";
  }

  /** "−5.2 %" for a drop, "+3.0 %" for a rise, "" for null. */
  public String pct(BigDecimal value) {
    if (value == null) {
      return "";
    }
    String v = value.abs().setScale(1, RoundingMode.HALF_UP).toPlainString();
    int sign = value.signum();
    return (sign < 0 ? "−" : sign > 0 ? "+" : "") + v + NBSP + "%";
  }

  public static String czkText(long amount) {
    return group(Long.toString(amount)) + NBSP + "Kč";
  }

  /** "6.50M" for chart axes ("0.95M" below a million). */
  public static String millions(long amount) {
    return String.format(Locale.ROOT, "%.2fM", amount / 1_000_000.0);
  }

  // --- areas, dates ------------------------------------------------------------------------------

  /** "72 m²", "72.5 m²", or "". */
  public String area(BigDecimal m2) {
    return m2 == null ? "" : group(m2.stripTrailingZeros().toPlainString()) + NBSP + "m²";
  }

  /** The Europe/Prague date, or "". */
  public String date(Instant instant) {
    return instant == null ? "" : dateText(instant);
  }

  public static String dateText(Instant instant) {
    return DATE.format(instant.atZone(ZONE));
  }

  // --- labels ------------------------------------------------------------------------------------

  /** "Flat", "House", "Building plot" or "Property". */
  public String type(String propertyType) {
    return switch (propertyType == null ? "" : propertyType) {
      case "FLAT" -> "Flat";
      case "HOUSE" -> "House";
      case "LAND" -> "Building plot";
      default -> "Property";
    };
  }

  /** The kind of a plot ({@code listing.property_subtype}) for people. */
  public String plotKind(String subtype) {
    return switch (subtype == null ? "" : subtype) {
      case "stavebni" -> "building plot";
      case "ostatni" -> "other land";
      default -> "kind unknown";
    };
  }

  public String source(String code) {
    return code == null ? "" : SOURCES.getOrDefault(code, code);
  }

  /** Display names of several sources, comma separated. */
  public String sources(List<String> codes) {
    return codes == null ? "" : codes.stream().map(this::source).collect(Collectors.joining(", "));
  }

  public String status(String status) {
    return status == null ? "" : STATUS.getOrDefault(status, status.toLowerCase(Locale.ROOT));
  }

  public String heatingLabel(String kind) {
    return kind == null ? "" : HEATING.getOrDefault(kind, kind.toLowerCase(Locale.ROOT));
  }

  /** "gas, heat pump", or "". */
  public String heating(List<String> kinds) {
    return kinds == null ? "" : String.join(", ", kinds.stream().map(this::heatingLabel).toList());
  }

  /** The removal evidence in words, or "". */
  public String evidence(String evidence) {
    return evidence == null ? "" : EVIDENCE.getOrDefault(evidence, evidence);
  }

  /** "yes", "no", "unknown" for YES / NO / UNKNOWN or null. */
  public String answer(String value) {
    if (value == null) {
      return "unknown";
    }
    return switch (value) {
      case "YES" -> "yes";
      case "NO" -> "no";
      default -> "unknown";
    };
  }

  /** "floor 5 of 6", "floor 5", "6 floors", or "". */
  public String floors(Integer floorNp, Integer floorsTotal) {
    if (floorNp != null && floorsTotal != null) {
      return "floor " + floorNp + " of " + floorsTotal;
    }
    if (floorNp != null) {
      return "floor " + floorNp;
    }
    return floorsTotal == null ? "" : floorsTotal + " floors";
  }

  /** The short feature summary of a property row. */
  public List<String> features(PropertyRow p) {
    List<String> out = new ArrayList<>();
    if (p.flat() && "YES".equals(p.topFloor())) {
      out.add("top floor");
    } else if (p.flat() && "NO".equals(p.topFloor())) {
      out.add("not top floor");
    }
    if (!p.heating().isEmpty()) {
      out.add("heating: " + heating(p.heating()));
    }
    if ("YES".equals(p.insulation())) {
      out.add("insulated");
    } else if ("NO".equals(p.insulation())) {
      out.add("not insulated");
    }
    if ("YES".equals(p.reconstructed())) {
      out.add(
          p.reconstructionYear() == null
              ? "reconstructed"
              : "reconstructed " + p.reconstructionYear());
    } else if ("NO".equals(p.reconstructed())) {
      out.add("not reconstructed");
    }
    if (p.energyClass() != null) {
      out.add("energy class " + p.energyClass());
    }
    return out;
  }

  /** "Ostrava (Ostrava-město)", "Ostrava", the district alone, or "". */
  public String place(String city, String district) {
    if (city != null && district != null && !city.equals(district)) {
      return city + " (" + district + ")";
    }
    return city != null ? city : district == null ? "" : district;
  }

  // --- links -------------------------------------------------------------------------------------

  /**
   * {@code url} if it is an absolute http(s) URL with a host, else null: a stored URL is never
   * linked with another scheme ({@code javascript:} …). The row records expose it as {@code
   * safeUrl}, because Thymeleaf evaluates {@code th:href} in restricted mode (no bean calls).
   */
  public static String safeUrl(String url) {
    if (url == null || url.isBlank()) {
      return null;
    }
    try {
      URI uri = new URI(url.strip());
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      if ((scheme.equals("https") || scheme.equals("http")) && uri.getHost() != null) {
        return uri.toString();
      }
    } catch (Exception e) {
      return null;
    }
    return null;
  }

  // ---------------------------------------------------------------------------------------------

  /** Groups the integer digits of a plain number in threes with no-break spaces. */
  static String group(String plain) {
    String sign = plain.startsWith("-") ? "−" : "";
    String digits = sign.isEmpty() ? plain : plain.substring(1);
    int dot = digits.indexOf('.');
    String whole = dot < 0 ? digits : digits.substring(0, dot);
    String frac = dot < 0 ? "" : digits.substring(dot);
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < whole.length(); i++) {
      if (i > 0 && (whole.length() - i) % 3 == 0) {
        b.append(NBSP);
      }
      b.append(whole.charAt(i));
    }
    return sign + b + frac;
  }
}
