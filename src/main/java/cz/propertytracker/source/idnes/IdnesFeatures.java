package cz.propertytracker.source.idnes;

import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import cz.propertytracker.source.common.PayloadFields;
import tools.jackson.databind.JsonNode;

/**
 * Building features of an idnes detail, from the payload's parameter table ({@code params}, the
 * {@code .b-definition-columns} rows) and the title and description. Fields (labels as on the
 * page): "Topení" (heating, e.g. "ústřední - dálkové"), "Stav budovy" (condition, e.g. "po
 * rekonstrukci"), "Stav bytu" (the flat's own condition, e.g. "před rekonstrukcí"), "Rekonstrukce"
 * (a year, e.g. "2025") and "PENB" (e.g. "C (vyhl. č. 148/2007 Sb.)"). Insulation comes from the
 * text only.
 */
final class IdnesFeatures {

  private IdnesFeatures() {}

  static BuildingFeatures fromPayload(String payloadJson, String title, String description) {
    JsonNode params = PayloadFields.object(PayloadFields.parse(payloadJson), "params");
    BuildingFeatureExtractor.Fields f =
        new BuildingFeatureExtractor.Fields()
            .heating(PayloadFields.label(params, "Topení"))
            .condition(PayloadFields.label(params, "Stav budovy"))
            .unitCondition(PayloadFields.label(params, "Stav bytu"))
            .reconstruction(PayloadFields.label(params, "Rekonstrukce"))
            .energyClass(PayloadFields.label(params, "PENB"));
    return BuildingFeatureExtractor.extract(f, title, description);
  }
}
