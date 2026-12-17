package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

class PropertyFilterTest {

  static MultiValueMap<String, String> query(String... pairs) {
    MultiValueMap<String, String> m = new LinkedMultiValueMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      m.add(pairs[i], pairs[i + 1]);
    }
    return m;
  }

  /** The query string of a {@link PropertyFilter#link} as the servlet container decodes it. */
  static MultiValueMap<String, String> decode(String link) {
    MultiValueMap<String, String> m = new LinkedMultiValueMap<>();
    String q = link.substring(link.indexOf('?') + 1);
    for (String pair : q.split("&")) {
      int eq = pair.indexOf('=');
      m.add(
          URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
          URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
    }
    return m;
  }

  @Test
  void defaults() {
    PropertyFilter f = PropertyFilter.defaults();
    assertThat(f.scope()).isEqualTo("interest");
    assertThat(f.allProperties()).isFalse();
    assertThat(f.type()).isNull();
    assertThat(f.maxPrice()).isNull();
    assertThat(f.topFloor()).isEqualTo("any");
    assertThat(f.sort()).isEqualTo("newest");
    assertThat(f.page()).isEqualTo(1);
    assertThat(f.includeRemoved()).isFalse();
    assertThat(PropertyFilter.hasMaxPrice(query())).isFalse();
    assertThat(PropertyFilter.hasMaxPrice(query("maxPrice", ""))).isTrue();
  }

  @Test
  void unknownOrMalformedValuesAreDropped() {
    PropertyFilter f =
        PropertyFilter.parse(
            query(
                "scope", "everything",
                "type", "BOAT",
                "minPrice", "6 400 000 Kč",
                "maxPrice", "a lot",
                "disposition", "3+1,2+kk",
                "disposition", "'; drop table listing; --",
                "heating", "GAS",
                "heating", "COAL",
                "energy", "A",
                "energy", "H",
                "insulation", "maybe",
                "reconstructed", "YES",
                "topFloor", "roof",
                "source", "idnes; select 1",
                "sort", "price desc; drop",
                "page", "-3"));
    assertThat(f.scope()).isEqualTo("interest");
    assertThat(f.type()).isNull();
    assertThat(f.minPrice()).isEqualTo(6_400_000L);
    assertThat(f.maxPrice()).isNull();
    assertThat(f.dispositions()).containsExactly("3+1", "2+kk");
    assertThat(f.heating()).containsExactly("GAS");
    assertThat(f.energyClasses()).containsExactly("A");
    assertThat(f.insulation()).isNull();
    assertThat(f.reconstructed()).isEqualTo("YES");
    assertThat(f.topFloor()).isEqualTo("any");
    assertThat(f.source()).isNull();
    assertThat(f.sort()).isEqualTo("newest");
    assertThat(f.page()).isEqualTo(1);
    assertThat(PropertyFilter.parse(query("page", "99999999")).page()).isEqualTo(1);
    assertThat(PropertyFilter.parse(query("page", "7")).page()).isEqualTo(7);
  }

  @Test
  void placeIsTrimmedAndFoldedWithoutAccents() {
    PropertyFilter f = PropertyFilter.parse(query("place", "  Frýdek   MÍSTEK "));
    assertThat(f.place()).isEqualTo("Frýdek MÍSTEK");
    assertThat(f.foldedPlace()).isEqualTo("frydek mistek");
    assertThat(PropertyFilter.fold("Žďár nad Sázavou, Čeladná, Ostrava-Přívoz"))
        .isEqualTo("zdar nad sazavou, celadna, ostrava-privoz");
    assertThat(PropertyFilter.parse(query("place", "   ")).place()).isNull();
  }

  @Test
  void theLinkKeepsEveryFilterAndEncodesPlus() {
    PropertyFilter f =
        PropertyFilter.parse(
            query(
                "scope", "all",
                "type", "FLAT",
                "minPrice", "1010000",
                "maxPrice", "",
                "disposition", "3+1",
                "disposition", "2+kk",
                "place", "Frýdek & Místek",
                "topFloor", "notno",
                "heating", "GAS",
                "heating", "HEAT_PUMP",
                "insulation", "YES",
                "reconstructed", "UNKNOWN",
                "energy", "B",
                "source", "bazos",
                "includeRemoved", "true",
                "sort", "drop"));
    String link = f.link(3);
    assertThat(link)
        .startsWith("/?scope=all&type=FLAT&minPrice=1010000&maxPrice=&disposition=3%2B1")
        .contains("&page=3")
        .doesNotContain(" ");
    PropertyFilter back = PropertyFilter.parse(decode(link));
    assertThat(back)
        .isEqualTo(
            new PropertyFilter(
                f.scope(),
                f.type(),
                f.minPrice(),
                f.maxPrice(),
                f.dispositions(),
                f.place(),
                f.topFloor(),
                f.heating(),
                f.insulation(),
                f.reconstructed(),
                f.energyClasses(),
                f.source(),
                f.includeRemoved(),
                f.sort(),
                3));
    assertThat(PropertyFilter.hasMaxPrice(decode(link))).isTrue();
    assertThat(f.link(1)).doesNotContain("page=");
  }
}
