package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.SellerKind;
import cz.propertytracker.support.FixtureLoader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Free-text extraction (docs/PLAN.md §10.4) against every row of {@code
 * fixtures/bazos/extraction-cases.tsv} (hand-checked expected values), plus the agency reference
 * and seller signals.
 */
class BazosExtractionTest {

  record Case(
      int line,
      String title,
      String snippet,
      String disposition,
      BigDecimal area,
      BigDecimal land,
      boolean house) {
    @Override
    public String toString() {
      return "line " + line + ": " + title;
    }
  }

  static List<Case> cases() {
    String[] lines = FixtureLoader.text("bazos", "extraction-cases.tsv").split("\n");
    assertThat(lines[0])
        .isEqualTo(
            "title\tsnippet\texpected_disposition\texpected_area_m2\texpected_land_m2\tcategory");
    List<Case> cases = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isBlank()) {
        continue;
      }
      String[] f = lines[i].split("\t", -1);
      assertThat(f).as("line %d", i + 1).hasSize(6);
      cases.add(
          new Case(
              i + 1,
              f[0],
              f[1],
              f[2].isEmpty() ? null : f[2],
              f[3].isEmpty() ? null : new BigDecimal(f[3]),
              f[4].isEmpty() ? null : new BigDecimal(f[4]),
              f[5].equals("dum")));
    }
    return cases;
  }

  static Stream<Arguments> rows() {
    return cases().stream().map(Arguments::of);
  }

  @Test
  void theTableHas42Cases() {
    List<Case> cases = cases();
    assertThat(cases).hasSize(42);
    assertThat(cases.stream().filter(Case::house)).hasSize(21);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rows")
  void everyRowOfTheTable(Case c) {
    BazosText.Extracted x = BazosText.extract(c.title(), c.snippet(), c.house());
    assertThat(x.disposition()).as("disposition").isEqualTo(c.disposition());
    assertDecimal(x.usableAreaM2(), c.area(), "area");
    assertDecimal(x.landAreaM2(), c.land(), "land");
  }

  @Test
  void accuracyOverTheWholeTableIs100Percent() {
    int fields = 0;
    int right = 0;
    for (Case c : cases()) {
      BazosText.Extracted x = BazosText.extract(c.title(), c.snippet(), c.house());
      fields += 3;
      right += eq(x.disposition(), c.disposition()) ? 1 : 0;
      right += eq(x.usableAreaM2(), c.area()) ? 1 : 0;
      right += eq(x.landAreaM2(), c.land()) ? 1 : 0;
    }
    assertThat(right).isEqualTo(fields).isEqualTo(126);
  }

  static void assertDecimal(BigDecimal actual, BigDecimal expected, String what) {
    if (expected == null) {
      assertThat(actual).as(what).isNull();
    } else {
      assertThat(actual).as(what).isEqualByComparingTo(expected);
    }
  }

  private static boolean eq(Object a, Object b) {
    if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
      return x.compareTo(y) == 0;
    }
    return a == null ? b == null : a.equals(b);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Prodej bytu 3+1 100 m2, Ostrava       | 3+1        | 100",
        "Garsonka 22 m², Havířov               | garsoniera | 22",
        "Prodám garsoniéru v Opavě             | garsoniera | -",
        "Byt 1,5+1 40 m2                       | atyp       | 40",
        "Byt 2 + KK, 54m2                       | 2+kk       | 54",
        "Prodej 3kk 70 m2                       | 3+kk       | 70",
        "Byt 3+0 Karviná, 2+1 55 metrů          | 2+1        | 55",
        "Dům 5+1, 9 m2 komora, 1 600 m2 celkem  | 5+1        | -",
      })
  void dispositionsAndAreasBeyondTheTable(String text, String disposition, BigDecimal area) {
    BazosText.Extracted x = BazosText.extract(text, null, false);
    assertThat(x.disposition()).isEqualTo(disposition);
    assertDecimal(x.usableAreaM2(), area, "area");
  }

  @Test
  void landIsForHousesOnlyButNeverTheFloorArea() {
    String title = "Prodej RD 4+kk/104,5 m2 s pozemkem o velikosti 873 m2 v obci";
    assertThat(BazosText.extract(title, null, true).landAreaM2()).isEqualByComparingTo("873");
    assertThat(BazosText.extract(title, null, false).landAreaM2()).isNull();
    String landFirst = "Pozemek 873,5 m2, dům 873,5 m2 ... užitná plocha 120 m2";
    assertThat(BazosText.extract(landFirst, null, true).usableAreaM2()).isEqualByComparingTo("120");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Prodej domu k rekonstrukci ve Vratimově, 135586 | -                                  | 135586",
        "Prodej bytu 1+1 38 m², Ostrava - Poruba          | Ev.č. 90008 Ve výhradním zastoupení | 90008",
        "Prodej bytu 2+kk 52 m², Vzorová 73 ev.č. 90009   | -                                  | 90009",
        "Prodej bytu                                      | číslo zakázky: n-123/ další text    | N-123",
        "Prodám byt, Ostrava, 70030                       | -                                  | -",
        "Byt 3+1                                          | evidence nic, ev.č. bez čísla      | -",
      })
  void agencyReferences(String title, String body, String expected) {
    assertThat(BazosText.agencyRef(title, body)).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "-                  | Prodám byt. RK nevolat!!!                   | -     | PRIVATE",
        "-                  | Prodej bez RK, přímý majitel                | -     | PRIVATE",
        "-                  | Realitky prosím nevolat.                    | -     | PRIVATE",
        "-                  | Nejsem realitka.                            | -     | PRIVATE",
        "-                  | včetně provize RK, Realitka Alfa s.r.o. Vám ...       | -     | AGENCY",
        "-                  | Cena je bez provize.                        | -     | UNKNOWN",
        "-                  | Cena 3 mil., provize se platí zvlášť        | -     | AGENCY",
        "-                  | Ve výhradním zastoupení majitele            | 90008 | AGENCY",
        "-                  | Prodám byt 2+1 v Opavě.                     | -     | UNKNOWN",
        "XY REALITY s.r.o.  | RK nevolat                                  | -     | AGENCY",
        "Testovací Osoba      | Prodám byt                                  | -     | UNKNOWN",
        "RE/MAX Alfa        | Prodám byt                                  | -     | AGENCY",
      })
  void sellerKinds(String label, String text, String ref, SellerKind expected) {
    assertThat(BazosSeller.classify(label, text, ref)).isEqualTo(expected);
  }
}
