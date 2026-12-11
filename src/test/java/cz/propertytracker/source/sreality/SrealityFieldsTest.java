package cz.propertytracker.source.sreality;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/** Field rules of {@link SrealityFields} and the codebook table of {@link SrealityCategories}. */
class SrealityFieldsTest {

  // --- category_sub_cb
  // ----------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    // value, JSON name, disposition (flats)
    "2, 1+kk, 1+kk",
    "3, 1+1, 1+1",
    "4, 2+kk, 2+kk",
    "5, 2+1, 2+1",
    "6, 3+kk, 3+kk",
    "7, 3+1, 3+1",
    "8, 4+kk, 4+kk",
    "9, 4+1, 4+1",
    "10, 5+kk, 5+kk",
    "11, 5+1, 5+1",
    "12, 6 a více, ",
    "16, Atypický, atyp",
    "47, Pokoj, ",
  })
  void flatSubCategories(int value, String name, String disposition) {
    assertThat(SrealityCategories.SUB.get(value).type()).isEqualTo(PropertyType.FLAT);
    assertThat(SrealityCategories.disposition(value, name)).isEqualTo(disposition);
    assertThat(SrealityCategories.disposition(value, null)).isEqualTo(disposition);
    if (disposition != null) {
      assertThat(disposition).matches(ListingSummary.DISPOSITION_PATTERN);
    }
  }

  @ParameterizedTest
  @CsvSource({
    // value, JSON name, subtype, URL slug
    "33, Chata, Chata, chata",
    "35, Památka/jiné, Památka/jiné, pamatka-jine",
    "37, Rodinný, Rodinný, rodinny",
    "39, Vila, Vila, vila",
    "40, Na klíč, Na klíč, na-klic",
    "43, Chalupa, Chalupa, chalupa",
    "44, Zemědělská usedlost, Zemědělská usedlost, zemedelska-usedlost",
    "54, Vícegenerační dům, Vícegenerační dům, vicegeneracni-dum",
  })
  void houseSubCategories(int value, String name, String subtype, String slug) {
    assertThat(SrealityCategories.SUB.get(value).type()).isEqualTo(PropertyType.HOUSE);
    assertThat(SrealityCategories.subtype(value, name)).isEqualTo(subtype);
    assertThat(SrealityCategories.slug(subtype)).isEqualTo(slug);
  }

  @Test
  void theTableCoversEveryCodebookValueOfTheFixtures() {
    for (String fixture : new String[] {"flats_msk.json", "houses_msk.json"}) {
      for (JsonNode item : SrealityFixtures.json(fixture).get("results")) {
        int value = SrealityFields.codeValue(item, "category_sub_cb");
        String name = SrealityFields.codeName(item, "category_sub_cb");
        assertThat(SrealityCategories.SUB).containsKey(value);
        assertThat(SrealityCategories.SUB.get(value).name()).isEqualTo(name);
      }
    }
    assertThat(SrealityCategories.SUB).hasSize(21);
  }

  @Test
  void theJsonNameWinsOverADisagreeingOrMissingTableEntry() {
    // a value the table maps differently: the name sreality shows is used
    assertThat(SrealityCategories.disposition(4, "3+1")).isEqualTo("3+1");
    // a value the table does not know
    assertThat(SrealityCategories.disposition(99, "7+kk")).isEqualTo("7+kk");
    assertThat(SrealityCategories.subtype(99, "Usedlost")).isEqualTo("Usedlost");
    assertThat(SrealityCategories.subtype(99, null)).isNull();
    // spelling variants of the same name keep the table's
    assertThat(SrealityCategories.subtype(37, "rodinny")).isEqualTo("Rodinný");
  }

  @Test
  void mainCategories() {
    assertThat(SrealityCategories.type(1)).isEqualTo(PropertyType.FLAT);
    assertThat(SrealityCategories.type(2)).isEqualTo(PropertyType.HOUSE);
    assertThat(SrealityCategories.type(3)).isEqualTo(PropertyType.UNKNOWN);
    assertThat(SrealityCategories.type(null)).isEqualTo(PropertyType.UNKNOWN);
    assertThat(SrealityCategories.mainValue(PropertyType.FLAT)).isEqualTo(1);
    assertThat(SrealityCategories.mainValue(PropertyType.HOUSE)).isEqualTo(2);
  }

  @ParameterizedTest
  @CsvSource({
    "3+kk, 3+kk",
    "Atypický, atypicky",
    "6 a více, 6-a-vice",
    "Pokusná, pokusna",
    "'  Frýdek - Místek ', frydek-mistek",
  })
  void slugs(String name, String slug) {
    assertThat(SrealityCategories.slug(name)).isEqualTo(slug);
  }

  // --- floors -----------------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // floor_number | description | floorNp
        "0 | Byt v přízemí rodinného domu. | 1",
        "0 | | 1",
        "0 | Byt ve 3. NP. | 1",
        // the probe sample: 2 with "2. nadzemní podlaží" (counted in NP)
        "2 | Byt se nachází ve 2. nadzemním podlaží. | 2",
        "2 | Byt ve 2.NP s výtahem. | 2",
        // counted as "patro" (N+1)
        "2 | Byt ve 3. NP, sklep v 1. PP. | 3",
        "2 | Byt ve 3. nadzemním podlaží. | 3",
        // no evidence, or evidence for neither reading, or for both
        "2 | | ",
        "2 | Byt ve 2. patře. | ",
        "2 | Byt v 5. NP. | ",
        "2 | Byt ve 2. NP, terasa ve 3. NP. | ",
        "2 | Dům má 4 nadzemní podlaží. | ",
        " | Byt ve 3. NP. | ",
        "-1 | Byt v 1. PP. | ",
      })
  void floorNp(Integer floorNumber, String description, Integer floorNp) {
    assertThat(SrealityFields.floorNp(floorNumber, description)).isEqualTo(floorNp);
  }

  @ParameterizedTest
  @CsvSource({
    // floors, underground_floors, floorsTotal
    "4, , 4",
    "4, 0, 4",
    "4, 1, ",
    "0, , ",
    ", , ",
  })
  void floorsTotal(Integer floors, Integer underground, Integer total) {
    assertThat(SrealityFields.floorsTotal(floors, underground)).isEqualTo(total);
  }

  // --- IČ, dates, energy class ------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource({
    "{\"company_ic\": 1234567}, 01234567",
    "{\"company_ic\": 87654321}, 87654321",
    "{\"company_ic\": 1}, 00000001",
    "{\"company_ic\": \"1234567\"}, 01234567",
    "{\"company_ic\": 123456789}, ",
    "{\"company_ic\": 0}, ",
    "{\"company_ic\": null}, ",
    "{}, ",
  })
  void icoIsPaddedTo8Digits(String company, String ico) {
    assertThat(SrealityFields.ico(SrealityFixtures.JSON.readTree(company))).isEqualTo(ico);
  }

  @Test
  void sourceDatesAreTheirPragueMidnight() {
    assertThat(SrealityFields.date("2026-06-17")).isEqualTo(Instant.parse("2026-06-16T22:00:00Z"));
    assertThat(SrealityFields.date("2026-12-09")).isEqualTo(Instant.parse("2026-12-08T23:00:00Z"));
    assertThat(SrealityFields.date("2026-12-09T10:11:12"))
        .isEqualTo(Instant.parse("2026-12-08T23:00:00Z"));
    assertThat(SrealityFields.date("")).isNull();
    assertThat(SrealityFields.date("17.06.2026")).isNull();
    assertThat(SrealityFields.date(null)).isNull();
  }

  @Test
  void energyClass() {
    assertThat(SrealityFields.energyClass("B - Velmi úsporná")).isEqualTo("B");
    assertThat(SrealityFields.energyClass("G - Mimořádně nehospodárná")).isEqualTo("G");
    assertThat(SrealityFields.energyClass("- vyber")).isNull();
    assertThat(SrealityFields.energyClass(null)).isNull();
  }

  // --- areas ------------------------------------------------------------------------------------

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Prodej bytu 3+1 65 m² | 65 | ",
        "Prodej bytu 2+1 120 m² | 120 | ",
        "Prodej bytu atypický 203 m² | 203 | ",
        "Prodej rodinného domu 275 m², pozemek 799 m² | 275 | 799",
        "Prodej chalupy 58 m², pozemek 16300 m² | 58 | 16300",
        "Prodej rodinného domu 1 250 m², pozemek 12 500 m² | 1250 | 12500",
        "Prodej bytu 2+kk 45,5 m² | 45.5 | ",
      })
  void areasFromTheAdvertName(String name, String usable, String land) {
    assertThat(SrealityFields.usableArea(name, null)).isEqualByComparingTo(usable);
    if (land == null) {
      assertThat(SrealityFields.landArea(name)).isNull();
    } else {
      assertThat(SrealityFields.landArea(name)).isEqualByComparingTo(land);
    }
  }

  /** R1: a price per m² or per month was stored as the asking price. */
  @Test
  void onlyAPriceForTheWholePropertyIsAPrice() {
    assertThat(
            SrealityFields.price(
                SrealityFixtures.JSON.readTree(
                    "{\"price_czk\": 4730000, \"price_unit_cb\": {\"name\": \"za nemovitost\","
                        + " \"value\": 1}}")))
        .isEqualTo(Price.of(4_730_000));
    assertThat(
            SrealityFields.price(
                SrealityFixtures.JSON.readTree(
                    "{\"price_czk\": 65000, \"price_unit_cb\": {\"name\": \"za m²\","
                        + " \"value\": 3}}")))
        .isEqualTo(Price.onRequest("65 000 Kč za m²"));
    assertThat(
            SrealityFields.price(
                SrealityFixtures.JSON.readTree(
                    "{\"price_czk\": 15000, \"price_note\": \"+ poplatky\","
                        + " \"price_unit_cb\": {\"name\": \"za měsíc\", \"value\": 2}}")))
        .isEqualTo(Price.onRequest("15 000 Kč za měsíc; + poplatky"));
    // no unit at all: as before
    assertThat(SrealityFields.price(SrealityFixtures.JSON.readTree("{\"price_czk\": 3540000}")))
        .isEqualTo(Price.of(3_540_000));
  }

  @Test
  void theUsableAreaFieldIsTheFallback() {
    JsonNode detail = SrealityFixtures.JSON.readTree("{\"usable_area\": 82}");
    assertThat(SrealityFields.usableArea("Prodej bytu", detail)).isEqualByComparingTo("82");
    assertThat(SrealityFields.usableArea(null, detail)).isEqualByComparingTo("82");
    assertThat(SrealityFields.usableArea(null, SrealityFixtures.JSON.readTree("{}"))).isNull();
  }
}
