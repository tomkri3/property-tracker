package cz.propertytracker.listing;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.interest.InterestProfileSeeder;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Condition;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.UpsertOutcome;
import cz.propertytracker.source.common.SaleOffer;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Lifecycle rules of docs/CONTRACTS.md §3, one test (or more) per rule, on PostGIS. */
@CrawlIntegrationTest
class ListingLifecycleIT {

  static final String SRC = "life";
  static final Partition FLAT = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
  static final Partition HOUSE = new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK");

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;
  @Autowired TestClock clock;
  @Autowired InterestProfileSeeder interestProfiles;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run restart identity cascade")
        .update();
    clock.set(Instant.parse("2026-12-10T08:00:00Z"));
  }

  // --- helpers -------------------------------------------------------------------------------

  /** A new crawl run of the flats partition, starting now. */
  RunSink run(CrawlMode mode) {
    return run(FLAT, mode, true);
  }

  RunSink run(Partition p, CrawlMode mode, boolean activeClearsReserved) {
    clock.advance(Duration.ofMinutes(10));
    return lifecycle.openSink(
        new CrawlScope(SRC, p, mode, 1, lifecycle.now(), activeClearsReserved));
  }

  static ListingSummary.Builder flat(String id) {
    return ListingSummary.builder(id, "https://example.test/detail/" + id, PropertyType.FLAT);
  }

  static ListingSummary full(String id, long price) {
    return flat(id)
        .subtype("Byt")
        .title("Prodej bytu 2+kk 54 m²")
        .disposition("2+kk")
        .usableAreaM2(new BigDecimal("54"))
        .locality(new Locality("Ostrava - Poruba", "Ostrava", "Ostrava-město", "MSK", "70800"))
        .location(new GeoPoint(49.8209, 18.1625))
        .price(Price.of(price))
        .agencyName("RE/MAX Alfa")
        .agencyRef("923-NP00023")
        .sellerKind(SellerKind.AGENCY)
        .sourceCreatedAt(Instant.parse("2026-11-01T10:00:00Z"))
        .build();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql(
            "select *, ST_Y(location::geometry) as lat, ST_X(location::geometry) as lon"
                + " from listing where source = :s and external_id = :e")
        .param("s", SRC)
        .param("e", externalId)
        .query()
        .singleRow();
  }

  long id(String externalId) {
    return ((Number) row(externalId).get("id")).longValue();
  }

  ListingRef ref(String externalId) {
    Map<String, Object> r = row(externalId);
    return new ListingRef(
        ((Number) r.get("id")).longValue(),
        externalId,
        (String) r.get("url"),
        PropertyType.valueOf((String) r.get("property_type")));
  }

  List<Map<String, Object>> prices(String externalId) {
    return jdbc.sql(
            "select price_czk, price_on_request from listing_price where listing_id = :id"
                + " order by observed_at")
        .param("id", id(externalId))
        .query()
        .listOfRows();
  }

  static Instant instant(Object timestamp) {
    return switch (timestamp) {
      case null -> null;
      case java.sql.Timestamp t -> t.toInstant();
      case OffsetDateTime t -> t.toInstant();
      default -> throw new IllegalArgumentException("not a timestamp: " + timestamp);
    };
  }

  void completeFull(Partition p, RunSink sink) {
    lifecycle.markMissing(SRC, p, sink.scope().runStartedAt());
  }

  static ListingDetail detail(ListingSummary fields, Integer floor, Integer total) {
    return new ListingDetail(fields, floor, total, null, null, null, null);
  }

  // --- rule 1 --------------------------------------------------------------------------------

  @Nested
  class Rule1AdapterOutputAndDeduplication {

    @Test
    void sinkDeduplicatesPerRunAndReportsOutcomes() {
      RunSink first = run(CrawlMode.FULL);
      assertThat(first.accept(full("a", 4_500_000))).isEqualTo(UpsertOutcome.NEW);
      assertThat(first.accept(full("a", 4_400_000))).isEqualTo(UpsertOutcome.DUPLICATE_IN_RUN);
      assertThat(row("a").get("price_czk")).isEqualTo(4_500_000L);
      assertThat(first.seen()).isEqualTo(1);
      assertThat(first.duplicates()).isEqualTo(1);

      RunSink second = run(CrawlMode.FULL);
      assertThat(second.accept(full("a", 4_500_000))).isEqualTo(UpsertOutcome.UNCHANGED);
      RunSink third = run(CrawlMode.FULL);
      assertThat(third.accept(full("a", 4_400_000))).isEqualTo(UpsertOutcome.CHANGED);
    }

    @Test
    void nullNeverOverwritesAStoredValue() {
      run(CrawlMode.FULL).accept(full("a", 4_500_000));
      Map<String, Object> before = row("a");

      UpsertOutcome outcome = run(CrawlMode.FULL).accept(flat("a").build());

      Map<String, Object> after = row("a");
      assertThat(outcome).isEqualTo(UpsertOutcome.UNCHANGED);
      for (String column :
          List.of(
              "property_subtype",
              "title",
              "disposition",
              "usable_area_m2",
              "locality_text",
              "city",
              "district",
              "region",
              "postcode",
              "lat",
              "lon",
              "agency_name",
              "agency_ref",
              "seller_kind",
              "price_czk",
              "price_on_request",
              "source_created_at")) {
        assertThat(after.get(column)).as(column).isEqualTo(before.get(column)).isNotNull();
      }
      assertThat(instant(after.get("last_seen_at"))).isAfter(instant(before.get("last_seen_at")));
    }

    @Test
    void unknownSellerKindOrTypeNeverOverwritesAKnownOne() {
      run(CrawlMode.FULL).accept(full("a", 1));
      run(CrawlMode.FULL)
          .accept(
              ListingSummary.builder("a", "https://example.test/detail/a", PropertyType.UNKNOWN)
                  .sellerKind(SellerKind.UNKNOWN)
                  .build());
      assertThat(row("a").get("seller_kind")).isEqualTo("AGENCY");
      assertThat(row("a").get("property_type")).isEqualTo("FLAT");
    }

    /** R1 (bazos): the kind guessed from the list snippet overwrote the detail page's. */
    @Test
    void aListCardSellerKindOnlyFillsAnUnknownOneADetailOverwrites() {
      run(CrawlMode.FULL).accept(flat("a").sellerKind(SellerKind.UNKNOWN).build());
      run(CrawlMode.FULL).accept(flat("a").sellerKind(SellerKind.PRIVATE).build());
      assertThat(row("a").get("seller_kind")).isEqualTo("PRIVATE"); // UNKNOWN filled

      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Active(
              detail(flat("a").sellerKind(SellerKind.AGENCY).build(), null, null)));
      assertThat(row("a").get("seller_kind")).isEqualTo("AGENCY"); // the detail overwrites

      run(CrawlMode.FULL).accept(flat("a").sellerKind(SellerKind.PRIVATE).build());
      assertThat(row("a").get("seller_kind")).isEqualTo("AGENCY"); // the card guess does not

      assertThat(ListingLifecycleService.sellerKind(null, SellerKind.PRIVATE, false))
          .isEqualTo("PRIVATE");
      assertThat(ListingLifecycleService.sellerKind(null, SellerKind.UNKNOWN, false))
          .isEqualTo("UNKNOWN");
      assertThat(ListingLifecycleService.sellerKind("PRIVATE", SellerKind.UNKNOWN, true))
          .isEqualTo("PRIVATE");
      assertThat(ListingLifecycleService.sellerKind("PRIVATE", null, true)).isEqualTo("PRIVATE");
    }

    @Test
    void aPriceRowOnlyWhenThePriceChanges() {
      run(CrawlMode.FULL).accept(full("a", 4_500_000));
      run(CrawlMode.FULL).accept(full("a", 4_500_000));
      run(CrawlMode.FULL).accept(flat("a").build()); // null price: not observed
      assertThat(prices("a")).hasSize(1);
      assertThat(row("a").get("price_czk")).isEqualTo(4_500_000L);

      run(CrawlMode.FULL).accept(full("a", 4_390_000));
      run(CrawlMode.FULL).accept(flat("a").price(Price.onRequest("Cena na vyžádání")).build());
      run(CrawlMode.FULL).accept(flat("a").price(Price.onRequest("Info v RK")).build());

      List<Map<String, Object>> rows = prices("a");
      assertThat(rows).hasSize(3);
      assertThat(rows.get(1).get("price_czk")).isEqualTo(4_390_000L);
      assertThat(rows.get(2).get("price_czk")).isNull();
      assertThat(rows.get(2).get("price_on_request")).isEqualTo(true);
      Map<String, Object> r = row("a");
      assertThat(r.get("price_czk")).isNull();
      assertThat(r.get("price_on_request")).isEqualTo(true);
      assertThat(r.get("price_note")).isEqualTo("Info v RK");
    }

    @Test
    void theFirstObservedPriceIsARowEvenOnAnExistingListing() {
      run(CrawlMode.FULL).accept(flat("a").build());
      assertThat(prices("a")).isEmpty();
      run(CrawlMode.FULL).accept(flat("a").price(Price.onRequest("Dohodou")).build());
      assertThat(prices("a")).hasSize(1);
    }

    @Test
    void aCrawlSetsThePartitionKey() {
      jdbc.sql(
              """
              insert into listing (source, external_id, url, property_type, first_seen_at,
                                   last_seen_at)
              values (:s, 'w', 'https://example.test/w', 'UNKNOWN', :t, :t)
              """)
          .param("s", SRC)
          .param("t", OffsetDateTime.parse("2026-01-01T00:00:00Z"))
          .update();
      run(HOUSE, CrawlMode.FULL, true)
          .accept(
              ListingSummary.builder("w", "https://example.test/w", PropertyType.HOUSE).build());
      assertThat(row("w").get("partition_key")).isEqualTo("SALE/HOUSE/MSK");
      assertThat(row("w").get("property_type")).isEqualTo("HOUSE");
    }

    @Test
    void reservedCardSetsReservedAndAnActiveCardClearsItWhereCardsShowIt() {
      run(CrawlMode.FULL).accept(flat("a").state(ListingState.RESERVED).build());
      assertThat(row("a").get("reserved")).isEqualTo(true);
      assertThat(row("a").get("status")).isEqualTo("ACTIVE");

      // a source whose reservations come from RECONCILE: ACTIVE cards leave the flag alone
      run(FLAT, CrawlMode.FULL, false).accept(flat("a").build());
      assertThat(row("a").get("reserved")).isEqualTo(true);

      run(FLAT, CrawlMode.FULL, true).accept(flat("a").build());
      assertThat(row("a").get("reserved")).isEqualTo(false);
    }

    @Test
    void aSoldCardIsSoldConfirmed() {
      run(CrawlMode.FULL).accept(full("a", 3_000_000));
      RunSink sink = run(CrawlMode.FULL);
      sink.accept(flat("a").state(ListingState.SOLD).build());

      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(r.get("removal_evidence")).isEqualTo(RemovalEvidence.REMAX_SOLD_BADGE);
      assertThat(instant(r.get("removed_at"))).isAfterOrEqualTo(sink.scope().runStartedAt());
      assertThat(r.get("price_czk")).isEqualTo(3_000_000L);
    }

    @Test
    void aNewListingFirstSeenSoldIsInsertedSold() {
      run(CrawlMode.FULL).accept(flat("s").state(ListingState.SOLD).build());
      assertThat(row("s").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(row("s").get("removed_at")).isNotNull();
    }

    @Test
    void anUnstorableSummaryIsCountedNotThrown() {
      RunSink sink = run(CrawlMode.FULL);
      UpsertOutcome outcome =
          sink.accept(flat("huge").usableAreaM2(new BigDecimal("123456789012")).build());
      assertThat(outcome).isEqualTo(UpsertOutcome.UNCHANGED);
      assertThat(sink.errors()).isEqualTo(1);
      assertThat(sink.seen()).isZero();
    }
  }

  // --- rule 2 --------------------------------------------------------------------------------

  @Nested
  class Rule2CanonicalForms {

    @Test
    void locationIsStoredAsMakePointLonLat() {
      run(CrawlMode.FULL).accept(full("a", 1));
      Map<String, Object> r = row("a");
      assertThat(r.get("lat")).isEqualTo(49.8209);
      assertThat(r.get("lon")).isEqualTo(18.1625);
      Integer srid =
          jdbc.sql("select ST_SRID(location::geometry) from listing where external_id = 'a'")
              .query(Integer.class)
              .single();
      assertThat(srid).isEqualTo(4326);
    }

    @Test
    void aSourceDateIsItsPragueMidnight() {
      clock.set(Instant.parse("2026-11-20T08:00:00Z")); // first seen before the source date
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 12, 1), RemovalEvidence.IDNES_INACTIVE_PAGE));
      assertThat(instant(row("a").get("removed_at")))
          .isEqualTo(Instant.parse("2026-11-30T23:00:00Z"));
      Object pragueDate =
          jdbc.sql(
                  "select (removed_at at time zone 'Europe/Prague')::date from listing"
                      + " where external_id = 'a'")
              .query(LocalDate.class)
              .single();
      assertThat(pragueDate).isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    void areasAreStoredWithTwoDecimals() {
      run(CrawlMode.FULL).accept(flat("a").usableAreaM2(new BigDecimal("54.456")).build());
      assertThat(row("a").get("usable_area_m2")).isEqualTo(new BigDecimal("54.46"));
      assertThat(
              run(CrawlMode.FULL).accept(flat("a").usableAreaM2(new BigDecimal("54.46")).build()))
          .isEqualTo(UpsertOutcome.UNCHANGED);
    }
  }

  // --- rule 3 --------------------------------------------------------------------------------

  @Nested
  class Rule3PersonalData {

    @Test
    void theRedactorRunsBeforeStoring() {
      run(CrawlMode.FULL).accept(flat("a").title("Byt 2+kk, volejte 603 123 456").build());
      ListingSummary fields = flat("a").build();
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Active(
              new ListingDetail(
                  fields,
                  null,
                  null,
                  null,
                  "Krásný byt. Kontakt: jan.novak@example.cz nebo +420 777 888 999.",
                  "{\"broker\":\"tel. 603123456\",\"area\":54}",
                  null)));

      assertThat(row("a").get("title")).isEqualTo("Byt 2+kk, volejte [telefon]");
      Map<String, Object> d =
          jdbc.sql(
                  "select description_text, payload::text as payload from listing_detail"
                      + " where listing_id = :id")
              .param("id", id("a"))
              .query()
              .singleRow();
      assertThat((String) d.get("description_text"))
          .isEqualTo("Krásný byt. Kontakt: [e-mail] nebo [telefon].");
      assertThat((String) d.get("payload")).contains("[telefon]").doesNotContain("603123456");
    }

    @Test
    void aPayloadThatIsNotAJsonObjectIsStoredAsEmptyObject() {
      run(CrawlMode.FULL).accept(flat("a").build());
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Active(
              new ListingDetail(flat("a").build(), null, null, null, null, "[1,2]", null)));
      String payload =
          jdbc.sql("select payload::text from listing_detail where listing_id = :id")
              .param("id", id("a"))
              .query(String.class)
              .single();
      assertThat(payload).isEqualTo("{}");
    }
  }

  // --- rule 5 --------------------------------------------------------------------------------

  @Nested
  class Rule5MarkingMissing {

    @Test
    void aCompleteFullRunMarksUnseenListingsMissingAndCounts() {
      RunSink first = run(CrawlMode.FULL);
      first.accept(full("a", 1));
      first.accept(full("b", 1));
      completeFull(FLAT, first);

      RunSink second = run(CrawlMode.FULL);
      second.accept(full("a", 1));
      int[] counts = lifecycle.markMissing(SRC, FLAT, second.scope().runStartedAt());

      assertThat(counts).containsExactly(1, 1);
      assertThat(row("a").get("status")).isEqualTo("ACTIVE");
      assertThat(row("b").get("status")).isEqualTo("MISSING");
      assertThat(row("b").get("missing_since")).isNotNull();
      assertThat(row("b").get("missing_complete_runs")).isEqualTo(1);

      RunSink third = run(CrawlMode.FULL);
      third.accept(full("a", 1));
      lifecycle.markMissing(SRC, FLAT, third.scope().runStartedAt());
      assertThat(row("b").get("missing_complete_runs")).isEqualTo(2);
      assertThat(instant(row("b").get("missing_since")))
          .as("missing_since stays at the first marking")
          .isBefore(third.scope().runStartedAt());
    }

    @Test
    void onlyThePartitionAndSourceOfTheRunAreMarked() {
      run(FLAT, CrawlMode.FULL, true).accept(full("f", 1));
      run(HOUSE, CrawlMode.FULL, true)
          .accept(
              ListingSummary.builder("h", "https://example.test/h", PropertyType.HOUSE).build());
      RunSink flats = run(FLAT, CrawlMode.FULL, true);
      lifecycle.markMissing(SRC, FLAT, flats.scope().runStartedAt());
      lifecycle.markMissing("other-source", HOUSE, flats.scope().runStartedAt());
      assertThat(row("f").get("status")).isEqualTo("MISSING");
      assertThat(row("h").get("status")).isEqualTo("ACTIVE");
    }

    @Test
    void seeingAListingResetsTheCounter() {
      run(CrawlMode.FULL).accept(full("b", 1));
      RunSink r2 = run(CrawlMode.FULL);
      lifecycle.markMissing(SRC, FLAT, r2.scope().runStartedAt());
      assertThat(row("b").get("missing_complete_runs")).isEqualTo(1);
      run(CrawlMode.FULL).accept(full("b", 1));
      assertThat(row("b").get("missing_complete_runs")).isEqualTo(0);
    }
  }

  // --- rule 6 --------------------------------------------------------------------------------

  @Nested
  class Rule6DetailQueue {

    /** The configured profiles (7,000,000 Kč for both types); other test classes change them. */
    @BeforeEach
    void profiles() {
      interestProfiles.seed();
    }

    @AfterEach
    void restoreProfiles() {
      interestProfiles.seed();
    }

    void maxPrice(String type, Long czk) {
      jdbc.sql("update interest_profile set max_price_czk = :max where property_type = :type")
          .param("max", czk, java.sql.Types.BIGINT)
          .param("type", type)
          .update();
    }

    ListingSummary.Builder house(String id) {
      return ListingSummary.builder(id, "https://example.test/detail/" + id, PropertyType.HOUSE);
    }

    Instant day(String date) {
      return Instant.parse(date + "T10:00:00Z");
    }

    List<String> queue(RunSink sourceRun, int cap) {
      return lifecycle.detailQueue(SRC, sourceRun.scope().runStartedAt(), cap).stream()
          .map(ListingRef::externalId)
          .toList();
    }

    @Test
    void partitionsTakeTurnsNewestSourceDateFirstUpToTheCap() {
      RunSink flats = run(FLAT, CrawlMode.FULL, true);
      flats.accept(flat("f-old").sourceCreatedAt(day("2026-11-01")).build());
      flats.accept(flat("f-new").sourceCreatedAt(day("2026-12-01")).build());
      flats.accept(flat("f-undated").build());
      flats.accept(flat("f-mid").sourceCreatedAt(day("2026-11-15")).build());
      // houses are crawled second, so they are first seen later (the live idnes run 1 fetched
      // nothing but houses)
      RunSink houses = run(HOUSE, CrawlMode.FULL, true);
      houses.accept(house("h-old").sourceCreatedAt(day("2026-10-01")).build());
      houses.accept(house("h-undated").build());
      houses.accept(house("h-new").sourceCreatedAt(day("2026-12-05")).build());

      assertThat(queue(flats, 4)).containsExactly("f-new", "h-new", "f-mid", "h-old");
      assertThat(queue(flats, 10))
          .containsExactly("f-new", "h-new", "f-mid", "h-old", "f-old", "h-undated", "f-undated");
    }

    @Test
    void undatedListingsComeLastNewestFirstSeenFirst() {
      RunSink r1 = run(FLAT, CrawlMode.FULL, true);
      r1.accept(flat("undated-1").build());
      r1.accept(flat("dated-old").sourceCreatedAt(day("2025-01-01")).build());
      RunSink r2 = run(FLAT, CrawlMode.FULL, true);
      r2.accept(flat("undated-2").build());

      assertThat(queue(r2, 10)).containsExactly("dated-old", "undated-2", "undated-1");
    }

    @Test
    void missingStillGoesFirstThenPartitionsTakeTurns() {
      run(FLAT, CrawlMode.FULL, true).accept(flat("f-gone").build());
      RunSink h1 = run(HOUSE, CrawlMode.FULL, true);
      h1.accept(house("h-gone").build());
      h1.accept(house("h-a").sourceCreatedAt(day("2026-12-02")).build());
      // the house goes missing first, then the flat
      RunSink h2 = run(HOUSE, CrawlMode.FULL, true);
      h2.accept(house("h-a").build());
      lifecycle.markMissing(SRC, HOUSE, h2.scope().runStartedAt());
      RunSink f2 = run(FLAT, CrawlMode.FULL, true);
      f2.accept(flat("f-a").sourceCreatedAt(day("2026-12-01")).build());
      lifecycle.markMissing(SRC, FLAT, f2.scope().runStartedAt());
      RunSink f3 = run(FLAT, CrawlMode.FULL, true);
      f3.accept(flat("f-b").sourceCreatedAt(day("2026-12-03")).build());

      assertThat(row("h-gone").get("status")).isEqualTo("MISSING");
      assertThat(row("f-gone").get("status")).isEqualTo("MISSING");
      assertThat(queue(f3, 10)).containsExactly("h-gone", "f-gone", "f-b", "h-a", "f-a");
      assertThat(queue(f3, 2)).containsExactly("h-gone", "f-gone");
      assertThat(queue(f3, 4)).containsExactly("h-gone", "f-gone", "f-b", "h-a");
    }

    /** One partition (all dated alike): the order is the same as before the round-robin. */
    @Test
    void missingFirstThenNewThenBackfillUpToTheCap() {
      RunSink old = run(CrawlMode.FULL);
      old.accept(full("backfill", 1));
      old.accept(full("m-old", 1));
      old.accept(full("m-new", 1));
      old.accept(full("fetched", 1));
      lifecycle.applyDetail(
          ref("fetched"), new DetailResult.Active(detail(flat("fetched").build(), 2, 4)));
      // m-old goes missing first, then m-new
      RunSink r2 = run(CrawlMode.FULL);
      r2.accept(full("backfill", 1));
      r2.accept(full("m-new", 1));
      r2.accept(full("fetched", 1));
      lifecycle.markMissing(SRC, FLAT, r2.scope().runStartedAt());
      RunSink r3 = run(CrawlMode.FULL);
      r3.accept(full("backfill", 1));
      r3.accept(full("fetched", 1));
      lifecycle.markMissing(SRC, FLAT, r3.scope().runStartedAt());
      // this source run: two new listings, n2 seen last
      RunSink now = run(CrawlMode.FULL);
      now.accept(full("n1", 1));
      now.accept(full("n2", 1));

      List<String> queue =
          lifecycle.detailQueue(SRC, now.scope().runStartedAt(), 10).stream()
              .map(ListingRef::externalId)
              .toList();
      assertThat(queue).containsExactly("m-old", "m-new", "n2", "n1", "backfill");
      assertThat(lifecycle.detailQueue(SRC, now.scope().runStartedAt(), 3))
          .extracting(ListingRef::externalId)
          .containsExactly("m-old", "m-new", "n2");
      assertThat(lifecycle.detailQueue(SRC, now.scope().runStartedAt(), 0)).isEmpty();
    }

    /** INT (bazos CCR-1): a renewed ad keeps its ID, so only a detail refreshes expires_at. */
    @Test
    void anExpiredListingTheCrawlStillSeesIsQueuedOnceAfterTheNewOnes() {
      RunSink r1 = run(CrawlMode.FULL);
      for (String id : List.of("renewed", "no-header", "unseen", "fresh")) {
        r1.accept(flat(id).build());
        Instant expires = id.equals("fresh") ? day("2027-02-01") : day("2026-12-12");
        lifecycle.applyDetail(
            ref(id), new DetailResult.Active(detail(flat(id).expiresAt(expires).build(), 2, 4)));
      }
      // after the old expiry the crawl still lists all but "unseen", plus a new listing
      clock.set(day("2026-12-13"));
      RunSink r2 = run(CrawlMode.FULL);
      for (String id : List.of("renewed", "no-header", "fresh", "new")) {
        r2.accept(flat(id).build());
      }

      assertThat(queue(r2, 10)).hasSize(3).startsWith("new");
      assertThat(queue(r2, 10)).containsExactlyInAnyOrder("new", "renewed", "no-header");
      assertThat(queue(r2, 1)).containsExactly("new");

      // the detail refreshes expires_at; one without it still counts as the one re-fetch
      lifecycle.applyDetail(
          ref("renewed"),
          new DetailResult.Active(
              detail(flat("renewed").expiresAt(day("2027-02-10")).build(), 2, 4)));
      lifecycle.applyDetail(
          ref("no-header"), new DetailResult.Active(detail(flat("no-header").build(), 2, 4)));
      assertThat(instant(row("renewed").get("expires_at"))).isEqualTo(day("2027-02-10"));
      assertThat(queue(r2, 10)).containsExactly("new");
    }

    /**
     * FEAT: after MISSING, the listings of the interest set (price at most the type's maximum or on
     * request), houses first, newest first; then the rest round-robin; the cap counts them all.
     */
    @Test
    void theInterestSetComesFirstHousesBeforeFlatsThenTheRestTakeTurns() {
      maxPrice("FLAT", 5_000_000L);
      maxPrice("HOUSE", 7_000_000L);
      RunSink old = run(FLAT, CrawlMode.FULL, true);
      old.accept(flat("m").price(Price.of(9_000_000)).build());
      RunSink flats = run(FLAT, CrawlMode.FULL, true);
      lifecycle.markMissing(SRC, FLAT, flats.scope().runStartedAt()); // "m" is MISSING now
      flats.accept(
          flat("f-cheap").price(Price.of(4_000_000)).sourceCreatedAt(day("2026-12-01")).build());
      flats.accept(
          flat("f-dear").price(Price.of(6_000_000)).sourceCreatedAt(day("2026-12-05")).build());
      flats.accept(
          flat("f-onreq")
              .price(Price.onRequest("Cena na vyžádání"))
              .sourceCreatedAt(day("2026-11-20"))
              .build());
      flats.accept(flat("f-unknown").sourceCreatedAt(day("2026-12-06")).build());
      RunSink houses = run(HOUSE, CrawlMode.FULL, true);
      houses.accept(
          house("h-cheap").price(Price.of(6_500_000)).sourceCreatedAt(day("2026-11-01")).build());
      houses.accept(
          house("h-dear").price(Price.of(9_000_000)).sourceCreatedAt(day("2026-12-07")).build());
      houses.accept(
          house("h-new-cheap")
              .price(Price.of(3_000_000))
              .sourceCreatedAt(day("2026-12-03"))
              .build());
      houses.accept(
          house("h-limit").price(Price.of(7_000_000)).sourceCreatedAt(day("2026-10-01")).build());

      assertThat(row("m").get("status")).isEqualTo("MISSING");
      assertThat(queue(houses, 20))
          .containsExactly(
              "m",
              // the interest set: houses newest first, then flats newest first
              "h-new-cheap",
              "h-cheap",
              "h-limit",
              "f-cheap",
              "f-onreq",
              // the rest (above the maximum, or no price seen) round-robin: FLAT, HOUSE, FLAT
              "f-unknown",
              "h-dear",
              "f-dear");
      assertThat(queue(houses, 4)).containsExactly("m", "h-new-cheap", "h-cheap", "h-limit");
    }

    @Test
    void withoutAProfileRowATypeIsNeverOfInterestAndWithoutALimitAllOfItIs() {
      jdbc.sql("delete from interest_profile where property_type = 'HOUSE'").update();
      maxPrice("FLAT", null);
      RunSink houses = run(HOUSE, CrawlMode.FULL, true);
      houses.accept(
          house("h").price(Price.of(1_000_000)).sourceCreatedAt(day("2026-12-09")).build());
      RunSink flats = run(FLAT, CrawlMode.FULL, true);
      flats.accept(
          flat("f-dear").price(Price.of(90_000_000)).sourceCreatedAt(day("2026-11-01")).build());
      flats.accept(flat("f-unknown").sourceCreatedAt(day("2026-11-02")).build());

      assertThat(queue(flats, 10)).containsExactly("f-unknown", "f-dear", "h");
    }

    /** Re-review (FIX-D): a crawled rental was fetched again on every detail run (live: 4995). */
    @Test
    void aListingWhosePageIsNoSaleIsNotQueuedAgain() {
      run(CrawlMode.FULL)
          .accept(
              flat("rental")
                  .price(Price.of(9_000))
                  .expiresAt(Instant.parse("2026-12-10T08:30:00Z"))
                  .build());
      assertThat(queued()).containsExactly("rental");
      assertThat(interest()).isEqualTo(1);

      lifecycle.applyDetail(ref("rental"), SaleOffer.notASale("bazos section /pronajmu/"));

      Map<String, Object> r = row("rental");
      assertThat(r.get("last_detail_status")).isEqualTo("NOT_SALE");
      assertThat(r.get("detail_fetched_at")).isNotNull();
      assertThat(r.get("status")).isEqualTo("ACTIVE");
      assertThat(queued()).isEmpty();
      assertThat(interest()).as("left out of the interest view").isZero();
      // expired and seen again by a crawl: a renewal, but not of a page that is no sale
      clock.set(Instant.parse("2026-12-11T08:00:00Z"));
      run(CrawlMode.FULL).accept(flat("rental").build());
      assertThat(queued()).isEmpty();
    }

    List<String> queued() {
      return lifecycle.detailQueue(SRC, Instant.EPOCH, 10).stream()
          .map(ListingRef::externalId)
          .toList();
    }

    int interest() {
      return jdbc.sql("select count(*) from v_interest_listings").query(Integer.class).single();
    }

    @Test
    void removedSoldAndWatchlistOnlyListingsAreNotQueued() {
      run(CrawlMode.FULL).accept(flat("sold").state(ListingState.SOLD).build());
      jdbc.sql(
              """
              insert into listing (source, external_id, url, property_type, first_seen_at,
                                   last_seen_at)
              values (:s, 'watch', 'https://example.test/w', 'FLAT', now(), now())
              """)
          .param("s", SRC)
          .update();
      assertThat(lifecycle.detailQueue(SRC, Instant.EPOCH, 10)).isEmpty();
    }
  }

  // --- rule 7 --------------------------------------------------------------------------------

  @Nested
  class Rule7DetailResults {

    void makeMissing(String id, int completeRuns) {
      run(CrawlMode.FULL).accept(full(id, 4_000_000));
      for (int i = 0; i < completeRuns; i++) {
        RunSink r = run(CrawlMode.FULL);
        lifecycle.markMissing(SRC, FLAT, r.scope().runStartedAt());
      }
    }

    @Test
    void activeRevivesAMissingListingAndMergesTheDetail() {
      makeMissing("a", 1);
      Instant before = clock.peek();
      ListingSummary fields =
          flat("a").price(Price.of(3_900_000)).disposition("3+1").title("Prodej bytu 3+1").build();
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Active(
              new ListingDetail(
                  fields,
                  3,
                  8,
                  1,
                  "Popis",
                  "{\"k\":1}",
                  "https://example.test/detail/canonical-a")));

      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("ACTIVE");
      assertThat(r.get("missing_since")).isNull();
      assertThat(r.get("missing_complete_runs")).isEqualTo(0);
      assertThat(r.get("disposition")).isEqualTo("3+1");
      assertThat(r.get("price_czk")).isEqualTo(3_900_000L);
      assertThat(r.get("floor_np")).isEqualTo(3);
      assertThat(r.get("floors_total")).isEqualTo(8);
      assertThat(r.get("underground_floors")).isEqualTo(1);
      assertThat(r.get("url")).isEqualTo("https://example.test/detail/canonical-a");
      assertThat(r.get("last_detail_status")).isEqualTo("ACTIVE");
      assertThat(instant(r.get("detail_fetched_at"))).isAfterOrEqualTo(before);
      assertThat(prices("a")).hasSize(2);
      Map<String, Object> d =
          jdbc.sql(
                  "select payload::text as p, description_text from listing_detail where listing_id = :id")
              .param("id", id("a"))
              .query()
              .singleRow();
      assertThat(d.get("p")).isEqualTo("{\"k\": 1}");
      assertThat(d.get("description_text")).isEqualTo("Popis");
    }

    @Test
    void aSecondDetailWithoutPayloadKeepsTheStoredOne() {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Active(
              new ListingDetail(flat("a").build(), null, null, null, "Popis", "{\"k\":1}", null)));
      lifecycle.applyDetail(
          ref("a"), new DetailResult.Active(detail(flat("a").build(), null, null)));
      Map<String, Object> d =
          jdbc.sql(
                  "select payload::text as p, description_text from listing_detail where listing_id = :id")
              .param("id", id("a"))
              .query()
              .singleRow();
      assertThat(d.get("p")).isEqualTo("{\"k\": 1}");
      assertThat(d.get("description_text")).isEqualTo("Popis");
    }

    @Test
    void inactiveRemovesWithTheSourceDate() {
      clock.set(Instant.parse("2026-12-01T08:00:00Z")); // first seen before the source date
      makeMissing("a", 1);
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 12, 5), RemovalEvidence.IDNES_INACTIVE_PAGE));
      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("REMOVED");
      assertThat(instant(r.get("removed_at"))).isEqualTo(Instant.parse("2026-12-04T23:00:00Z"));
      assertThat(r.get("removal_evidence")).isEqualTo(RemovalEvidence.IDNES_INACTIVE_PAGE);
      assertThat(r.get("last_detail_status")).isEqualTo("INACTIVE");
      assertThat(r.get("price_czk")).as("the last asking price stays").isEqualTo(4_000_000L);
    }

    /** R1: a watched listing inactive since before we first saw it had negative days on market. */
    @Test
    void anInactiveDateBeforeTheFirstSightingRemovesAtTheFirstSighting() {
      run(CrawlMode.FULL).accept(full("a", 1));
      Instant firstSeen = instant(row("a").get("first_seen_at"));
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 11, 10), RemovalEvidence.IDNES_INACTIVE_PAGE));
      assertThat(instant(row("a").get("removed_at"))).isEqualTo(firstSeen);
      assertThat(
              jdbc.sql("select days_on_market from v_removed_listings")
                  .query(Integer.class)
                  .single())
          .isZero();
    }

    /** R1: a RE/MAX card first seen with the sold badge counted as sold on that day. */
    @Test
    void aListingFirstSeenSoldIsFlaggedAndLeftOutOfRemovalStatistics() {
      run(CrawlMode.FULL).accept(flat("s").state(ListingState.SOLD).build());
      Map<String, Object> r = row("s");
      assertThat(r.get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(r.get("sold_before_tracking")).isEqualTo(true);
      assertThat(r.get("removed_at")).isEqualTo(r.get("first_seen_at"));
      Map<String, Object> v =
          jdbc.sql(
                  "select removed_at, days_on_market, sold_before_tracking from v_removed_listings")
              .query()
              .singleRow();
      assertThat(v.get("removed_at")).isNull();
      assertThat(v.get("days_on_market")).isNull();
      assertThat(v.get("sold_before_tracking")).isEqualTo(true);
      Map<String, Object> rpt =
          jdbc.sql(
                  "select removed_at, days_on_market, days_listed, sold_before_tracking"
                      + " from v_rpt_listings")
              .query()
              .singleRow();
      assertThat(rpt.get("removed_at")).isNull();
      assertThat(rpt.get("days_on_market")).isNull();
      assertThat(rpt.get("days_listed")).isNull();
      assertThat(rpt.get("sold_before_tracking")).isEqualTo(true);

      // seen sold again: still flagged; seen on the market (relisted): no longer
      run(CrawlMode.FULL).accept(flat("s").state(ListingState.SOLD).build());
      assertThat(row("s").get("sold_before_tracking")).isEqualTo(true);
      run(CrawlMode.FULL).accept(flat("s").build());
      assertThat(row("s").get("sold_before_tracking")).isEqualTo(false);
    }

    @Test
    void aListingSoldAfterWeSawItIsNotFlagged() {
      run(CrawlMode.FULL).accept(full("a", 1));
      run(CrawlMode.FULL).accept(flat("a").state(ListingState.SOLD).build());
      assertThat(row("a").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(row("a").get("sold_before_tracking")).isEqualTo(false);

      run(CrawlMode.FULL).accept(full("b", 1));
      lifecycle.applyDetail(
          ref("b"), new DetailResult.Sold(null, RemovalEvidence.REMAX_SOLD_BADGE));
      assertThat(row("b").get("sold_before_tracking")).isEqualTo(false);
      assertThat(
              jdbc.sql("select count(*) from v_removed_listings where days_on_market is not null")
                  .query(Integer.class)
                  .single())
          .isEqualTo(2);
    }

    @Test
    void aWatchedUrlWhoseFirstDetailIsSoldIsFlagged() {
      jdbc.sql(
              """
              insert into listing (source, external_id, url, property_type, status,
                first_seen_at, last_seen_at)
              values (:s, 'w', 'https://example.test/detail/w', 'UNKNOWN', 'ACTIVE', :t, :t)
              """)
          .param("s", SRC)
          .param("t", OffsetDateTime.ofInstant(clock.peek(), ZoneOffset.UTC))
          .update();
      lifecycle.applyDetail(
          ref("w"), new DetailResult.Sold(null, RemovalEvidence.REMAX_SOLD_BADGE));
      assertThat(row("w").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(row("w").get("sold_before_tracking")).isEqualTo(true);
    }

    /** Re-review (FIX-D): 15 live REMOVED rows had a removal date before their last sighting. */
    @Test
    void aSourceDateBeforeTheLastSightingRemovesAtTheLastSighting() {
      clock.set(Instant.parse("2026-12-01T08:00:00Z"));
      run(CrawlMode.FULL).accept(full("a", 1));
      clock.set(Instant.parse("2026-12-08T08:00:00Z"));
      run(CrawlMode.FULL).accept(full("a", 1)); // still listed on 12-08
      Instant lastSeen = instant(row("a").get("last_seen_at"));

      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 12, 5), RemovalEvidence.IDNES_INACTIVE_PAGE));

      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("REMOVED");
      assertThat(instant(r.get("removed_at"))).isEqualTo(lastSeen);
      assertThat(r.get("removal_evidence")).isEqualTo(RemovalEvidence.IDNES_INACTIVE_PAGE);
      assertThat(r.get("sold_before_tracking")).isEqualTo(false);
    }

    void watchOnly(String id) {
      jdbc.sql(
              """
              insert into listing (source, external_id, url, property_type, status,
                first_seen_at, last_seen_at)
              values (:s, :id, 'https://example.test/detail/' || :id, 'UNKNOWN', 'ACTIVE', :t, :t)
              """)
          .param("s", SRC)
          .param("id", id)
          .param("t", OffsetDateTime.ofInstant(clock.peek(), ZoneOffset.UTC))
          .update();
    }

    /**
     * Re-review (FIX-D): a watched URL whose first detail is inactive or not found was never on the
     * market while tracked, like one first seen sold: flagged, so it stays out of removal-date and
     * time-on-market statistics.
     */
    @Test
    void aWatchedUrlWhoseFirstDetailIsGoneIsFlagged() {
      watchOnly("inactive");
      watchOnly("gone");
      lifecycle.applyDetail(
          ref("inactive"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 11, 2), RemovalEvidence.IDNES_INACTIVE_PAGE));
      lifecycle.applyDetail(ref("gone"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));

      for (String id : List.of("inactive", "gone")) {
        Map<String, Object> r = row(id);
        assertThat(r.get("status")).as(id).isEqualTo("REMOVED");
        assertThat(r.get("sold_before_tracking")).as(id).isEqualTo(true);
        assertThat(instant(r.get("removed_at")))
            .as(id)
            .isAfterOrEqualTo(instant(r.get("first_seen_at")));
      }
      assertThat(
              jdbc.sql(
                      "select count(*) from v_removed_listings"
                          + " where removed_at is null and days_on_market is null")
                  .query(Integer.class)
                  .single())
          .isEqualTo(2);
    }

    /** Re-review (FIX-D): a failed first fetch observed nothing; the first real answer counts. */
    @Test
    void aWatchedUrlWhoseFirstFetchFailedIsFlaggedByItsFirstAnswer() {
      watchOnly("sold");
      watchOnly("gone");
      for (String id : List.of("sold", "gone")) {
        lifecycle.applyDetail(ref(id), new DetailResult.Error("timeout", null));
        assertThat(row(id).get("last_detail_status")).isEqualTo("ERROR");
      }
      lifecycle.applyDetail(
          ref("sold"), new DetailResult.Sold(null, RemovalEvidence.REMAX_SOLD_BADGE));
      lifecycle.applyDetail(ref("gone"), new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
      assertThat(row("sold").get("sold_before_tracking")).isEqualTo(true);
      assertThat(row("gone").get("sold_before_tracking")).isEqualTo(true);
    }

    @Test
    void aWatchedUrlGoneAfterAnActiveDetailIsNotFlagged() {
      watchOnly("w");
      lifecycle.applyDetail(ref("w"), new DetailResult.Active(detail(full("w", 1), 2, 4)));
      lifecycle.applyDetail(ref("w"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
      assertThat(row("w").get("status")).isEqualTo("REMOVED");
      assertThat(row("w").get("sold_before_tracking")).isEqualTo(false);

      // a crawled listing removed at its first detail was on the market (in a list) before
      run(CrawlMode.FULL).accept(full("c", 1));
      lifecycle.applyDetail(ref("c"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
      assertThat(row("c").get("sold_before_tracking")).isEqualTo(false);
    }

    /** Re-review (FIX-D): a page that is no sale is recorded, unlike an Error. */
    @Test
    void aPageThatIsNoSaleIsRecordedAsNotSale() {
      makeMissing("m", 2);
      Instant before = clock.peek();
      lifecycle.applyDetail(ref("m"), SaleOffer.notASale("bazos section /pronajmu/"));
      Map<String, Object> r = row("m");
      assertThat(r.get("last_detail_status")).isEqualTo("NOT_SALE");
      assertThat(instant(r.get("detail_fetched_at"))).isAfterOrEqualTo(before);
      // otherwise like an Error: still missing after two complete runs → absent_2_runs
      assertThat(r.get("status")).isEqualTo("REMOVED");
      assertThat(r.get("removal_evidence")).isEqualTo(RemovalEvidence.ABSENT_2_RUNS);

      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(ref("a"), SaleOffer.notASale("RE/MAX title Pronájem bytu"));
      assertThat(row("a").get("status")).isEqualTo("ACTIVE");
      assertThat(row("a").get("last_detail_status")).isEqualTo("NOT_SALE");
    }

    @Test
    void aNegativeFloorIsNeverStored() {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(ref("a"), new DetailResult.Active(detail(full("a", 1), -2, 5)));
      assertThat(row("a").get("floor_np")).isNull();
      assertThat(row("a").get("floors_total")).isEqualTo(5);
    }

    @Test
    void notFoundRemovesAtMissingSinceElseNow() {
      makeMissing("a", 1);
      Instant missingSince = instant(row("a").get("missing_since"));
      lifecycle.applyDetail(ref("a"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
      assertThat(instant(row("a").get("removed_at"))).isEqualTo(missingSince);
      assertThat(row("a").get("removal_evidence")).isEqualTo(RemovalEvidence.HTTP_404);
      assertThat(row("a").get("last_detail_status")).isEqualTo("NOT_FOUND");

      run(CrawlMode.FULL).accept(full("b", 1));
      Instant before = clock.peek();
      lifecycle.applyDetail(ref("b"), new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
      assertThat(instant(row("b").get("removed_at"))).isAfterOrEqualTo(before);
    }

    @Test
    void removalAtOrAfterExpiryIsExpired() {
      run(CrawlMode.FULL)
          .accept(flat("a").expiresAt(Instant.parse("2026-12-01T00:00:00Z")).build());
      lifecycle.applyDetail(ref("a"), new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
      assertThat(row("a").get("removal_evidence")).isEqualTo(RemovalEvidence.EXPIRED);

      run(CrawlMode.FULL)
          .accept(flat("b").expiresAt(Instant.parse("2027-02-01T00:00:00Z")).build());
      lifecycle.applyDetail(ref("b"), new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
      assertThat(row("b").get("removal_evidence")).isEqualTo(RemovalEvidence.HTTP_410);
    }

    @Test
    void soldIsSoldConfirmedAndNotDowngradedByALaterGone() {
      makeMissing("a", 1);
      Instant missingSince = instant(row("a").get("missing_since"));
      lifecycle.applyDetail(
          ref("a"), new DetailResult.Sold(null, RemovalEvidence.REMAX_SOLD_BADGE));
      assertThat(row("a").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(instant(row("a").get("removed_at"))).isEqualTo(missingSince);
      assertThat(row("a").get("last_detail_status")).isEqualTo("SOLD");

      lifecycle.applyDetail(ref("a"), new DetailResult.NotFound(410, RemovalEvidence.HTTP_410));
      assertThat(row("a").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(row("a").get("removal_evidence")).isEqualTo(RemovalEvidence.REMAX_SOLD_BADGE);
      assertThat(row("a").get("last_detail_status")).isEqualTo("NOT_FOUND");
    }

    @Test
    void errorChangesNothingButTheDetailStatus() {
      makeMissing("a", 1);
      Map<String, Object> before = row("a");
      lifecycle.applyDetail(ref("a"), new DetailResult.Error("timeout", null));
      Map<String, Object> after = row("a");
      assertThat(after.get("status")).isEqualTo("MISSING");
      assertThat(after.get("detail_fetched_at")).isEqualTo(before.get("detail_fetched_at"));
      assertThat(after.get("last_detail_status")).isEqualTo("ERROR");
    }

    @Test
    void errorAfterTwoCompleteRunsRemovesWithAbsent2Runs() {
      makeMissing("a", 2);
      Instant missingSince = instant(row("a").get("missing_since"));
      assertThat(row("a").get("missing_complete_runs")).isEqualTo(2);
      lifecycle.applyDetail(ref("a"), new DetailResult.Error("HTTP 500", 500));
      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("REMOVED");
      assertThat(r.get("removal_evidence")).isEqualTo(RemovalEvidence.ABSENT_2_RUNS);
      assertThat(instant(r.get("removed_at"))).isEqualTo(missingSince);
    }

    @Test
    void aBetterRemovalEvidenceReplacesAbsent2Runs() {
      clock.set(Instant.parse("2026-11-20T08:00:00Z")); // first seen before the source date
      makeMissing("a", 2);
      lifecycle.applyDetail(ref("a"), new DetailResult.Error("HTTP 500", 500));
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Inactive(
              LocalDate.of(2026, 12, 2), RemovalEvidence.IDNES_INACTIVE_PAGE));
      assertThat(row("a").get("removal_evidence")).isEqualTo(RemovalEvidence.IDNES_INACTIVE_PAGE);
      assertThat(instant(row("a").get("removed_at")))
          .isEqualTo(Instant.parse("2026-12-01T23:00:00Z"));
    }

    @Test
    void aDetailOfAnotherListingIsAnError() {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(ref("a"), new DetailResult.Active(detail(flat("zzz").build(), 1, 1)));
      assertThat(row("a").get("last_detail_status")).isEqualTo("ERROR");
      assertThat(row("a").get("floor_np")).isNull();
    }
  }

  // --- rule 8 --------------------------------------------------------------------------------

  @Nested
  class Rule8SeenAgain {

    @Test
    void missingSeenAgainIsActive() {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.markMissing(SRC, FLAT, run(CrawlMode.FULL).scope().runStartedAt());
      assertThat(row("a").get("status")).isEqualTo("MISSING");
      assertThat(run(CrawlMode.FULL).accept(full("a", 1))).isEqualTo(UpsertOutcome.CHANGED);
      assertThat(row("a").get("status")).isEqualTo("ACTIVE");
      assertThat(row("a").get("missing_since")).isNull();
      assertThat(row("a").get("relist_count")).isEqualTo(0);
    }

    @Test
    void removedOrSoldSeenAgainIsARelist() {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(ref("a"), new DetailResult.NotFound(404, RemovalEvidence.HTTP_404));
      run(CrawlMode.FULL).accept(full("a", 1));
      Map<String, Object> r = row("a");
      assertThat(r.get("status")).isEqualTo("ACTIVE");
      assertThat(r.get("relist_count")).isEqualTo(1);
      assertThat(r.get("removed_at")).isNull();
      assertThat(r.get("removal_evidence")).isNull();

      run(CrawlMode.FULL).accept(flat("a").state(ListingState.SOLD).build());
      run(CrawlMode.FULL).accept(flat("a").state(ListingState.RESERVED).build());
      assertThat(row("a").get("status")).isEqualTo("ACTIVE");
      assertThat(row("a").get("relist_count")).isEqualTo(2);
      assertThat(row("a").get("reserved")).isEqualTo(true);
    }
  }

  // --- rule 9 --------------------------------------------------------------------------------

  @Nested
  class Rule9Reconcile {

    /** The crawl_run row the runner writes for a COMPLETE FULL run of this sink. */
    void completeFullRun(RunSink sink) {
      jdbc.sql(
              """
              insert into crawl_run (source, partition, kind, mode, started_at, finished_at,
                status)
              values (:source, :partition, 'FULL', 'FULL', :start, :start, 'COMPLETE')
              """)
          .param("source", SRC)
          .param("partition", sink.scope().partition().key())
          .param("start", OffsetDateTime.ofInstant(sink.scope().runStartedAt(), ZoneOffset.UTC))
          .update();
    }

    @Test
    void reconcileSetsReservedOnUnseenAndClearsOnSeenNeverMissing() {
      RunSink full = run(FLAT, CrawlMode.FULL, false);
      full.accept(full("seen", 1));
      full.accept(full("hidden", 1));
      completeFullRun(full);
      jdbc.sql("update listing set reserved = true where external_id = 'seen'").update();

      RunSink reconcile = run(FLAT, CrawlMode.RECONCILE, false);
      reconcile.accept(full("seen", 1));
      int[] counts = lifecycle.reconcileReserved(SRC, FLAT, reconcile.scope().runStartedAt());

      assertThat(counts).containsExactly(1, 1);
      assertThat(row("hidden").get("reserved")).isEqualTo(true);
      assertThat(row("hidden").get("status")).isEqualTo("ACTIVE");
      assertThat(row("seen").get("reserved")).isEqualTo(false);
    }

    /** R1: a listing the latest COMPLETE FULL run did not see was withdrawn, not reserved. */
    @Test
    void onlyListingsSeenInTheLatestCompleteFullRunBecomeReserved() {
      RunSink first = run(FLAT, CrawlMode.FULL, false);
      first.accept(full("kept", 1));
      first.accept(full("withdrawn", 1));
      completeFullRun(first);
      RunSink second = run(FLAT, CrawlMode.FULL, false);
      second.accept(full("kept", 1));
      completeFullRun(second);
      completeFull(FLAT, second); // "withdrawn" is MISSING now ...
      lifecycle.applyDetail( // ... until its page, still up, says ACTIVE
          ref("withdrawn"), new DetailResult.Active(detail(full("withdrawn", 1), null, null)));
      assertThat(row("withdrawn").get("status")).isEqualTo("ACTIVE");

      RunSink reconcile = run(FLAT, CrawlMode.RECONCILE, false);
      int[] counts = lifecycle.reconcileReserved(SRC, FLAT, reconcile.scope().runStartedAt());

      assertThat(counts).containsExactly(1, 0);
      assertThat(row("kept").get("reserved")).isEqualTo(true);
      assertThat(row("withdrawn").get("reserved")).isEqualTo(false);
    }

    @Test
    void withoutACompleteFullRunNothingBecomesReserved() {
      run(FLAT, CrawlMode.FULL, false).accept(full("a", 1)); // a PARTIAL run: no crawl_run row
      RunSink reconcile = run(FLAT, CrawlMode.RECONCILE, false);
      assertThat(lifecycle.reconcileReserved(SRC, FLAT, reconcile.scope().runStartedAt()))
          .containsExactly(0, 0);
      assertThat(row("a").get("reserved")).isEqualTo(false);
    }
  }

  // --- rule 10 -------------------------------------------------------------------------------

  @Nested
  class Rule10WatchlistOnly {

    @Test
    void aListingWithoutPartitionIsNeverMarkedMissing() {
      jdbc.sql(
              """
              insert into listing (source, external_id, url, property_type, first_seen_at,
                                   last_seen_at)
              values (:s, 'w', 'https://example.test/w', 'FLAT', :t, :t)
              """)
          .param("s", SRC)
          .param("t", OffsetDateTime.parse("2026-01-01T00:00:00Z"))
          .update();
      RunSink r = run(CrawlMode.FULL);
      lifecycle.markMissing(SRC, FLAT, r.scope().runStartedAt());
      lifecycle.markMissing(SRC, FLAT, run(CrawlMode.FULL).scope().runStartedAt());
      assertThat(row("w").get("status")).isEqualTo("ACTIVE");
      assertThat(row("w").get("missing_complete_runs")).isEqualTo(0);
    }
  }

  // --- rule 11 -------------------------------------------------------------------------------

  @Nested
  class Rule11TopFloor {

    String topFloorAfter(String id, PropertyType type, Integer floor, Integer total) {
      run(CrawlMode.FULL)
          .accept(ListingSummary.builder(id, "https://example.test/" + id, type).build());
      lifecycle.applyDetail(
          ref(id),
          new DetailResult.Active(
              detail(
                  ListingSummary.builder(id, "https://example.test/" + id, type).build(),
                  floor,
                  total)));
      Map<String, Object> r = row(id);
      return r.get("top_floor") + "/" + r.get("top_floor_evidence");
    }

    @Test
    void computedWhenADetailIsApplied() {
      assertThat(topFloorAfter("top", PropertyType.FLAT, 8, 8)).isEqualTo("YES/fields");
      assertThat(topFloorAfter("low", PropertyType.FLAT, 3, 8)).isEqualTo("NO/fields");
      assertThat(topFloorAfter("odd", PropertyType.FLAT, 9, 8)).isEqualTo("UNKNOWN/inconsistent");
      assertThat(topFloorAfter("half", PropertyType.FLAT, 3, null)).isEqualTo("UNKNOWN/null");
      assertThat(topFloorAfter("house", PropertyType.HOUSE, 2, 2)).isEqualTo("null/null");
    }

    @Test
    void floorsKnownFromAnEarlierDetailCount() {
      topFloorAfter("a", PropertyType.FLAT, 4, null);
      lifecycle.applyDetail(ref("a"), new DetailResult.Active(detail(flat("a").build(), null, 4)));
      assertThat(row("a").get("top_floor")).isEqualTo("YES");
    }

    @Test
    void notComputedByACrawl() {
      run(CrawlMode.FULL).accept(full("a", 1));
      assertThat(row("a").get("top_floor")).isNull();
    }
  }

  // --- rule 12 (FEAT) ------------------------------------------------------------------------

  @Nested
  class Rule12BuildingFeatures {

    static BuildingFeatures.Builder features() {
      return BuildingFeatures.builder();
    }

    void apply(String id, BuildingFeatures f) {
      lifecycle.applyDetail(
          ref(id), new DetailResult.Active(detail(flat(id).build(), null, null).withFeatures(f)));
    }

    String state(String id) throws SQLException {
      Map<String, Object> r = row(id);
      Array heating = (Array) r.get("heating");
      return String.join(
          " ",
          "heating="
              + (heating == null ? null : String.join(",", (String[]) heating.getArray()))
              + "/"
              + r.get("heating_evidence")
              + "/"
              + r.get("heating_raw"),
          "insulation=" + r.get("insulation") + "/" + r.get("insulation_evidence"),
          "reconstructed="
              + r.get("reconstructed")
              + "/"
              + r.get("reconstruction_year")
              + "/"
              + r.get("reconstruction_evidence"),
          "condition=" + r.get("building_condition") + "/" + r.get("building_condition_raw"),
          "energy=" + r.get("energy_class"));
    }

    @Test
    void storedWhenADetailIsAppliedAndNotTouchedByACrawl() throws SQLException {
      run(CrawlMode.FULL).accept(full("a", 1));
      assertThat(state("a"))
          .isEqualTo(
              "heating=null/null/null insulation=null/null reconstructed=null/null/null"
                  + " condition=null/null energy=null");
      apply(
          "a",
          features()
              .heating(
                  EnumSet.of(Heating.GAS, Heating.SOLID_FUEL), "ústřední - plynové", Evidence.FIELD)
              .insulation(Answer.YES, Evidence.TEXT)
              .reconstructed(Answer.YES, 2019, Evidence.FIELD)
              .condition(Condition.AFTER_RECONSTRUCTION, "po rekonstrukci")
              .energyClass("C")
              .build());
      String stored =
          "heating=GAS,SOLID_FUEL/field/ústřední - plynové insulation=YES/text"
              + " reconstructed=YES/2019/field condition=AFTER_RECONSTRUCTION/po rekonstrukci"
              + " energy=C";
      assertThat(state("a")).isEqualTo(stored);
      run(CrawlMode.FULL).accept(full("a", 2));
      assertThat(state("a")).isEqualTo(stored);
    }

    @Test
    void nullNeverOverwritesAndUnknownOnlyFillsANull() throws SQLException {
      run(CrawlMode.FULL).accept(full("a", 1));
      apply(
          "a",
          features()
              .heating(EnumSet.of(Heating.HEAT_PUMP), "tepelné čerpadlo", Evidence.TEXT)
              .insulation(Answer.NO, Evidence.TEXT)
              .reconstructed(Answer.YES, 2010, Evidence.TEXT)
              .energyClass("G")
              .build());
      // a detail without features, then one that read nothing
      lifecycle.applyDetail(ref("a"), new DetailResult.Active(detail(flat("a").build(), 2, 4)));
      apply(
          "a",
          features()
              .insulation(Answer.UNKNOWN, null)
              .reconstructed(Answer.UNKNOWN, null, null)
              .build());
      assertThat(state("a"))
          .isEqualTo(
              "heating=HEAT_PUMP/text/tepelné čerpadlo insulation=NO/text"
                  + " reconstructed=YES/2010/text condition=null/null energy=G");

      run(CrawlMode.FULL).accept(full("b", 1));
      apply(
          "b",
          features()
              .insulation(Answer.UNKNOWN, null)
              .reconstructed(Answer.UNKNOWN, null, null)
              .build());
      assertThat(state("b"))
          .isEqualTo(
              "heating=null/null/null insulation=UNKNOWN/null reconstructed=UNKNOWN/null/null"
                  + " condition=null/null energy=null");
    }

    @Test
    void fieldEvidenceBeatsTextEvidence() throws SQLException {
      run(CrawlMode.FULL).accept(full("a", 1));
      apply(
          "a",
          features()
              .heating(EnumSet.of(Heating.DISTRICT), "ústřední - dálkové", Evidence.FIELD)
              .reconstructed(Answer.NO, null, Evidence.FIELD)
              .insulation(Answer.YES, Evidence.TEXT)
              .build());
      // text never replaces a field value; a field value replaces a text value
      apply(
          "a",
          features()
              .heating(EnumSet.of(Heating.GAS), "plynový kotel", Evidence.TEXT)
              .reconstructed(Answer.YES, 2015, Evidence.TEXT)
              .insulation(Answer.NO, Evidence.FIELD)
              .build());
      assertThat(state("a"))
          .isEqualTo(
              "heating=DISTRICT/field/ústřední - dálkové insulation=NO/field"
                  + " reconstructed=NO/null/field condition=null/null energy=null");
      // a newer field value wins
      apply("a", features().reconstructed(Answer.YES, null, Evidence.FIELD).build());
      // and a text year fills a field YES without one
      apply("a", features().reconstructed(Answer.YES, 2021, Evidence.TEXT).build());
      assertThat(state("a")).contains("reconstructed=YES/2021/field");
    }

    @Test
    void rawValuesAreRedacted() throws SQLException {
      run(CrawlMode.FULL).accept(full("a", 1));
      apply(
          "a",
          features()
              .heating(EnumSet.of(Heating.OTHER), "jiné, info 777 123 456", Evidence.FIELD)
              .condition(Condition.OTHER, "dotaz na info@example.invalid")
              .build());
      Map<String, Object> r = row("a");
      assertThat((String) r.get("heating_raw")).doesNotContain("777").contains("[telefon]");
      assertThat((String) r.get("building_condition_raw")).doesNotContain("@").contains("[e-mail]");
    }

    @Test
    void aSoldDetailStoresItsFeaturesToo() throws SQLException {
      run(CrawlMode.FULL).accept(full("a", 1));
      lifecycle.applyDetail(
          ref("a"),
          new DetailResult.Sold(
              detail(flat("a").build(), null, null)
                  .withFeatures(features().energyClass("B").build()),
              RemovalEvidence.REMAX_SOLD_BADGE));
      assertThat(row("a").get("status")).isEqualTo("SOLD_CONFIRMED");
      assertThat(row("a").get("energy_class")).isEqualTo("B");
    }
  }
}
