package cz.propertytracker.source.sreality;

import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import cz.propertytracker.source.common.PayloadFields;
import tools.jackson.databind.JsonNode;

/**
 * Building features of a sreality detail, from the payload's {@code params} (codebook names) and
 * the title and description: {@code heating_set} and {@code heating_source_set} (heating, e.g.
 * "Tepelné čerpadlo"), {@code heating_element_set} ("Podlahové vytápění": counted only when it
 * names a source, e.g. "Přímotopy"), {@code building_condition} ("Novostavba"), {@code
 * reconstruction_year}, the energy class ({@code energy_class}, else {@code
 * energy_efficiency_rating_cb} "B - Velmi úsporná") and {@code low_energy} (true = insulated,
 * evidence {@code field}).
 */
final class SrealityFeatures {

  private SrealityFeatures() {}

  static BuildingFeatures fromPayload(String payloadJson, String title, String description) {
    JsonNode root = PayloadFields.parse(payloadJson);
    JsonNode params = PayloadFields.object(root, "params");
    BuildingFeatureExtractor.Fields f = new BuildingFeatureExtractor.Fields();
    PayloadFields.texts(params, "heating_set").forEach(f::heating);
    PayloadFields.texts(params, "heating_source_set").forEach(f::heating);
    PayloadFields.texts(params, "heating_element_set").forEach(f::heatingHint);
    f.condition(PayloadFields.text(params, "building_condition"));
    f.reconstruction(PayloadFields.text(params, "reconstruction_year"));
    String energy = PayloadFields.text(root, "energy_class");
    f.energyClass(
        energy != null ? energy : PayloadFields.text(params, "energy_efficiency_rating_cb"));
    if ("true".equals(PayloadFields.text(params, "low_energy"))) {
      f.insulation(Answer.YES);
    }
    return BuildingFeatureExtractor.extract(f, title, description);
  }
}
