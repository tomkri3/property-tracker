package cz.propertytracker.property;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgencyKeysTest {

  @Test
  void referencesKeepLettersAndDigitsWithoutLeadingZeros() {
    assertThat(AgencyKeys.refKey("923-NP00023")).isEqualTo("923NP00023");
    assertThat(AgencyKeys.refKey("(ID 923-NP00023)")).isEqualTo("923NP00023");
    assertThat(AgencyKeys.refKey("IDNES-923-NP00023")).isEqualTo("923NP00023");
    assertThat(AgencyKeys.refKey("n 120 518")).isEqualTo("N120518");
  }

  @Test
  void shortIdnesNumbersStayShort() {
    // idnes "IDNES-071" is stored as "71"; leading zeros carry no information
    assertThat(AgencyKeys.refKey("IDNES-071")).isEqualTo("71");
    assertThat(AgencyKeys.refKey("071")).isEqualTo("71");
    assertThat(AgencyKeys.refKey("09001")).isEqualTo("9001");
    assertThat(AgencyKeys.refKey("000")).isNull();
    assertThat(AgencyKeys.refKey("  ")).isNull();
    assertThat(AgencyKeys.refKey(null)).isNull();
  }

  @Test
  void agencyNamesOfOneBrandCompareEqual() {
    assertThat(AgencyKeys.agencyKey("REMAX Czech Republic")).isEqualTo("remax");
    assertThat(AgencyKeys.agencyKey("REMAX Easy")).isEqualTo("remax");
    assertThat(AgencyKeys.agencyKey("Kappa Reality s.r.o."))
        .isEqualTo(AgencyKeys.agencyKey("Kappa Reality Pobočka"));
    assertThat(AgencyKeys.agencyKey("STING Reality s.r.o.")).isEqualTo("sting");
    assertThat(AgencyKeys.agencyKey("Realitka Fi"))
        .isEqualTo(AgencyKeys.agencyKey("Realitka Fi s.r.o."));
  }

  @Test
  void legalFormsAndPersonLabelsAreDropped() {
    assertThat(AgencyKeys.agencyKey("Realitka Epsilon s.r.o."))
        .isEqualTo("realitka epsilon")
        .isEqualTo(AgencyKeys.agencyKey("Realitka Epsilon, s.r.o."));
    assertThat(AgencyKeys.agencyKey("REALITY PRORADOST s."))
        .isEqualTo(AgencyKeys.agencyKey("REALITY PRORADOST s.r.o."))
        .isEqualTo("reality proradost");
    assertThat(AgencyKeys.agencyKey("Makléř X (Reality GRUNT s.r.o.)"))
        .isEqualTo(AgencyKeys.agencyKey("Reality GRUNT s.r.o."))
        .isEqualTo("reality grunt");
    assertThat(AgencyKeys.agencyKey("IDON, Sikora&Partner, spol. s r.o.")).isEqualTo("idon");
    assertThat(AgencyKeys.agencyKey("1. ukázková realitka s.r.o."))
        .isEqualTo(AgencyKeys.agencyKey("1. ukázková realitka"));
    assertThat(AgencyKeys.agencyKey("s.r.o.)")).isNull();
    assertThat(AgencyKeys.agencyKey(null)).isNull();
  }

  @Test
  void genericOrShortFirstWordsCompareTheWholeName() {
    assertThat(AgencyKeys.agencyKey("Reality holding plus s.r.o."))
        .isEqualTo("reality holding plus");
    assertThat(AgencyKeys.agencyKey("Reality holding plus s.r.o."))
        .isNotEqualTo(AgencyKeys.agencyKey("REALITY Testovací s.r.o."));
    assertThat(AgencyKeys.agencyKey("Stela reality"))
        .isNotEqualTo(AgencyKeys.agencyKey("STELAR reality"));
    assertThat(AgencyKeys.agencyKey("Realitka Delta s.r.o.")).isEqualTo("realitka delta");
  }

  @Test
  void citiesIgnoreCaseDiacriticsAndSpacesAroundDashes() {
    assertThat(AgencyKeys.cityKey("Frýdek - Místek"))
        .isEqualTo(AgencyKeys.cityKey("Frýdek-Místek"))
        .isEqualTo("frydek-mistek");
    assertThat(AgencyKeys.cityKey(" Český  Těšín ")).isEqualTo("cesky tesin");
    assertThat(AgencyKeys.cityKey(" ")).isNull();
  }

  @Test
  void streetsComeFromTheTitleAndTheLocality() {
    assertThat(AgencyKeys.streetInTitle("Prodej bytu 2+1, 56 m², Karviná, ul. Majakovského"))
        .containsExactly("majakovskeho");
    assertThat(AgencyKeys.streetInTitle("Prodej bytu 2+1, 54 m², na ulici Adamusova, Ostrava"))
        .containsExactly("adamusova");
    assertThat(AgencyKeys.streetInTitle("Prodej bytu 2+1 52 m², ul. Ukázková, Ostrava"))
        .containsExactly("ukazkova");
    assertThat(AgencyKeys.streetInTitle("Prodej Byt 2+1, V. Vzorového, Karviná-Ráj")).isNull();
    assertThat(AgencyKeys.streetInLocality("Fiktivní, Karviná - Ráj", "karvina"))
        .containsExactly("fiktivni");
    assertThat(AgencyKeys.streetInLocality("Karviná - Ráj, okres Karviná", "karvina")).isNull();
    assertThat(AgencyKeys.streetInLocality("Ostrava, okres Ostrava-město", "ostrava")).isNull();
    assertThat(AgencyKeys.streetInLocality("Ostrava", "ostrava")).isNull();
  }

  @Test
  void streetsDifferOnlyWhenNoWordAgrees() {
    assertThat(AgencyKeys.streetsDiffer(List.of("majakovskeho"), List.of("fiktivni"))).isTrue();
    assertThat(AgencyKeys.streetsDiffer(List.of("adamusova"), List.of("adamusovou"))).isFalse();
    assertThat(AgencyKeys.streetsDiffer(List.of("josefa", "kotase"), List.of("kotase"))).isFalse();
    assertThat(AgencyKeys.streetsDiffer(null, List.of("fiktivni"))).isFalse();
  }

  @Test
  void garsonieraIsOneKkAndOneZero() {
    assertThat(AgencyKeys.dispositionKey("garsoniera")).isEqualTo("1+kk");
    assertThat(AgencyKeys.dispositionKey("1+0")).isEqualTo("1+kk");
    assertThat(AgencyKeys.dispositionKey("1+KK")).isEqualTo("1+kk");
    assertThat(AgencyKeys.dispositionKey("2+kk")).isEqualTo("2+kk");
    assertThat(AgencyKeys.dispositionKey(" ")).isNull();
  }
}
