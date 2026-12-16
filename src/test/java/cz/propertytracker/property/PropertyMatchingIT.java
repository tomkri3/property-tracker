package cz.propertytracker.property;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.crawl.testing.TestClock;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.watchlist.TestListings;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link PropertyMatchingService} on PostGIS: the rules end to end (with geography {@code
 * ST_DWithin}), evidence, the chaining guard, same-source relists and the relist window,
 * determinism, the rebuild hook, the admin endpoint and the hook after a crawl.
 */
@CrawlIntegrationTest
class PropertyMatchingIT {

  static final double LAT = 49.8209;
  static final double LON = 18.2625;

  /** About {@code metres} north of {@link #LAT}. */
  static double north(double metres) {
    return LAT + metres / 111_195.0;
  }

  @Autowired JdbcClient jdbc;
  @Autowired PropertyMatchingService matching;
  @Autowired CrawlRunner runner;
  @Autowired TestClock clock;
  @Autowired javax.sql.DataSource dataSource;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  @LocalServerPort int port;

  TestListings db;
  int seq;

  @BeforeEach
  void clean() {
    seq = 0;
    db = new TestListings(jdbc);
    db.truncate();
    jdbc.sql("delete from property").update();
    fake.reset();
  }

  long pid(long listingId) {
    return jdbc.sql("select property_id from listing where id = :id")
        .param("id", listingId)
        .query(Long.class)
        .single();
  }

  Map<String, Object> match(long listingId) {
    return jdbc.sql(
            """
            select pm.property_id, pm.rule, pm.confidence, pm.evidence::text as evidence,
              (pm.evidence ->> 'matched_listing_id')::bigint as partner, pm.approximate_location
            from property_match pm where pm.listing_id = :id
            """)
        .param("id", listingId)
        .query()
        .singleRow();
  }

  long house(String id, Object... overrides) {
    Object[] base = {
      "property_type",
      "HOUSE",
      "partition_key",
      "SALE/HOUSE/MSK",
      "disposition",
      null,
      "usable_area_m2",
      120,
      "land_area_m2",
      600,
      "top_floor",
      null,
      "top_floor_evidence",
      null,
      "floor_np",
      null,
      "floors_total",
      null
    };
    Object[] all = new Object[base.length + overrides.length];
    System.arraycopy(base, 0, all, 0, base.length);
    System.arraycopy(overrides, 0, all, base.length, overrides.length);
    return db.listing(id, all);
  }

  /** Listing id to the smallest listing id of its property: the grouping, whatever the ids. */
  Map<Long, Long> grouping() {
    return jdbc
        .sql("select id, min(id) over (partition by property_id) as root from listing order by id")
        .query((rs, n) -> Map.entry(rs.getLong("id"), rs.getLong("root")))
        .list()
        .stream()
        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  List<Map<String, Object>> snapshot() {
    return jdbc.sql(
            """
            select l.id, l.property_id, l.relisted_at, l.relisted_as_listing_id, pm.rule,
              pm.confidence, pm.evidence::text as evidence, pm.input_hash, pm.matched_at,
              pm.approximate_location
            from listing l left join property_match pm on pm.listing_id = l.id
            order by l.id
            """)
        .query()
        .listOfRows();
  }

  @Test
  void listingsOfSeveralSitesBecomeOnePropertyWithEvidence() {
    long idnes =
        db.listing(
            "i1",
            "source",
            "idnes",
            "agency_ref",
            "923-NP00023",
            "agency_name",
            "REMAX Czech Republic");
    long remax =
        db.listing(
            "r1",
            "source",
            "remax",
            "agency_ref",
            "923-NP00023",
            "agency_name",
            "REMAX Easy",
            "lat",
            north(200),
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    long bezrealitky =
        db.listing(
            "b1",
            "source",
            "bezrealitky",
            "lat",
            north(5),
            "first_seen_at",
            "2026-10-03T10:00:00Z");
    long bazos =
        db.listing(
            "z1",
            "source",
            "bazos",
            "lat",
            north(1100),
            "price_czk",
            4_900_000L,
            "first_seen_at",
            "2026-10-04T10:00:00Z");
    long idnes2 =
        db.listing(
            "i2",
            "source",
            "idnes",
            "usable_area_m2",
            70,
            "lat",
            north(5000),
            "first_seen_at",
            "2026-10-05T10:00:00Z");
    long bazos2 =
        db.listing(
            "z2",
            "source",
            "bazos",
            "usable_area_m2",
            70,
            "lat",
            null,
            "lon",
            null,
            "first_seen_at",
            "2026-10-06T10:00:00Z");
    long lone = house("h1", "source", "idnes", "lat", north(-3000));

    PropertyMatchingService.Report r = matching.rebuild();

    assertThat(r.mode()).isEqualTo("FULL");
    assertThat(r.listings()).isEqualTo(7);
    assertThat(r.properties()).isEqualTo(3);
    assertThat(r.multiListingProperties()).isEqualTo(2);
    assertThat(r.listingsInMultiListingProperties()).isEqualTo(6);
    assertThat(r.rules())
        .containsEntry("ANCHOR", 3)
        .containsEntry("AGENCY_REF", 1)
        .containsEntry("GPS_AREA", 1)
        .containsEntry("GPS_APPROX_PRICE", 1)
        .containsEntry("CITY_AREA", 1);
    assertThat(List.of(pid(remax), pid(bezrealitky), pid(bazos))).containsOnly(pid(idnes));
    assertThat(pid(bazos2)).isEqualTo(pid(idnes2)).isNotEqualTo(pid(idnes));
    assertThat(pid(lone)).isNotIn(pid(idnes), pid(idnes2));

    assertThat(match(idnes)).containsEntry("rule", "ANCHOR");
    assertThat((BigDecimal) match(idnes).get("confidence")).isEqualByComparingTo("1");
    Map<String, Object> ref = match(remax);
    assertThat(ref).containsEntry("rule", "AGENCY_REF").containsEntry("partner", idnes);
    assertThat((BigDecimal) ref.get("confidence")).isEqualByComparingTo("0.95");
    assertThat((String) ref.get("evidence"))
        .contains("\"agency_ref\": \"923NP00023\"", "\"same_agency\": true");
    assertThat(match(bezrealitky))
        .containsEntry("rule", "GPS_AREA")
        .containsEntry("partner", idnes);
    assertThat(match(bazos))
        .containsEntry("rule", "GPS_APPROX_PRICE")
        .containsEntry("approximate_location", true);
    assertThat(match(bazos2)).containsEntry("rule", "CITY_AREA").containsEntry("partner", idnes2);
  }

  @Test
  void shortReferencesAndOtherTypesStayApart() {
    long a = db.listing("i1", "source", "idnes", "agency_ref", "017", "agency_name", "Alfa s.r.o.");
    long b =
        db.listing(
            "r1",
            "source",
            "remax",
            "agency_ref",
            "TST-0001",
            "agency_name",
            "Alfa s.r.o.",
            "usable_area_m2",
            70);
    long flat =
        db.listing(
            "i2",
            "source",
            "idnes",
            "agency_ref",
            "344-NP00890",
            "agency_name",
            "REMAX Czech Republic",
            "lat",
            north(3000));
    long house =
        house(
            "r2",
            "source",
            "remax",
            "agency_ref",
            "344-NP00890",
            "agency_name",
            "REMAX Easy",
            "lat",
            north(3000),
            "usable_area_m2",
            50);
    matching.rebuild();
    assertThat(pid(a)).isNotEqualTo(pid(b));
    assertThat(pid(flat)).isNotEqualTo(pid(house));
  }

  long plot(String id, Object... overrides) {
    Object[] base = {
      "property_type",
      "LAND",
      "partition_key",
      "SALE/LAND/MSK",
      "title",
      "Prodej stavebního pozemku 1 081 m²",
      "property_subtype",
      "stavebni",
      "disposition",
      null,
      "usable_area_m2",
      null,
      "land_area_m2",
      1081,
      "price_czk",
      1_500_000L,
      "top_floor",
      "UNKNOWN",
      "top_floor_evidence",
      null,
      "floor_np",
      null,
      "floors_total",
      null
    };
    Object[] all = new Object[base.length + overrides.length];
    System.arraycopy(base, 0, all, 0, base.length);
    System.arraycopy(overrides, 0, all, base.length, overrides.length);
    return db.listing(id, all);
  }

  /** Plots: the same agency reference of one agency on two sites is one property. */
  @Test
  void plotsWithTheSameAgencyReferenceAreOneProperty() {
    long a =
        plot("l1", "source", "idnes", "agency_ref", "364-NP00079", "agency_name", "REMAX Quality");
    long b =
        plot(
            "l2",
            "source",
            "remax",
            "agency_ref",
            "364-NP00079",
            "agency_name",
            "REMAX Quality",
            "lat",
            null,
            "lon",
            null);
    matching.rebuild();
    assertThat(pid(a)).isEqualTo(pid(b));
    assertThat(match(b).get("rule")).isEqualTo("AGENCY_REF");
    assertThat(
            jdbc.sql(
                    "select count(*) from v_property where property_id = :p"
                        + " and property_type = 'LAND' and listing_count = 2")
                .param("p", pid(a))
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  /** Plots: exact locations within 30 m, land area within 1 %, price within 5 % match. */
  @Test
  void plotsAtTheSameSpotWithTheSameAreaAndPriceAreOneProperty() {
    long a = plot("l1", "source", "idnes");
    long b =
        plot(
            "l2",
            "source",
            "remax",
            "lat",
            north(10),
            "land_area_m2",
            1085,
            "price_czk",
            1_540_000L);
    matching.rebuild();
    assertThat(pid(a)).isEqualTo(pid(b));
    assertThat(match(b).get("rule")).isEqualTo("GPS_AREA");
  }

  /** A developer's equal plots a few dozen metres apart stay apart. */
  @Test
  void equalPlotsFortyMetresApartAreNotMerged() {
    long a = plot("l1", "source", "idnes");
    long b = plot("l2", "source", "remax", "lat", north(40));
    matching.rebuild();
    assertThat(pid(a)).isNotEqualTo(pid(b));
  }

  /**
   * By design differing titles do not matter: position, area and price decide (CONTRACTS 5.8). A
   * title naming "ul. X" against the other listing's different locality street still keeps them
   * apart, as for flats.
   */
  @Test
  void plotsAtTheSameSpotMergeWithDifferentTitlesButNotWithDifferentStreets() {
    long a = plot("l1", "source", "idnes", "title", "Prodej pozemku Poruba");
    long b = plot("l2", "source", "remax", "lat", north(4), "title", "Stavební parcela na prodej");
    long c =
        plot(
            "l3",
            "source",
            "bezrealitky",
            "lat",
            north(5000),
            "title",
            "Pozemek ul. Lipová",
            "locality_text",
            "Lipová, Ostrava");
    long d =
        plot(
            "l4",
            "source",
            "remax",
            "lat",
            north(5003),
            "title",
            "Pozemek",
            "locality_text",
            "ul. Jasanová, Ostrava");
    matching.rebuild();
    assertThat(pid(a)).isEqualTo(pid(b));
    assertThat(pid(c)).isNotEqualTo(pid(d));
  }

  @Test
  void plotsDifferingInAreaOrPriceAreNotMerged() {
    long a = plot("l1", "source", "idnes");
    long area = plot("l2", "source", "remax", "land_area_m2", 1100);
    long price = plot("l3", "source", "bezrealitky", "price_czk", 1_700_000L);
    matching.rebuild();
    assertThat(Set.of(pid(a), pid(area), pid(price))).hasSize(3);
  }

  /** No matching by an approximate location (bazos) and none by the city alone. */
  @Test
  void plotsNeverMatchByAnApproximateLocationOrTheCityAlone() {
    long a = plot("l1", "source", "idnes");
    long approx = plot("l2", "source", "bazos");
    long noGps = plot("l3", "source", "remax", "lat", null, "lon", null);
    long noGps2 = plot("l4", "source", "bezrealitky", "lat", null, "lon", null);
    matching.rebuild();
    assertThat(Set.of(pid(a), pid(approx), pid(noGps), pid(noGps2))).hasSize(4);
  }

  @Test
  void aPlotAndAHouseAreNeverMatched() {
    long plot = plot("l1", "source", "idnes", "agency_ref", "ABC-12345", "agency_name", "Alfa");
    long house = house("h1", "source", "remax", "agency_ref", "ABC-12345", "agency_name", "Alfa");
    matching.rebuild();
    assertThat(pid(plot)).isNotEqualTo(pid(house));
  }

  @Test
  void aListingThatConflictsWithAnyListingOfThePropertyStaysAlone() {
    long a = db.listing("i1", "source", "idnes", "floor_np", 3);
    long b =
        db.listing(
            "b1",
            "source",
            "bezrealitky",
            "usable_area_m2",
            51.5,
            "floor_np",
            null,
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    long c =
        db.listing(
            "r1",
            "source",
            "remax",
            "usable_area_m2",
            53,
            "floor_np",
            null,
            "first_seen_at",
            "2026-10-03T10:00:00Z");
    long d =
        db.listing(
            "x1",
            "source",
            "bazos",
            "floor_np",
            4,
            "price_czk",
            5_000_000L,
            "lat",
            north(800),
            "first_seen_at",
            "2026-10-04T10:00:00Z");
    matching.rebuild();
    assertThat(pid(b)).isEqualTo(pid(a));
    assertThat(pid(c)).isNotEqualTo(pid(a));
    assertThat(pid(d)).isNotEqualTo(pid(a));
    assertThat(match(c)).containsEntry("rule", "ANCHOR");
    assertThat((String) match(c).get("evidence")).contains("\"conflict\": \"area\"");
    assertThat((String) match(d).get("evidence")).contains("\"conflict\": \"floor\"");
  }

  @Test
  void oneSourceSharesAPropertyOnlyAsARelistWithinSixtyDays() {
    // a re-post: removed 2026-10-20, the same flat again on 2026-10-25
    long old =
        db.listing(
            "old",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "first_seen_at",
            "2026-09-01T10:00:00Z",
            "last_seen_at",
            "2026-10-20T10:00:00Z",
            "removed_at",
            "2026-10-20T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    long repost = db.listing("new", "source", "idnes", "first_seen_at", "2026-10-25T10:00:00Z");
    // an identical flat that was on sale while the old one still was: another unit
    long twin = db.listing("twin", "source", "idnes", "first_seen_at", "2026-09-15T10:00:00Z");
    // a removal followed by a new listing more than 60 days later: the same property, no relist
    long gone =
        db.listing(
            "gone",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "city",
            "Karviná",
            "lat",
            49.85,
            "lon",
            18.54,
            "first_seen_at",
            "2026-05-01T10:00:00Z",
            "last_seen_at",
            "2026-06-01T10:00:00Z",
            "removed_at",
            "2026-06-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    long back =
        db.listing(
            "back",
            "source",
            "bezrealitky",
            "city",
            "Karviná",
            "lat",
            49.85,
            "lon",
            18.54,
            "first_seen_at",
            "2026-10-01T10:00:00Z",
            "source_created_at",
            "2026-10-01T10:00:00Z");

    PropertyMatchingService.Report r = matching.rebuild();

    assertThat(pid(repost)).isEqualTo(pid(old));
    assertThat(pid(twin)).isNotEqualTo(pid(old));
    assertThat(pid(back)).isEqualTo(pid(gone));
    assertThat(r.relisted()).isEqualTo(1);
    Map<String, Object> relist =
        jdbc.sql("select relisted_at, relisted_as_listing_id from listing where id = :id")
            .param("id", old)
            .query()
            .singleRow();
    assertThat(relist.get("relisted_as_listing_id")).isEqualTo(repost);
    assertThat(relist.get("relisted_at")).isNotNull();
    assertThat(
            jdbc.sql("select relisted_at from listing where id = :id")
                .param("id", gone)
                .query()
                .singleRow()
                .get("relisted_at"))
        .isNull();
    // the views say so
    Map<String, Object> removed =
        jdbc.sql(
                "select listing_id, property_id, relisted from v_removed_listings order by listing_id")
            .query()
            .listOfRows()
            .getFirst();
    assertThat(removed).containsEntry("listing_id", old).containsEntry("relisted", true);
    assertThat(removed.get("property_id")).isEqualTo(pid(old));
    assertThat(
            jdbc.sql("select relisted from v_rpt_listings where listing_id = :id")
                .param("id", gone)
                .query(Boolean.class)
                .single())
        .isFalse();
    Map<String, Object> property =
        jdbc.sql("select status, relisted, listing_count from v_property where property_id = :p")
            .param("p", pid(old))
            .query()
            .singleRow();
    assertThat(property)
        .containsEntry("status", "ACTIVE")
        .containsEntry("relisted", true)
        .containsEntry("listing_count", 2);
  }

  @Test
  void aListingOfASourcesFirstCrawlRelistsNothing() {
    // bazos was crawled for the first time on 2026-10-02: its listings were already on sale
    long old =
        db.listing(
            "old",
            "source",
            "idnes",
            "status",
            "REMOVED",
            "first_seen_at",
            "2026-09-01T10:00:00Z",
            "last_seen_at",
            "2026-10-01T10:00:00Z",
            "removed_at",
            "2026-10-01T10:00:00Z",
            "removal_evidence",
            "absent_2_runs");
    long bazos =
        db.listing(
            "z1",
            "source",
            "bazos",
            "lat",
            null,
            "lon",
            null,
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    matching.rebuild();
    assertThat(pid(bazos)).isEqualTo(pid(old));
    assertThat(
            jdbc.sql("select relisted_at from listing where id = :id")
                .param("id", old)
                .query()
                .singleRow()
                .get("relisted_at"))
        .isNull();
  }

  @Test
  void twoFullRebuildsGiveTheSameResultAndTheSecondChangesNothing() {
    seed(new Random(3), 80);
    PropertyMatchingService.Report first = matching.rebuild();
    List<Map<String, Object>> before = snapshot();
    clock.advance(Duration.ofHours(1));
    PropertyMatchingService.Report second = matching.rebuild();
    assertThat(snapshot()).isEqualTo(before);
    assertThat(second.listingsMoved()).isZero();
    assertThat(second.matchesChanged()).isZero();
    assertThat(second.relistsChanged()).isZero();
    assertThat(second.propertiesCreated()).isZero();
    assertThat(second.properties()).isEqualTo(first.properties());
    assertThat(first.multiListingProperties()).isPositive();
    // from scratch again (new property ids): the same grouping
    Map<Long, Long> grouping = grouping();
    jdbc.sql(
            "update listing set property_id = null, relisted_at = null,"
                + " relisted_as_listing_id = null")
        .update();
    jdbc.sql("delete from property").update();
    matching.rebuild();
    assertThat(grouping()).isEqualTo(grouping);
  }

  void seed(Random random, int n) {
    String[] sources = {"idnes", "remax", "bezrealitky", "bazos"};
    for (int i = 0; i < n; i++) {
      String source = sources[random.nextInt(sources.length)];
      boolean noGps = source.equals("bazos") && random.nextBoolean();
      db.listing(
          "s" + (seq++),
          "source",
          source,
          "usable_area_m2",
          40 + random.nextInt(5),
          "lat",
          noGps ? null : north(random.nextInt(6) * 12.0),
          "lon",
          noGps ? null : LON,
          "floor_np",
          random.nextInt(3) == 0 ? null : 1 + random.nextInt(3),
          "price_czk",
          4_000_000L + random.nextInt(3) * 50_000L,
          "agency_ref",
          random.nextInt(3) == 0 ? "REF" + (10_000 + random.nextInt(15)) : null,
          "agency_name",
          "Alfa Reality",
          "status",
          random.nextInt(6) == 0 ? "REMOVED" : "ACTIVE",
          "removed_at",
          "2026-10-20T10:00:00Z",
          "removal_evidence",
          "absent_2_runs",
          "first_seen_at",
          "2026-10-" + (10 + random.nextInt(18)) + "T10:00:00Z",
          "last_seen_at",
          "2026-10-28T10:00:00Z");
    }
    // removed_at only for removed rows
    jdbc.sql(
            "update listing set removed_at = null, removal_evidence = null where status = 'ACTIVE'")
        .update();
  }

  void runningCrawl(String status) {
    jdbc.sql("delete from crawl_run").update();
    jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, status, finished_at)
            values ('idnes', null, 'WATCHLIST', null, now(), :status,
              case when :status = 'RUNNING' then null else now() end)
            """)
        .param("status", status)
        .update();
  }

  @Test
  void theHookRebuildsOnlyWhenNoOtherRunIsStillActive() {
    db.listing("i1", "source", "idnes");
    db.listing("b1", "source", "bezrealitky", "first_seen_at", "2026-10-02T10:00:00Z");
    runningCrawl("RUNNING");
    assertThat(matching.afterChange("crawl:idnes", true)).isNull();
    assertThat(jdbc.sql("select count(*) from property").query(Integer.class).single()).isZero();

    runningCrawl("COMPLETE");
    assertThat(matching.afterChange("crawl:bazos", false)).isNull();
    assertThat(jdbc.sql("select count(*) from property").query(Integer.class).single()).isZero();
    PropertyMatchingService.Report r = matching.afterChange("crawl:bazos", true);
    assertThat(r).isNotNull();
    assertThat(r.mode()).isEqualTo("FULL");
    assertThat(r.trigger()).isEqualTo("crawl:bazos");
    assertThat(r.properties()).isEqualTo(1);
    assertThat(jdbc.sql("select count(*) from property").query(Integer.class).single())
        .isEqualTo(1);
  }

  @Test
  void aRebuildGivesWayToARowLockAndRunsAgain() throws Exception {
    long a = db.listing("i1", "source", "idnes");
    db.listing("b1", "source", "bezrealitky", "first_seen_at", "2026-10-02T10:00:00Z");
    try (java.sql.Connection other = dataSource.getConnection()) {
      other.setAutoCommit(false);
      try (java.sql.PreparedStatement st =
          other.prepareStatement("select id from listing where id = ? for update")) {
        st.setLong(1, a);
        st.executeQuery().close();
      }
      var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
      try {
        var rebuild = pool.submit(() -> matching.rebuild("crawl:test"));
        Thread.sleep(900); // longer than the 500 ms lock timeout: the first attempt gave way
        other.commit();
        PropertyMatchingService.Report r = rebuild.get(20, TimeUnit.SECONDS);
        assertThat(r.properties()).isEqualTo(1);
      } finally {
        pool.shutdownNow();
      }
    }
    assertThat(pid(a)).isNotNull();
  }

  @Test
  void aMatchingHistoryOfNewAndChangedListingsEndsWhereAFreshRebuildDoes() {
    // the reviewer's randomized check, for the one path that remains: after any history of
    // hook-driven rebuilds the grouping equals a rebuild from scratch (new property ids)
    for (int seed = 1; seed <= 6; seed++) {
      db.truncate();
      jdbc.sql("delete from property").update();
      Random random = new Random(seed);
      seed(random, 30);
      matching.rebuild();
      for (int step = 0; step < 8; step++) {
        switch (random.nextInt(3)) {
          case 0 -> seed(random, 3);
          case 1 ->
              jdbc.sql(
                      "update listing set price_czk = 4010000 + :d where id ="
                          + " (select id from listing order by random() limit 1)")
                  .param("d", random.nextInt(3) * 50_000)
                  .update();
          default ->
              jdbc.sql(
                      "update listing set usable_area_m2 = 40 + :d where id ="
                          + " (select id from listing order by random() limit 1)")
                  .param("d", random.nextInt(5))
                  .update();
        }
        assertThat(matching.afterChange("test", true)).isNotNull();
      }
      Map<Long, Long> history = grouping();
      jdbc.sql(
              "update listing set property_id = null, relisted_at = null,"
                  + " relisted_as_listing_id = null")
          .update();
      jdbc.sql("delete from property").update();
      matching.rebuild();
      assertThat(grouping()).as("seed %d", seed).isEqualTo(history);
    }
  }

  @Test
  void theAdminEndpointNeedsTheTokenAndAnswersWithCounts() throws Exception {
    db.listing("i1", "source", "idnes");
    db.listing("b1", "source", "bezrealitky", "first_seen_at", "2026-10-02T10:00:00Z");
    HttpClient http = HttpClient.newHttpClient();
    URI full = URI.create("http://localhost:" + port + "/api/admin/match-properties?full=true");
    HttpResponse<String> denied =
        http.send(
            HttpRequest.newBuilder(full).POST(HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(denied.statusCode()).isEqualTo(401);
    assertThat(jdbc.sql("select count(*) from property").query(Integer.class).single()).isZero();

    HttpResponse<String> ok =
        http.send(
            HttpRequest.newBuilder(full)
                .header("Authorization", "Bearer test-api-token")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(ok.statusCode()).isEqualTo(200);
    JsonNode body = JsonMapper.shared().readTree(ok.body());
    assertThat(body.get("mode").asString()).isEqualTo("FULL");
    assertThat(body.get("listings").asInt()).isEqualTo(2);
    assertThat(body.get("properties").asInt()).isEqualTo(1);
    assertThat(body.get("rules").get("GPS_AREA").asInt()).isEqualTo(1);

    HttpResponse<String> incremental =
        http.send(
            HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/api/admin/match-properties"))
                .header("Authorization", "Bearer test-api-token")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    JsonNode inc = JsonMapper.shared().readTree(incremental.body());
    // without ?full=true it is the same rebuild: nothing changes the second time
    assertThat(inc.get("mode").asString()).isEqualTo("FULL");
    assertThat(inc.get("listingsMoved").asInt()).isZero();
    assertThat(inc.get("matchesChanged").asInt()).isZero();
  }

  @Test
  void aCrawlMatchesItsNewListingsWhenItEnds() throws Exception {
    long stored = db.listing("v1", "source", "v", "floor_np", null);
    fake.onCrawl((p, m, ctx, sink) -> {
      if (p.type() == PropertyType.FLAT) {
        sink.accept(
            ListingSummary.builder("c1", "https://example.test/c1", PropertyType.FLAT)
                .disposition("2+kk")
                .usableAreaM2(new BigDecimal("50"))
                .locality(new Locality("Ostrava", "Ostrava", "Ostrava-město", "MSK", null))
                .location(new GeoPoint(LAT, LON))
                .price(Price.of(5_000_000))
                .build());
        return new CrawlResult(1, 1, 1, true, 0, null);
      }
      return new CrawlResult(0, 1, 0, true, 0, null);
    });
    clock.advance(Duration.ofMinutes(30));
    runner.start("fake", CrawlMode.FULL, 0).completion().get(30, TimeUnit.SECONDS);
    long crawled =
        jdbc.sql("select id from listing where source = 'fake' and external_id = 'c1'")
            .query(Long.class)
            .single();
    assertThat(pid(crawled)).isEqualTo(pid(stored));
    assertThat(match(crawled)).containsEntry("rule", "GPS_AREA").containsEntry("partner", stored);
  }
}
