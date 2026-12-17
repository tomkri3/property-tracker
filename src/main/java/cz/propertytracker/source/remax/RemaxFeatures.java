package cz.propertytracker.source.remax;

import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import cz.propertytracker.source.common.PayloadFields;
import tools.jackson.databind.JsonNode;

/**
 * Building features of a RE/MAX detail, from the payload's parameter table ({@code params}, the
 * {@code pd-detail-info} rows) and the title and description: "Stav objektu" (condition, e.g.
 * "Velmi dobrý") and "Energetická náročnost budovy" (e.g. "C") are on the saved pages; "Topení" /
 * "Vytápění" and "Rok rekonstrukce" are read when present (not on the saved pages). "Plyn"
 * ("Plynovod") is the gas connection, not heating, and is not read. Insulation comes from the text
 * only.
 */
final class RemaxFeatures {

  private RemaxFeatures() {}

  static BuildingFeatures fromPayload(String payloadJson, String title, String description) {
    JsonNode params = PayloadFields.object(PayloadFields.parse(payloadJson), "params");
    BuildingFeatureExtractor.Fields f =
        new BuildingFeatureExtractor.Fields()
            .heating(PayloadFields.label(params, "Topení"))
            .heating(PayloadFields.label(params, "Vytápění"))
            .condition(PayloadFields.label(params, "Stav objektu"))
            .reconstruction(PayloadFields.label(params, "Rok rekonstrukce"))
            .energyClass(PayloadFields.label(params, "Energetická náročnost budovy"));
    return BuildingFeatureExtractor.extract(f, title, description);
  }
}
