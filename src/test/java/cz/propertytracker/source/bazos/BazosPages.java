package cz.propertytracker.source.bazos;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds list pages for paging tests from the 0F fixtures: the header range and total rewritten to
 * the position a page is served at, and (optionally) every ad ID shifted so that pages do not
 * repeat each other.
 */
final class BazosPages {

  static final String BASE = "https://reality.bazos.cz";
  static final String FLATS = BASE + "/prodam/byt/";
  static final String HOUSES = BASE + "/prodam/dum/";

  private static final Pattern HEADER =
      Pattern.compile("Zobrazeno [0-9\\u00a0 ]+-[0-9\\u00a0 ]+ inzerátů z [0-9\\u00a0 ]+");
  private static final Pattern AD_ID =
      Pattern.compile("(/inzerat/|odeslatakci\\('[a-z]+',')(\\d+)");

  private BazosPages() {}

  /** The list URL of an offset. */
  static String flats(int offset) {
    return offset == 0 ? FLATS : FLATS + offset + "/";
  }

  /**
   * A fixture with the header "Zobrazeno {from}-{to} inzerátů z {total}" and the ad IDs shifted by
   * {@code shift} × 10⁹ (0 = unchanged).
   */
  static String page(String fixture, int from, int to, int total, int shift) {
    String html = FixtureLoader.text("bazos", fixture);
    html =
        HEADER.matcher(html).replaceFirst("Zobrazeno " + from + "-" + to + " inzerátů z " + total);
    if (shift > 0) {
      Matcher m = AD_ID.matcher(html);
      StringBuilder sb = new StringBuilder();
      while (m.find()) {
        long id = Long.parseLong(m.group(2)) + shift * 1_000_000_000L;
        m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + id));
      }
      m.appendTail(sb);
      html = sb.toString();
    }
    return html;
  }

  /** A 200 HTML response. */
  static HttpResponse html(URI uri, String body) {
    return response(200, uri, body);
  }

  static HttpResponse response(int status, URI uri, String body) {
    return new HttpResponse(
        status,
        uri,
        uri,
        List.of(),
        Map.of("Content-Type", List.of("text/html; charset=UTF-8")),
        body.getBytes(StandardCharsets.UTF_8));
  }
}
