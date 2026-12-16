package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.common.LandKinds;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A SALE/LAND/MSK partition through the real lifecycle on PostGIS: plots are stored with their
 * type, plot kind and area, go MISSING and REMOVED like houses, wait behind flats and houses in the
 * detail queue, and are not part of the interest set (there is no LAND interest profile).
 */
@CrawlIntegrationTest
class LandLifecycleIT {

  static final String SRC = "landlife";
  static final Partition LAND = new Partition(OfferType.SALE, PropertyType.LAND, "MSK");
  static final Partition FLAT = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  static final Partition HOUSE = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, listing_event, watchlist, crawl_run"
                + " restart identity cascade")
        .update();
    clock.set(Instant.parse("2026-12-10T08:00:00Z"));
  }

  RunSink run(Partition p, CrawlMode mode) {
    clock.advance(Duration.ofMinutes(10));
    return lifecycle.openSink(new CrawlScope(SRC, p, mode, 1, lifecycle.now(), true));
  }

  static ListingSummary.Builder plot(String id) {
    return ListingSummary.builder(id, "https://example.test/detail/" + id, PropertyType.LAND);
  }

  static ListingSummary building(String id, long price) {
    return plot(id)
        .subtype(LandKinds.SUBTYPE_BUILDING)
        .title("Prodej stavebního pozemku 1 081 m²")
        .landAreaM2(new BigDecimal("1081"))
        .locality(new Locality("Vratimov", "Vratimov", "Ostrava-město", "MSK", "73932"))
        .location(new GeoPoint(49.763, 18.313))
        .price(Price.of(price))
        .sellerKind(SellerKind.AGENCY)
        .build();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql("select * from listing where source = :s and external_id = :e")
        .param("s", SRC)
        .param("e", externalId)
        .query()
        .singleRow();
  }

  ListingRef ref(String externalId) {
    Map<String, Object> r = row(externalId);
    return new ListingRef(
        ((Number) r.get("id")).longValue(),
        externalId,
        (String) r.get("url"),
        PropertyType.valueOf((String) r.get("property_type")));
  }

  @Test
  void aPlotIsStoredWithItsTypeKindAndArea() {
    RunSink sink = run(LAND, CrawlMode.FULL);
    sink.accept(building("p1", 3_621_350));
    Map<String, Object> l = row("p1");
    assertThat(l.get("partition_key")).isEqualTo("SALE/LAND/MSK");
    assertThat(l.get("property_type")).isEqualTo("LAND");
    assertThat(l.get("property_subtype")).isEqualTo("stavebni");
    assertThat(((BigDecimal) l.get("land_area_m2"))).isEqualByComparingTo("1081");
    assertThat(l.get("usable_area_m2")).isNull();
    assertThat(l.get("disposition")).isNull();
    assertThat(l.get("status")).isEqualTo("ACTIVE");
    assertThat(l.get("price_czk")).isEqualTo(3_621_350L);
  }

  @Test
  void aDetailWithoutAKindKeepsTheStoredOne() {
    run(LAND, CrawlMode.FULL).accept(building("p1", 100));
    ListingSummary noKind = plot("p1").price(Price.of(100)).build();
    lifecycle.applyDetail(
        ref("p1"),
        new DetailResult.Active(new ListingDetail(noKind, null, null, null, null, null, null)));
    assertThat(row("p1").get("property_subtype")).isEqualTo("stavebni");
    assertThat(row("p1").get("property_type")).isEqualTo("LAND");
  }

  /**
   * RE/MAX: the card title says "zahrady", the detail says "Pro bydlení": it settles on stavebni.
   */
  @Test
  void aListCardNeverOverwritesAPlotsSubtypeButADetailMay() {
    run(LAND, CrawlMode.FULL).accept(plot("p1").subtype(LandKinds.SUBTYPE_OTHER).build());
    assertThat(row("p1").get("property_subtype")).isEqualTo("ostatni");
    lifecycle.applyDetail(
        ref("p1"),
        new DetailResult.Active(
            new ListingDetail(
                plot("p1").subtype(LandKinds.SUBTYPE_BUILDING).build(),
                null,
                null,
                null,
                null,
                null,
                null)));
    assertThat(row("p1").get("property_subtype")).isEqualTo("stavebni");

    run(LAND, CrawlMode.FULL).accept(plot("p1").subtype(LandKinds.SUBTYPE_OTHER).build());
    assertThat(row("p1").get("property_subtype")).isEqualTo("stavebni");

    run(LAND, CrawlMode.FULL).accept(plot("p2").build()); // a card without a kind, then one with
    run(LAND, CrawlMode.FULL).accept(plot("p2").subtype(LandKinds.SUBTYPE_BUILDING).build());
    assertThat(row("p2").get("property_subtype")).isEqualTo("stavebni");
  }

  @Test
  void aPlotGoesMissingThenRemovedLikeAHouse() {
    RunSink first = run(LAND, CrawlMode.FULL);
    first.accept(building("kept", 100));
    first.accept(building("gone", 100));
    lifecycle.markMissing(SRC, LAND, first.scope().runStartedAt());

    RunSink second = run(LAND, CrawlMode.FULL);
    second.accept(building("kept", 100));
    int[] counts = lifecycle.markMissing(SRC, LAND, second.scope().runStartedAt());
    assertThat(counts).containsExactly(1, 1);
    assertThat(row("gone").get("status")).isEqualTo("MISSING");
    assertThat(row("kept").get("status")).isEqualTo("ACTIVE");

    lifecycle.applyDetail(ref("gone"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
    assertThat(row("gone").get("status")).isEqualTo("REMOVED");
    assertThat(row("gone").get("removal_evidence")).isEqualTo("http_404");
  }

  @Test
  void aBezrealitkyInactiveAdvertIsRemovedWithItsEvidenceAndDate() {
    run(LAND, CrawlMode.FULL).accept(building("p1", 100));
    lifecycle.applyDetail(
        ref("p1"),
        new DetailResult.Inactive(LocalDate.of(2026, 12, 1), RemovalEvidence.BEZREALITKY_INACTIVE));
    Map<String, Object> l = row("p1");
    assertThat(l.get("status")).isEqualTo("REMOVED");
    assertThat(l.get("removal_evidence")).isEqualTo("bezrealitky_inactive");
    assertThat(l.get("removed_at")).isNotNull();
    assertThat(
            jdbc.sql("select count(*) from listing_event where kind = 'REMOVED'")
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  List<String> queue(RunSink run, int cap) {
    return lifecycle.detailQueue(SRC, run.scope().runStartedAt(), cap).stream()
        .map(ListingRef::externalId)
        .toList();
  }

  /**
   * Until plots have a use of their own, a day of new plots must not delay flat and house details.
   */
  @Test
  void plotsComeAfterEveryFlatAndHouseInTheDetailQueue() {
    RunSink lands = run(LAND, CrawlMode.FULL);
    // the plots are the newest listings, as on the first day of crawling them
    lands.accept(plot("p1").sourceCreatedAt(Instant.parse("2026-12-09T10:00:00Z")).build());
    lands.accept(plot("p2").sourceCreatedAt(Instant.parse("2026-12-08T10:00:00Z")).build());
    RunSink flats = run(FLAT, CrawlMode.FULL);
    flats.accept(
        ListingSummary.builder("f1", "https://example.test/f1", PropertyType.FLAT)
            .sourceCreatedAt(Instant.parse("2026-11-01T10:00:00Z"))
            .build());
    RunSink houses = run(HOUSE, CrawlMode.FULL);
    houses.accept(
        ListingSummary.builder("h1", "https://example.test/h1", PropertyType.HOUSE)
            .sourceCreatedAt(Instant.parse("2026-10-01T10:00:00Z"))
            .build());
    houses.accept(
        ListingSummary.builder("h2", "https://example.test/h2", PropertyType.HOUSE).build());

    assertThat(queue(houses, 10)).containsExactly("f1", "h1", "h2", "p1", "p2");
    assertThat(queue(houses, 3)).containsExactly("f1", "h1", "h2");
  }

  @Test
  void aMissingPlotKeepsTheMissingPriority() {
    RunSink first = run(LAND, CrawlMode.FULL);
    first.accept(building("gone", 100));
    first.accept(building("kept", 100));
    lifecycle.markMissing(SRC, LAND, first.scope().runStartedAt());
    // "gone" and "kept" were never detail-fetched; the next complete run no longer sees "gone"
    RunSink second = run(LAND, CrawlMode.FULL);
    second.accept(building("kept", 100));
    lifecycle.markMissing(SRC, LAND, second.scope().runStartedAt());
    RunSink flats = run(FLAT, CrawlMode.FULL);
    flats.accept(
        ListingSummary.builder("f1", "https://example.test/f1", PropertyType.FLAT).build());

    assertThat(queue(flats, 10)).containsExactly("gone", "f1", "kept");
  }

  @Test
  void aPlotOfAnotherKindIsNeverInTheInterestSet() {
    run(LAND, CrawlMode.FULL).accept(plot("p1").subtype(LandKinds.SUBTYPE_OTHER).build());
    assertThat(
            jdbc.sql(
                    "select count(*) from v_interest_listings where external_id = 'p1'"
                        + " and source = :s")
                .param("s", SRC)
                .query(Long.class)
                .single())
        .isZero();
  }
}
