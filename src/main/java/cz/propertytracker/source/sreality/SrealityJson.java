package cz.propertytracker.source.sreality;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The one JSON mapper of the sreality package (Jackson 3, strict JSON as the API sends it). */
final class SrealityJson {

  static final JsonMapper MAPPER = JsonMapper.shared();

  private SrealityJson() {}

  /** The JSON object in {@code text}, or null if it is not valid JSON or not an object. */
  static JsonNode object(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    try {
      JsonNode node = MAPPER.readTree(text);
      return node != null && node.isObject() ? node : null;
    } catch (JacksonException e) {
      return null;
    }
  }

  static ObjectNode newObject() {
    return MAPPER.createObjectNode();
  }

  static String write(JsonNode node) {
    return MAPPER.writeValueAsString(node);
  }
}
