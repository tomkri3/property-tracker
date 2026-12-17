package cz.propertytracker.source.sreality;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The 0F sreality fixtures and the URIs the adapter requests. Tests fetch from {@link #BASE}
 * (localhost) through a fake session or WireMock: <b>no test ever contacts sreality.cz</b>.
 */
final class SrealityFixtures {

  /** Where the tests' adapter fetches from; never a Seznam host. */
  static final String BASE = "http://localhost:9";

  static final String SEARCH_PATH =
      "/api/v1/estates/search?category_main_cb=%d&category_type_cb=1&locality_region_id=12"
          + "&limit=2500&offset=0&lang=cs";

  static final String FLATS_PATH = SEARCH_PATH.formatted(1);
  static final String HOUSES_PATH = SEARCH_PATH.formatted(2);
  static final String FLATS = BASE + FLATS_PATH;
  static final String HOUSES = BASE + HOUSES_PATH;

  /** The active detail fixture: a 3+kk flat in Petřvald, also item 5 of the flats list. */
  static final String DETAIL_ID = "9000000006";

  static final String DETAIL_URL =
      "https://www.sreality.cz/detail/prodej/byt/3+kk/petrvald-petrvald-/9000000006";

  static final JsonMapper JSON = JsonMapper.shared();

  private SrealityFixtures() {}

  static String detailPath(String id) {
    return "/api/v1/estates/" + id;
  }

  static String detailUri(String id) {
    return BASE + detailPath(id);
  }

  /** A fixture parsed as a JSON object, to modify. */
  static ObjectNode json(String name) {
    return (ObjectNode) JSON.readTree(FixtureLoader.text("sreality", name));
  }

  /** A fixture changed by {@code edit}, served as HTTP 200 JSON. */
  static Function<URI, HttpResponse> edited(String name, Consumer<ObjectNode> edit) {
    ObjectNode root = json(name);
    edit.accept(root);
    String body = JSON.writeValueAsString(root);
    return uri -> response(uri, 200, body);
  }

  static HttpResponse response(URI uri, int status, String body) {
    return new HttpResponse(
        status,
        uri,
        uri,
        List.of(),
        Map.of("content-type", List.of("application/json")),
        body.getBytes(StandardCharsets.UTF_8));
  }

  /** {@code results[index]} of a search fixture. */
  static ObjectNode item(ObjectNode search, int index) {
    return (ObjectNode) search.get("results").get(index);
  }

  /** Sets {@code pagination.total}. */
  static void total(ObjectNode search, int total) {
    ((ObjectNode) search.get("pagination")).put("total", total);
  }
}
