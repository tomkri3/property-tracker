package cz.propertytracker.source.bezrealitky;

import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.common.BuildingFeatureExtractor;
import cz.propertytracker.source.common.PayloadFields;
import tools.jackson.databind.JsonNode;

/**
 * Building features of a bezrealitky detail, from the {@code Advert} fields the payload keeps and
 * the title and description: {@code heating} (a value or a list), {@code condition} (an enum such
 * as {@code VERY_GOOD}), {@code reconstruction} (a year, a word or a flag), {@code penb} (the class
 * letter) and {@code lowEnergy} (true = insulated, evidence {@code field}). The saved pages have
 * {@code condition} and {@code penb} but {@code heating} and {@code reconstruction} null, so their
 * values are mapped by keyword (Czech or English) and an unknown heating value is OTHER.
 */
final class BezrealitkyFeatures {

  private BezrealitkyFeatures() {}

  static BuildingFeatures fromPayload(String payloadJson, String title, String description) {
    JsonNode p = PayloadFields.parse(payloadJson);
    BuildingFeatureExtractor.Fields f = new BuildingFeatureExtractor.Fields();
    PayloadFields.texts(p, "heating").forEach(f::heating);
    PayloadFields.texts(p, "reconstruction").forEach(f::reconstruction);
    f.condition(PayloadFields.text(p, "condition"));
    f.energyClass(PayloadFields.text(p, "penb"));
    if ("true".equals(PayloadFields.text(p, "lowEnergy"))) {
      f.insulation(Answer.YES);
    }
    return BuildingFeatureExtractor.extract(f, title, description);
  }
}
