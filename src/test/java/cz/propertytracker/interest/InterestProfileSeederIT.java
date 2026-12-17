package cz.propertytracker.interest;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.support.PostgisTestConfiguration;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * The startup seeding of {@code interest_profile} from the environment keys (here as property
 * overrides): empty values become null or empty lists, dispositions and districts are canonical.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "INTEREST_FLAT_MAX_PRICE_CZK=",
      "INTEREST_FLAT_MIN_AREA_M2=40",
      "INTEREST_FLAT_DISPOSITIONS=2+KK, 3+1,2kk",
      "INTEREST_FLAT_TOP_FLOOR_ONLY=true",
      "INTEREST_FLAT_INCLUDE_UNKNOWN_FLOOR=false",
      "INTEREST_HOUSE_MAX_PRICE_CZK=6400000",
      "INTEREST_HOUSE_MIN_LAND_M2=",
      "INTEREST_LAND_MIN_PRICE_CZK=500000",
      "INTEREST_LAND_MAX_PRICE_CZK=1500000",
      "INTEREST_LAND_MIN_LAND_M2=600",
      "INTEREST_DISTRICTS=ostrava - mesto,Frýdek - Místek",
    })
@ActiveProfiles("test")
@Import(PostgisTestConfiguration.class)
class InterestProfileSeederIT {

  record Row(
      String type,
      Long maxPrice,
      BigDecimal minArea,
      BigDecimal minLand,
      List<String> dispositions,
      List<String> districts,
      boolean topFloorOnly,
      boolean includeUnknownFloor) {}

  @Autowired JdbcClient jdbc;
  @Autowired InterestProfileSeeder seeder;

  Map<String, Row> rows() {
    return jdbc
        .sql("select * from interest_profile order by property_type")
        .query(InterestProfileSeederIT::map)
        .list()
        .stream()
        .collect(java.util.stream.Collectors.toMap(Row::type, r -> r));
  }

  Map<String, Long> minPrices() {
    Map<String, Long> out = new java.util.HashMap<>();
    jdbc.sql("select property_type, min_price_czk from interest_profile")
        .query((rs, n) -> out.put(rs.getString(1), rs.getObject(2, Long.class)))
        .list();
    return out;
  }

  static Row map(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getString("property_type"),
        rs.getObject("max_price_czk", Long.class),
        rs.getBigDecimal("min_area_m2"),
        rs.getBigDecimal("min_land_m2"),
        strings(rs.getArray("dispositions")),
        strings(rs.getArray("districts")),
        rs.getBoolean("top_floor_only"),
        rs.getBoolean("include_unknown_floor"));
  }

  static List<String> strings(Array a) throws SQLException {
    return List.of((String[]) a.getArray());
  }

  void assertSeeded() {
    Map<String, Row> rows = rows();
    assertThat(rows).containsOnlyKeys("FLAT", "HOUSE", "LAND");
    Row flat = rows.get("FLAT");
    assertThat(flat.maxPrice()).isNull();
    assertThat(flat.minArea()).isEqualByComparingTo("40");
    assertThat(flat.minLand()).isNull();
    assertThat(flat.dispositions()).containsExactly("2+kk", "3+1");
    assertThat(flat.districts()).containsExactly("Ostrava-město", "Frýdek-Místek");
    assertThat(flat.topFloorOnly()).isTrue();
    assertThat(flat.includeUnknownFloor()).isFalse();
    Row house = rows.get("HOUSE");
    assertThat(house.maxPrice()).isEqualTo(6_400_000L);
    assertThat(house.minArea()).isNull();
    assertThat(house.minLand()).isNull();
    assertThat(house.dispositions()).isEmpty();
    assertThat(house.districts()).containsExactly("Ostrava-město", "Frýdek-Místek");
    assertThat(house.topFloorOnly()).isFalse();
    assertThat(house.includeUnknownFloor()).isTrue();
    Row land = rows.get("LAND");
    assertThat(land.maxPrice()).isEqualTo(1_500_000L);
    assertThat(minPrices())
        .containsEntry("LAND", 500_000L)
        .containsEntry("FLAT", null)
        .containsEntry("HOUSE", null);
    assertThat(land.minLand()).isEqualByComparingTo("600");
    assertThat(land.minArea()).isNull();
  }

  @Test
  void startupSeedsBothProfilesFromTheEnvironment() {
    assertSeeded();
  }

  @Test
  void seedingAgainOverwritesWhateverIsStored() {
    jdbc.sql(
            "update interest_profile set min_price_czk = null, max_price_czk = 1, dispositions = '{atyp}',"
                + " include_unknown_floor = true")
        .update();
    jdbc.sql("delete from interest_profile where property_type = 'HOUSE'").update();

    seeder.seed();

    assertSeeded();
  }
}
