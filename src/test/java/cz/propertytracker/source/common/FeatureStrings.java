package cz.propertytracker.source.common;

import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.SourceAdapter;
import java.util.Locale;

/** Readable one-line forms of {@link BuildingFeatures} for the adapters' fixture tests. */
public final class FeatureStrings {

  private FeatureStrings() {}

  /**
   * {@code heating=DISTRICT/field 'ústřední - dálkové' | insulation=UNKNOWN | reconstructed=YES
   * 2025/field | condition=AFTER_RECONSTRUCTION 'po rekonstrukci' | energy=C}; null parts as "-".
   */
  public static String describe(BuildingFeatures f) {
    if (f == null) {
      return "null";
    }
    String heating =
        f.heating() == null
            ? "-"
            : String.join(" ", f.heating().stream().map(Enum::name).toList())
                + "/"
                + f.heatingEvidence().stored()
                + " '"
                + f.heatingRaw()
                + "'";
    String insulation =
        f.insulation() == null ? "-" : f.insulation() + evidence(f.insulationEvidence());
    String reconstructed =
        f.reconstructed() == null
            ? "-"
            : f.reconstructed()
                + (f.reconstructionYear() == null ? "" : " " + f.reconstructionYear())
                + evidence(f.reconstructionEvidence());
    String condition =
        f.buildingCondition() == null
            ? "-"
            : f.buildingCondition() + " '" + f.buildingConditionRaw() + "'";
    return String.format(
        Locale.ROOT,
        "heating=%s | insulation=%s | reconstructed=%s | condition=%s | energy=%s",
        heating,
        insulation,
        reconstructed,
        condition,
        f.energyClass() == null ? "-" : f.energyClass());
  }

  /**
   * What {@code adapter} re-derives from the detail as the lifecycle stores it (payload,
   * description and title after central redaction), for the reprocessing check.
   */
  public static BuildingFeatures reprocessed(SourceAdapter adapter, ListingDetail d) {
    String payload = d.payloadJson() == null ? null : PiiRedactor.redactJsonObject(d.payloadJson());
    return adapter.buildingFeatures(
        payload, PiiRedactor.redact(d.fields().title()), PiiRedactor.redact(d.descriptionText()));
  }

  private static String evidence(BuildingFeatures.Evidence e) {
    return e == null ? "" : "/" + e.stored();
  }
}
