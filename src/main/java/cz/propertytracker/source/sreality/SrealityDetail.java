package cz.propertytracker.source.sreality;

import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.source.common.TextNormalizer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Classifies a response of {@code GET /api/v1/estates/{hash_id}} for {@link
 * SrealityAdapter#fetchDetail}.
 *
 * <ul>
 *   <li>HTTP 200 with a {@code result} object for the ref's {@code hash_id}: {@link
 *       DetailResult.Active}.
 *   <li>HTTP 404 (or 410) whose body is the API's own {@code {"status_code":404,…}}: {@link
 *       DetailResult.NotFound}. The API answers so for removed and for never-existing IDs alike,
 *       without a date (docs/PLAN.md §10.5). A 404 without that body (a proxy, a moved API) is an
 *       {@link DetailResult.Error}, so an API change never marks every listing removed.
 *   <li>Anything else: {@link DetailResult.Error}.
 * </ul>
 *
 * <p><b>Personal data.</b> The {@code result.user} block (the broker's name, e-mail, phones,
 * portrait) is never read: the payload is built from an allow-list of property fields, the premise
 * name only when {@link AgencyNames#companyOrNull} keeps it, and its IČ only together with it.
 * {@code labels} (nearby places, some named after people) are not copied either.
 */
final class SrealityDetail {

  /** Longest string value kept in the payload. */
  static final int MAX_VALUE_LENGTH = 300;

  /**
   * Property fields copied into {@code payloadJson} ({@code params}): codebooks as their name,
   * codebook lists as names, numbers, booleans and short strings as they are. Never {@code user},
   * {@code premise} (copied separately), {@code labels}, images or geometry.
   */
  static final List<String> PARAMS =
      List.of(
          "usable_area",
          "floor_area",
          "building_area",
          "estate_area",
          "garden_area",
          "floor_number",
          "floors",
          "underground_floors",
          "flat_class",
          "building_type",
          "building_condition",
          "ownership",
          "furnished",
          "elevator",
          "easy_access",
          "energy_efficiency_rating_cb",
          "energy_performance_certificate",
          "low_energy",
          "object_location",
          "surroundings_type",
          "balcony",
          "balcony_area",
          "loggia",
          "loggia_area",
          "terrace",
          "terrace_area",
          "cellar",
          "cellar_area",
          "basin",
          "garage",
          "garage_count",
          "parking_lots",
          "parking",
          "garret",
          "object_age",
          "acceptance_year",
          "reconstruction_year",
          "ready_date",
          "finish_date",
          "beginning_date",
          "sale_date",
          "heating_set",
          "heating_source_set",
          "heating_element_set",
          "water_heat_source_set",
          "water_set",
          "gully_set",
          "gas_set",
          "electricity_set",
          "circuit_breaker_cb",
          "phase_distributions_cb",
          "road_type_set",
          "transport_set",
          "telecommunication_set",
          "internet_connection_type_set",
          "exclusively_at_rk",
          "price_flag_negotiation_cb",
          "cost_of_living",
          "annuity");

  private SrealityDetail() {}

  static DetailResult parse(HttpResponse r, ListingRef ref, UnaryOperator<String> pseudonymize) {
    int status = r.status();
    JsonNode root = SrealityJson.object(r.text());
    if (status == 404 || status == 410) {
      Integer apiStatus = SrealityFields.integer(root, "status_code");
      if (apiStatus != null && apiStatus == status) {
        return new DetailResult.NotFound(
            status, status == 404 ? RemovalEvidence.HTTP_404 : RemovalEvidence.HTTP_410);
      }
      return new DetailResult.Error(
          "HTTP " + status + " without the API's status_code body: " + r.requestUri(), status);
    }
    if (status != 200) {
      return new DetailResult.Error("unexpected HTTP status for " + r.requestUri(), status);
    }
    if (root == null) {
      return new DetailResult.Error("not a JSON object: " + r.requestUri(), status);
    }
    Integer apiStatus = SrealityFields.integer(root, "status_code");
    JsonNode result = root.get("result");
    if ((apiStatus != null && apiStatus != 200) || result == null || !result.isObject()) {
      return new DetailResult.Error(
          "no result (status_code " + apiStatus + "): " + r.requestUri(), status);
    }
    String id = SrealityFields.hashId(result);
    if (id == null || !id.equals(ref.externalId())) {
      return new DetailResult.Error("detail shows listing " + id, status);
    }
    try {
      return new DetailResult.Active(detail(result, ref, pseudonymize));
    } catch (RuntimeException e) {
      return new DetailResult.Error("detail parse failed: " + e.getMessage(), status);
    }
  }

  private static ListingDetail detail(
      JsonNode result, ListingRef ref, UnaryOperator<String> pseudonymize) {
    PropertyType fallback = ref.type() == null ? PropertyType.UNKNOWN : ref.type();
    ListingSummary fields = SrealityFields.summary(result, fallback, ref.url(), pseudonymize);
    String description = TextNormalizer.normalizeMultiline(text(result, "advert_description"));
    Integer floorNumber = SrealityFields.integer(result, "floor_number");
    Integer floors = SrealityFields.integer(result, "floors");
    Integer underground = SrealityFields.integer(result, "underground_floors");
    boolean flat = fields.type() == PropertyType.FLAT;
    String canonical = SrealityFields.webUrl(result, fields.type(), fields.externalId());
    String payload = payload(result);
    return new ListingDetail(
        fields,
        flat ? SrealityFields.floorNp(floorNumber, description) : null,
        SrealityFields.floorsTotal(floors, underground),
        underground == null || underground < 0 ? null : underground,
        description,
        payload,
        canonical != null && !canonical.equals(ref.url()) ? canonical : null,
        SrealityFeatures.fromPayload(payload, fields.title(), description));
  }

  // --- payload ----------------------------------------------------------------------------------

  /** Selected, sanitised fields for later re-parsing; never the broker (see the class comment). */
  static String payload(JsonNode result) {
    ObjectNode root = SrealityJson.newObject();
    root.put("hash_id", SrealityFields.hashId(result));
    root.put("advert_name", TextNormalizer.normalizeToNull(text(result, "advert_name")));
    putCode(root, "category_main", result, "category_main_cb");
    putCode(root, "category_sub", result, "category_sub_cb");
    putCode(root, "category_type", result, "category_type_cb");

    ObjectNode price = root.putObject("price");
    price.put("czk", SrealityFields.decimal(result, "price_czk"));
    price.put("czk_m2", SrealityFields.decimal(result, "price_czk_m2"));
    price.put("note", truncate(TextNormalizer.normalizeToNull(text(result, "price_note"))));
    BigDecimal old = SrealityFields.decimal(result, "price_summary_old_czk");
    if (old == null) {
      old = SrealityFields.decimal(result, "price_summary_old");
    }
    price.put("old_czk", old == null || old.signum() <= 0 ? null : old);
    JsonNode discount = result.get("discount_show");
    if (discount != null && discount.isBoolean()) {
      price.put("discount_show", discount.booleanValue());
    }
    price.put("unit", SrealityFields.codeName(result, "price_unit_cb"));
    price.put("currency", SrealityFields.codeName(result, "price_currency_cb"));

    LocalDate since = SrealityFields.localDate(text(result, "since"));
    LocalDate edited = SrealityFields.localDate(text(result, "edited"));
    root.put("since", since == null ? null : since.toString());
    root.put("edited", edited == null ? null : edited.toString());
    root.put(
        "energy_class",
        SrealityFields.energyClass(SrealityFields.codeName(result, "energy_efficiency_rating_cb")));
    root.put("advert_code", truncate(TextNormalizer.normalizeToNull(text(result, "advert_code"))));

    JsonNode loc = result.get("locality");
    ObjectNode locality = root.putObject("locality");
    for (String key :
        List.of(
            "city",
            "citypart",
            "street",
            "quarter",
            "ward",
            "district",
            "region",
            "region_id",
            "entity_type",
            "inaccuracy_type",
            "gps_lat",
            "gps_lon",
            "zip")) {
      copyScalar(locality, key, loc == null ? null : loc.get(key));
    }

    JsonNode premise = result.get("premise");
    String agency = AgencyNames.companyOrNull(SrealityFields.premiseName(result));
    ObjectNode agencyNode = root.putObject("agency");
    Long premiseId = SrealityFields.premiseId(result);
    agencyNode.put("premise_id", premiseId);
    agencyNode.put("name", agency);
    agencyNode.put(
        "ico",
        agency == null || premise == null ? null : SrealityFields.ico(premise.get("company")));

    ObjectNode params = root.putObject("params");
    for (String key : PARAMS) {
      copyParam(params, key, result.get(key));
    }

    String json = SrealityJson.write(root);
    if (json.getBytes(StandardCharsets.UTF_8).length > ListingDetail.MAX_PAYLOAD_BYTES) {
      root.remove("params");
      json = SrealityJson.write(root);
    }
    return json;
  }

  private static void putCode(ObjectNode target, String key, JsonNode obj, String field) {
    target.put(key, SrealityFields.codeName(obj, field));
    Integer value = SrealityFields.codeValue(obj, field);
    if (value != null) {
      target.put(key + "_cb", value);
    }
  }

  /** A codebook as its name ("- vyber…" placeholders and value 0 skipped), lists as names. */
  private static void copyParam(ObjectNode target, String key, JsonNode value) {
    if (value == null || value.isNull()) {
      return;
    }
    if (value.isObject()) {
      String name = codebookName(value);
      if (name != null) {
        target.put(key, name);
      }
    } else if (value.isArray()) {
      ArrayNode names = SrealityJson.MAPPER.createArrayNode();
      for (JsonNode element : value) {
        String name = element.isObject() ? codebookName(element) : null;
        if (name != null) {
          names.add(name);
        }
      }
      if (!names.isEmpty()) {
        target.set(key, names);
      }
    } else {
      copyScalar(target, key, value);
    }
  }

  private static String codebookName(JsonNode codebook) {
    Integer value = SrealityFields.integer(codebook, "value");
    String name = TextNormalizer.normalizeToNull(text(codebook, "name"));
    if (name == null || name.startsWith("-") || (value != null && value == 0)) {
      return null;
    }
    return truncate(name);
  }

  private static void copyScalar(ObjectNode target, String key, JsonNode value) {
    if (value == null || value.isNull() || value.isContainer()) {
      return;
    }
    if (value.isBoolean()) {
      target.put(key, value.booleanValue());
    } else if (value.isNumber()) {
      target.put(key, value.decimalValue());
    } else {
      String s = truncate(TextNormalizer.normalizeToNull(value.asString()));
      if (s != null) {
        target.put(key, s);
      }
    }
  }

  private static String truncate(String s) {
    return s == null || s.length() <= MAX_VALUE_LENGTH
        ? s
        : s.substring(0, MAX_VALUE_LENGTH).strip();
  }

  private static String text(JsonNode obj, String field) {
    return SrealityFields.text(obj, field);
  }
}
