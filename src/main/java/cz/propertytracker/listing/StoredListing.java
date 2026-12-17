package cz.propertytracker.listing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * One {@code listing} row as the lifecycle reads and writes it. Mutable on purpose: the service
 * loads a row (locked), applies the rules, compares with a {@link #copy()} and writes it back.
 * Status and enum-like columns hold their SQL text.
 */
final class StoredListing {

  Long id;
  String source;
  String externalId;
  String url;
  String partitionKey;
  String propertyType;
  String propertySubtype;
  String title;
  String disposition;
  Integer floorNp;
  Integer floorsTotal;
  Integer undergroundFloors;
  String topFloor;
  String topFloorEvidence;
  BigDecimal usableAreaM2;
  BigDecimal landAreaM2;
  String localityText;
  String city;
  String district;
  String region;
  String postcode;
  Double lat;
  Double lon;
  String agencyName;
  String agencyRef;
  String sellerKind;
  String sellerGroupHash;
  Long priceCzk;
  boolean priceOnRequest;
  String priceNote;
  String status;
  boolean reserved;
  Instant firstSeenAt;
  Instant lastSeenAt;
  Instant missingSince;
  int missingCompleteRuns;
  Instant removedAt;
  String removalEvidence;
  Instant sourceCreatedAt;
  Instant expiresAt;
  Instant detailFetchedAt;
  String lastDetailStatus;
  int relistCount;
  List<String> heating;
  String heatingRaw;
  String heatingEvidence;
  String insulation;
  String insulationEvidence;
  String reconstructed;
  Integer reconstructionYear;
  String reconstructionEvidence;
  String buildingCondition;
  String buildingConditionRaw;
  String energyClass;
  String energyClassEvidence;
  boolean soldBeforeTracking;

  StoredListing copy() {
    StoredListing c = new StoredListing();
    c.id = id;
    c.source = source;
    c.externalId = externalId;
    c.url = url;
    c.partitionKey = partitionKey;
    c.propertyType = propertyType;
    c.propertySubtype = propertySubtype;
    c.title = title;
    c.disposition = disposition;
    c.floorNp = floorNp;
    c.floorsTotal = floorsTotal;
    c.undergroundFloors = undergroundFloors;
    c.topFloor = topFloor;
    c.topFloorEvidence = topFloorEvidence;
    c.usableAreaM2 = usableAreaM2;
    c.landAreaM2 = landAreaM2;
    c.localityText = localityText;
    c.city = city;
    c.district = district;
    c.region = region;
    c.postcode = postcode;
    c.lat = lat;
    c.lon = lon;
    c.agencyName = agencyName;
    c.agencyRef = agencyRef;
    c.sellerKind = sellerKind;
    c.sellerGroupHash = sellerGroupHash;
    c.priceCzk = priceCzk;
    c.priceOnRequest = priceOnRequest;
    c.priceNote = priceNote;
    c.status = status;
    c.reserved = reserved;
    c.firstSeenAt = firstSeenAt;
    c.lastSeenAt = lastSeenAt;
    c.missingSince = missingSince;
    c.missingCompleteRuns = missingCompleteRuns;
    c.removedAt = removedAt;
    c.removalEvidence = removalEvidence;
    c.sourceCreatedAt = sourceCreatedAt;
    c.expiresAt = expiresAt;
    c.detailFetchedAt = detailFetchedAt;
    c.lastDetailStatus = lastDetailStatus;
    c.relistCount = relistCount;
    c.heating = heating;
    c.heatingRaw = heatingRaw;
    c.heatingEvidence = heatingEvidence;
    c.insulation = insulation;
    c.insulationEvidence = insulationEvidence;
    c.reconstructed = reconstructed;
    c.reconstructionYear = reconstructionYear;
    c.reconstructionEvidence = reconstructionEvidence;
    c.buildingCondition = buildingCondition;
    c.buildingConditionRaw = buildingConditionRaw;
    c.energyClass = energyClass;
    c.energyClassEvidence = energyClassEvidence;
    c.soldBeforeTracking = soldBeforeTracking;
    return c;
  }

  /** The building feature columns (rule 12). */
  List<Object> featureValues() {
    return Arrays.asList(
        heating,
        heatingRaw,
        heatingEvidence,
        insulation,
        insulationEvidence,
        reconstructed,
        reconstructionYear,
        reconstructionEvidence,
        buildingCondition,
        buildingConditionRaw,
        energyClass,
        energyClassEvidence);
  }

  /**
   * The values that make a listing "changed" for {@code UpsertOutcome.CHANGED}: everything except
   * the bookkeeping columns ({@code partition_key}, {@code last_seen_at}, {@code
   * missing_complete_runs}, detail fetch time and status).
   */
  List<Object> observedValues() {
    return Arrays.asList(
        url,
        propertyType,
        propertySubtype,
        title,
        disposition,
        floorNp,
        floorsTotal,
        undergroundFloors,
        topFloor,
        topFloorEvidence,
        usableAreaM2,
        landAreaM2,
        localityText,
        city,
        district,
        region,
        postcode,
        lat,
        lon,
        agencyName,
        agencyRef,
        sellerKind,
        sellerGroupHash,
        priceCzk,
        priceOnRequest,
        priceNote,
        status,
        reserved,
        missingSince,
        removedAt,
        removalEvidence,
        sourceCreatedAt,
        expiresAt,
        relistCount,
        heating,
        heatingRaw,
        heatingEvidence,
        insulation,
        insulationEvidence,
        reconstructed,
        reconstructionYear,
        reconstructionEvidence,
        buildingCondition,
        buildingConditionRaw,
        energyClass,
        energyClassEvidence,
        soldBeforeTracking);
  }
}
