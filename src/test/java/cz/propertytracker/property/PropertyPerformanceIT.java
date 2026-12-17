package cz.propertytracker.property;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.watchlist.TestListings;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A full rebuild of about 5,500 listings (the size of the live database) in well under 10 s, and a
 * second one that changes nothing. The data is pseudo-random but fixed (hashes of the row number):
 * 4,000 flats and houses on idnes or RE/MAX, a third of them again on bazos (approximate or no
 * location), a few on bezrealitky.
 */
@CrawlIntegrationTest
class PropertyPerformanceIT {

  static final Duration BUDGET = Duration.ofSeconds(10);

  @Autowired JdbcClient jdbc;
  @Autowired PropertyMatchingService matching;

  @BeforeEach
  @AfterEach
  void clean() {
    new TestListings(jdbc).truncate();
    jdbc.sql("delete from property").update();
  }

  void seed() {
    jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type,
              disposition, usable_area_m2, land_area_m2, city, district, location, agency_ref,
              agency_name, price_czk, status, first_seen_at, last_seen_at)
            select s.source, s.source || '-' || b.n, 'https://example.test/' || s.source || '/' || b.n,
              'SALE/' || b.type || '/MSK', b.type,
              case when b.type = 'FLAT' then b.disposition end,
              b.area, case when b.type = 'HOUSE' then b.land end, b.city, 'Ostrava-město',
              case when s.source = 'bazos' and b.h % 4 = 0 then null
                   when s.source = 'bazos'
                     then ST_SetSRID(ST_MakePoint(round(b.lon, 2)::float8, round(b.lat, 2)::float8),
                                     4326)::geography
                   else ST_SetSRID(ST_MakePoint(b.lon::float8, b.lat::float8), 4326)::geography
              end,
              case when b.h % 3 = 0 then 'REF' || (100000 + b.n) end,
              'Firma' || (b.n % 40),
              b.price, 'ACTIVE',
              timestamptz '2026-10-01 10:00:00+00' + make_interval(mins => b.n + s.lag),
              timestamptz '2026-12-01 10:00:00+00'
            from (
              select n,
                abs(hashtext(n || ':h')) as h,
                case when abs(hashtext(n || ':t')) % 10 < 6 then 'FLAT' else 'HOUSE' end as type,
                (array['1+kk', '1+1', '2+kk', '2+1', '3+kk', '3+1', '4+kk'])
                  [1 + abs(hashtext(n || ':d')) % 7] as disposition,
                30 + abs(hashtext(n || ':a')) % 120 as area,
                300 + abs(hashtext(n || ':l')) % 1500 as land,
                (array['Ostrava', 'Karviná', 'Havířov', 'Opava', 'Frýdek-Místek', 'Třinec',
                       'Bohumín', 'Orlová', 'Nový Jičín', 'Kopřivnice'])
                  [1 + abs(hashtext(n || ':c')) % 10] as city,
                49.60 + (abs(hashtext(n || ':y')) % 40000) / 100000.0 as lat,
                17.80 + (abs(hashtext(n || ':x')) % 80000) / 100000.0 as lon,
                1010000 + (abs(hashtext(n || ':p')) % 90) * 100000 as price
              from generate_series(1, 4000) n
            ) b
            join lateral (
              select 'idnes' as source, 0 as lag where b.n <= 3700
              union all select 'remax', 0 where b.n > 3700
              union all select 'bazos', 5000 where b.h % 100 < 33
              union all select 'bezrealitky', 9000 where b.h % 100 between 33 and 37
            ) s on true
            """)
        .update();
  }

  @Test
  void aFullRebuildOfTheLiveSizeTakesSecondsAndIsStable() {
    seed();
    int listings = jdbc.sql("select count(*) from listing").query(Integer.class).single();
    assertThat(listings).isBetween(5_300, 5_700);

    long start = System.nanoTime();
    PropertyMatchingService.Report first = matching.rebuild();
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(took).isLessThan(BUDGET);
    assertThat(first.listings()).isEqualTo(listings);
    // most copies found: about 4,000 properties, 1,500 of them with two listings
    assertThat(first.properties()).isBetween(4_000, 4_300);
    assertThat(first.multiListingProperties()).isGreaterThan(1_200);

    PropertyMatchingService.Report second = matching.rebuild();
    assertThat(second.listingsMoved()).isZero();
    assertThat(second.matchesChanged()).isZero();
    assertThat(second.properties()).isEqualTo(first.properties());
  }
}
