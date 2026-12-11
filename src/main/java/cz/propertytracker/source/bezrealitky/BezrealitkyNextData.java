package cz.propertytracker.source.bezrealitky;

import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Next.js {@code __NEXT_DATA__} object of a bezrealitky page and its Apollo cache ({@code
 * props.pageProps.apolloCache}): a flat map of {@code Typename:id} objects plus {@code ROOT_QUERY},
 * whose keys are query calls with their arguments, e.g. {@code listAdverts({"limit":15,…})}.
 * Objects point at each other with {@code {"__ref": "Advert:9000033"}}.
 *
 * @param page the Next.js route, e.g. {@code /search/[[...list]]}, {@code /detail/[slug]} or {@code
 *     /_error}
 * @param pageProps {@code props.pageProps} (an empty object if missing)
 * @param apolloCache {@code props.pageProps.apolloCache} (an empty object if missing)
 */
record BezrealitkyNextData(String page, JsonNode pageProps, JsonNode apolloCache) {

  static final JsonMapper JSON = JsonMapper.shared();

  private static final String REF = "__ref";

  /** The page's {@code __NEXT_DATA__}, or null if it has none or it is not valid JSON. */
  static BezrealitkyNextData parse(String html) {
    if (html == null || html.isEmpty()) {
      return null;
    }
    Element script = Jsoup.parse(html).getElementById("__NEXT_DATA__");
    if (script == null) {
      return null;
    }
    JsonNode root;
    try {
      root = JSON.readTree(script.data());
    } catch (JacksonException e) {
      return null;
    }
    if (root == null || !root.isObject()) {
      return null;
    }
    JsonNode pageProps = root.path("props").path("pageProps");
    JsonNode cache = pageProps.path("apolloCache");
    return new BezrealitkyNextData(
        text(root, "page"),
        pageProps.isObject() ? pageProps : JSON.createObjectNode(),
        cache.isObject() ? cache : JSON.createObjectNode());
  }

  /** {@code ROOT_QUERY} of the cache (an empty object if missing). */
  JsonNode rootQuery() {
    JsonNode q = apolloCache.get("ROOT_QUERY");
    return q != null && q.isObject() ? q : JSON.createObjectNode();
  }

  /** The cached object {@code node} points at ({@code __ref}), or {@code node} itself. */
  JsonNode resolve(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    JsonNode ref = node.get(REF);
    if (ref != null && ref.isString()) {
      JsonNode target = apolloCache.get(ref.stringValue());
      return target == null || target.isNull() ? null : target;
    }
    return node;
  }

  /** The resolved objects of an array of references; unresolvable entries are left out. */
  List<JsonNode> resolveAll(JsonNode array) {
    List<JsonNode> out = new ArrayList<>();
    if (array != null && array.isArray()) {
      for (JsonNode element : array.values()) {
        JsonNode target = resolve(element);
        if (target != null && target.isObject()) {
          out.add(target);
        }
      }
    }
    return out;
  }

  // --- field access, shared by the list and detail parsers ---------------------------------------

  /**
   * The value of the first property of {@code object} whose name starts with {@code prefix}, or
   * null. Cached fields carry their arguments in the name ({@code address({"locale":"CS"})} on a
   * list, {@code address({"locale":"CS","withHouseNumber":false})} on a detail).
   */
  static JsonNode byPrefix(JsonNode object, String prefix) {
    if (object == null || !object.isObject()) {
      return null;
    }
    for (Map.Entry<String, JsonNode> e : object.properties()) {
      if (e.getKey().startsWith(prefix)) {
        return e.getValue();
      }
    }
    return null;
  }

  /** The arguments of a cache key such as {@code listAdverts({…})}, or null if it has none. */
  static JsonNode arguments(String key) {
    int open = key.indexOf('(');
    int close = key.lastIndexOf(')');
    if (open < 0 || close <= open + 1) {
      return null;
    }
    try {
      JsonNode args = JSON.readTree(key.substring(open + 1, close));
      return args != null && args.isObject() ? args : null;
    } catch (JacksonException e) {
      return null;
    }
  }

  /** A string or number field as normalised text; null if missing, null or blank. */
  static String text(JsonNode object, String field) {
    return text(object == null ? null : object.get(field));
  }

  /** A string or number node as normalised text; null otherwise. */
  static String text(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (node.isString()) {
      return TextNormalizer.normalizeToNull(node.stringValue());
    }
    if (node.isNumber()) {
      return node.asString();
    }
    return null;
  }

  /** A numeric field (or a numeric string); null otherwise. */
  static BigDecimal decimal(JsonNode object, String field) {
    JsonNode n = object == null ? null : object.get(field);
    if (n == null || n.isNull()) {
      return null;
    }
    if (n.isNumber()) {
      return n.decimalValue();
    }
    String s = text(n);
    try {
      return s == null ? null : new BigDecimal(s.replace(',', '.'));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** An integral field that fits an int; null otherwise. */
  static Integer integer(JsonNode object, String field) {
    BigDecimal d = decimal(object, field);
    if (d == null) {
      return null;
    }
    try {
      return d.intValueExact();
    } catch (ArithmeticException e) {
      return null;
    }
  }

  /** A boolean field; null if missing or not a boolean. */
  static Boolean bool(JsonNode object, String field) {
    JsonNode n = object == null ? null : object.get(field);
    return n != null && n.isBoolean() ? n.booleanValue() : null;
  }
}
