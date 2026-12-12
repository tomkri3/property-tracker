package cz.propertytracker.source.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads values back from a detail payload ({@code ListingDetail.payloadJson}, also as stored in
 * {@code listing_detail.payload}), so an adapter derives its building features from the payload
 * both when it fetches a page and when stored details are reprocessed.
 */
public final class PayloadFields {

  private static final JsonMapper JSON = JsonMapper.shared();

  private PayloadFields() {}

  /** The JSON object in {@code json}, or null if it is blank, invalid or not an object. */
  public static JsonNode parse(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      JsonNode node = JSON.readTree(json);
      return node != null && node.isObject() ? node : null;
    } catch (JacksonException e) {
      return null;
    }
  }

  /** The object member {@code key}, or null. */
  public static JsonNode object(JsonNode obj, String key) {
    JsonNode n = obj == null ? null : obj.get(key);
    return n != null && n.isObject() ? n : null;
  }

  /**
   * A scalar member as text: strings as they are, numbers and booleans as written ({@code 2025},
   * {@code true}); null for a missing, null, blank or container value.
   */
  public static String text(JsonNode obj, String key) {
    return scalar(obj == null ? null : obj.get(key));
  }

  /** A string member or an array of strings as a list (blanks skipped); empty if neither. */
  public static List<String> texts(JsonNode obj, String key) {
    JsonNode n = obj == null ? null : obj.get(key);
    List<String> out = new ArrayList<>();
    if (n == null || n.isNull()) {
      return out;
    }
    if (n.isArray()) {
      for (JsonNode e : n) {
        String s = scalar(e);
        if (s != null) {
          out.add(s);
        }
      }
    } else {
      String s = scalar(n);
      if (s != null) {
        out.add(s);
      }
    }
    return out;
  }

  /** A member whose key equals {@code label} ignoring case (parameter tables), as text. */
  public static String label(JsonNode obj, String label) {
    if (obj == null || !obj.isObject()) {
      return null;
    }
    for (Map.Entry<String, JsonNode> e : obj.properties()) {
      if (e.getKey().strip().equalsIgnoreCase(label)) {
        return scalar(e.getValue());
      }
    }
    return null;
  }

  private static String scalar(JsonNode n) {
    if (n == null || n.isNull() || n.isContainer()) {
      return null;
    }
    if (n.isString()) {
      return TextNormalizer.normalizeToNull(n.stringValue());
    }
    if (n.isNumber()) {
      return n.isIntegralNumber() ? n.bigIntegerValue().toString() : n.decimalValue().toString();
    }
    if (n.isBoolean()) {
      return Boolean.toString(n.booleanValue());
    }
    return TextNormalizer.normalizeToNull(n.asString());
  }
}
