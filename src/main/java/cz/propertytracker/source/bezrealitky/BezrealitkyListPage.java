package cz.propertytracker.source.bezrealitky;

import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * One parsed bezrealitky list page ({@code /vypis/nabidka-prodej/byt|dum/moravskoslezsky-kraj}).
 *
 * <p>The adverts come from {@code __NEXT_DATA__} → {@code props.pageProps.apolloCache}: in {@code
 * ROOT_QUERY}, the {@code listAdverts({…})} key <b>without</b> {@code discountedOnly} is the list
 * (the one with it is a 3-item "discounted" teaser whose {@code totalCount} is not the list's), and
 * its {@code list[].__ref} point at {@code Advert:<id>}.
 *
 * @param totalCount the list's {@code totalCount}, or null if missing
 * @param offset the query's {@code offset}, or null
 * @param limit the query's {@code limit} (page size), or null
 * @param estateTypes the query's {@code estateType} values (e.g. {@code BYT}), possibly empty
 * @param offerTypes the query's {@code offerType} values (e.g. {@code PRODEJ}), possibly empty
 * @param regionId the query's {@code regionId} (MSK is {@code 497}), or null
 * @param cards the adverts in page order
 * @param parseErrors adverts that could not be parsed and were skipped
 */
record BezrealitkyListPage(
    Integer totalCount,
    Integer offset,
    Integer limit,
    List<String> estateTypes,
    List<String> offerTypes,
    String regionId,
    List<Card> cards,
    int parseErrors) {

  private static final Logger log = LoggerFactory.getLogger(BezrealitkyListPage.class);

  private static final String LIST_ADVERTS = "listAdverts(";
  private static final String TEASER_ARGUMENT = "discountedOnly";

  /**
   * One advert of the list.
   *
   * @param id the advert ID
   * @param importType {@code Advert.type}, e.g. {@code UNDEFINED}, {@code BZR_COMFORT}
   * @param summary what the card shows; null if the import type is excluded
   */
  record Card(String id, String importType, ListingSummary summary) {

    /** True if the import type is not a bezrealitky listing (never emitted). */
    boolean excluded() {
      return summary == null;
    }
  }

  /**
   * Parses a list page.
   *
   * @param html the page
   * @param type the partition's property type
   * @param region the partition's region code
   * @throws IllegalArgumentException if it is not a list page (no {@code __NEXT_DATA__}, no list
   *     query)
   */
  static BezrealitkyListPage parse(String html, PropertyType type, String region) {
    BezrealitkyNextData data = BezrealitkyNextData.parse(html);
    if (data == null) {
      throw new IllegalArgumentException("no __NEXT_DATA__");
    }
    Map.Entry<String, JsonNode> query = mainQuery(data.rootQuery());
    if (query == null) {
      throw new IllegalArgumentException("no listAdverts query without " + TEASER_ARGUMENT);
    }
    JsonNode args = BezrealitkyNextData.arguments(query.getKey());
    JsonNode result = query.getValue();
    List<Card> cards = new ArrayList<>();
    int errors = 0;
    JsonNode list = result.get("list");
    if (list != null && list.isArray()) {
      for (JsonNode ref : list.values()) {
        try {
          cards.add(card(data.resolve(ref), type, region));
        } catch (RuntimeException e) {
          errors++;
          log.warn("bezrealitky list advert skipped ref={} error=\"{}\"", ref, e.getMessage());
        }
      }
    }
    return new BezrealitkyListPage(
        BezrealitkyNextData.integer(result, "totalCount"),
        BezrealitkyNextData.integer(args, "offset"),
        BezrealitkyNextData.integer(args, "limit"),
        strings(args, "estateType"),
        strings(args, "offerType"),
        BezrealitkyNextData.text(args, "regionId"),
        List.copyOf(cards),
        errors);
  }

  /** The string values of an array argument of the query; empty if missing. */
  private static List<String> strings(JsonNode args, String name) {
    List<String> out = new ArrayList<>();
    JsonNode values = args == null ? null : args.get(name);
    if (values != null && values.isArray()) {
      values.values().forEach(e -> out.add(e.asString()));
    }
    return List.copyOf(out);
  }

  /**
   * The {@code listAdverts({…})} entry of {@code ROOT_QUERY} whose arguments have no {@code
   * discountedOnly}; if there are several, the first that holds a list.
   */
  static Map.Entry<String, JsonNode> mainQuery(JsonNode rootQuery) {
    Map.Entry<String, JsonNode> found = null;
    for (Map.Entry<String, JsonNode> e : rootQuery.properties()) {
      String key = e.getKey();
      if (!key.startsWith(LIST_ADVERTS) || !e.getValue().isObject()) {
        continue;
      }
      JsonNode args = BezrealitkyNextData.arguments(key);
      boolean teaser = args != null ? args.has(TEASER_ARGUMENT) : key.contains(TEASER_ARGUMENT);
      if (teaser) {
        continue;
      }
      if (e.getValue().has("list")) {
        return e;
      }
      if (found == null) {
        found = e;
      }
    }
    return found;
  }

  private static Card card(JsonNode advert, PropertyType type, String region) {
    if (advert == null || !advert.isObject()) {
      throw new IllegalArgumentException("advert reference not in the cache");
    }
    String id = BezrealitkyNextData.text(advert, "id");
    if (id == null || !BezrealitkyFields.ID.matcher(id).matches()) {
      throw new IllegalArgumentException("advert without a numeric id: " + id);
    }
    String importType = BezrealitkyFields.importType(advert);
    if (importType != null && BezrealitkyFields.EXCLUDED_IMPORT_TYPES.contains(importType)) {
      return new Card(id, importType, null);
    }
    return new Card(id, importType, BezrealitkyFields.summary(advert, type, region).build());
  }
}
