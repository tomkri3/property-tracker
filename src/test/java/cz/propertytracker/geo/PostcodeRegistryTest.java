package cz.propertytracker.geo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link PostcodeRegistry} on the bundled Česká pošta table (docs/PLAN.md §10.4). */
class PostcodeRegistryTest {

  final PostcodeRegistry registry = PostcodeRegistry.shared();

  @Test
  void theBundledTableIsLoaded() {
    assertThat(registry.size()).isBetween(2500, 3000);
    assertThat(registry.isKnown("739 61")).isTrue();
    assertThat(registry.krajCodes("70200")).containsExactly(132);
    assertThat(registry.krajCodes("19000")).doesNotContain(132);
  }

  @ParameterizedTest
  @CsvSource({
    "70200, Ostrava, true",
    "739 61, Frýdek - Místek, true",
    "73911, Frýdek - Místek, true",
    "79201, Bruntál, true",
    "74601, Opava, true",
    "19000, Praha 9, false",
    "46006, Liberec, false",
    "69674, Hodonín, false",
    "79376, Olomouc, false",
  })
  void krajFromThePostcode(String psc, String label, boolean msk) {
    assertThat(registry.isMsk(psc, label)).isEqualTo(msk);
  }

  @Test
  void theOkresLabelDoesNotOverruleAnUnsplitPostcode() {
    assertThat(registry.isMsk("70200", "Praha 9")).isTrue();
    assertThat(registry.isMsk("19000", "Ostrava")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"78386", "79305", "79351"})
  void aSplitPostcodeIsMskOnlyWithTheBruntalLabel(String psc) {
    assertThat(registry.krajCodes(psc)).containsExactlyInAnyOrder(132, 124);
    assertThat(registry.isMsk(psc, "Bruntál")).isTrue();
    assertThat(registry.isMsk(psc, "Olomouc")).isFalse();
    assertThat(registry.isMsk(psc, null)).isFalse();
    assertThat(registry.okres(psc, "Bruntál")).contains("Bruntál");
  }

  @ParameterizedTest
  @CsvSource({"98765, Slovensko", "98766, Zahraničí", "987 66, Zahraničí"})
  void pseudoPostcodesAreNeverMsk(String psc, String label) {
    assertThat(registry.isMsk(psc, label)).isFalse();
    assertThat(registry.isMsk(psc, "Ostrava")).isFalse();
  }

  @Test
  void anUnknownPostcodeFallsBackToThePrefixRule() {
    // a one-line table: everything else is unknown
    PostcodeRegistry tiny =
        PostcodeRegistry.parse(
            new StringReader(
                "kodcobce;nazcobce;psc;kodobce;nazobce;kodokresu;nazokresu;kodkraj;nazevkraj\n"
                    + "1;Ostrava;70200;2;Ostrava;3807;Ostrava-město;132;Moravskoslezský\n"));
    assertThat(tiny.size()).isEqualTo(1);
    assertThat(tiny.isKnown("71000")).isFalse();
    assertThat(tiny.isMsk("70000", null)).isTrue();
    assertThat(tiny.isMsk("71000", "Praha 9")).isTrue();
    assertThat(tiny.isMsk("74999", null)).isTrue();
    assertThat(tiny.isMsk("75000", null)).isFalse();
    assertThat(tiny.isMsk("79199", null)).isFalse();
    assertThat(tiny.isMsk("79200", null)).isTrue();
    assertThat(tiny.isMsk("79599", null)).isTrue();
    assertThat(tiny.isMsk("79600", null)).isFalse();
    assertThat(tiny.isMsk("60200", "Brno")).isFalse();
    assertThat(tiny.isMsk("98765", null)).isFalse();
  }

  @Test
  void withoutAPostcodeTheLabelDecides() {
    assertThat(registry.isMsk(null, "Ostrava")).isTrue();
    assertThat(registry.isMsk("", "Karviná")).isTrue();
    assertThat(registry.isMsk(null, "Brno")).isFalse();
    assertThat(registry.isMsk(null, null)).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "70200, Ostrava, Ostrava-město",
        "73961, Frýdek - Místek, Frýdek-Místek",
        "73601, Karviná, Karviná",
        "73601, Frýdek - Místek, Frýdek-Místek",
        "73601, -, -",
        "74221, -, Nový Jičín",
        "66401, Brno venkov, Brno-venkov",
        "25090, Praha - východ, Praha-východ",
        "98766, Zahraničí, -",
      })
  void okresOfAPostcode(String psc, String label, String okres) {
    assertThat(registry.okres(psc, label).orElse(null)).isEqualTo(okres);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "Frýdek - Místek, Frýdek-Místek",
        "Brno venkov, Brno-venkov",
        "Praha - východ, Praha-východ",
        "Ostrava, Ostrava-město",
        "Praha 9, Hlavní město Praha",
        "Nový Jičín, Nový Jičín",
        "Zahraničí, -",
        "Slovensko, -",
      })
  void okresFromACardLabel(String label, String okres) {
    assertThat(PostcodeRegistry.okresFromLabel(label).orElse(null)).isEqualTo(okres);
  }

  @Test
  void municipalityOnlyWhenThePostcodeCoversOne() {
    assertThat(registry.municipality("70030")).contains("Ostrava");
    assertThat(registry.municipality("79382")).contains("Třemešná");
    assertThat(registry.municipality("73944")).contains("Brušperk");
    assertThat(registry.municipality("73961")).isEmpty();
    assertThat(registry.municipality("98766")).isEmpty();
  }

  @Test
  void czechNamesAreDecodedFromCp1250() throws IOException {
    // the file is cp1250: "ý" is the single byte 0xFD, which is not valid UTF-8
    byte[] raw;
    try (InputStream in =
        getClass().getClassLoader().getResourceAsStream(PostcodeRegistry.RESOURCE)) {
      raw = in.readAllBytes();
    }
    assertThat(new String(raw, StandardCharsets.UTF_8)).doesNotContain("Frýdek-Místek");
    assertThat(registry.okresy("73961")).containsExactly("Frýdek-Místek");
    assertThat(registry.okresy("74221")).containsExactly("Nový Jičín");
    assertThat(registry.municipality("74243")).contains("Pustějov");
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {"739 61, 73961", "' 70200 ', 70200", "7396, -", "739612, -", "-, -"})
  void normalize(String raw, String expected) {
    assertThat(PostcodeRegistry.normalize(raw)).isEqualTo(expected);
  }
}
