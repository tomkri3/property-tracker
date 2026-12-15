package cz.propertytracker.source.common;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.common.LandKinds.Kind;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

/** The plot kind keywords (docs/CONTRACTS.md, "Land"). */
class LandKindsTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "prodej stavebního pozemku 671 m²|BUILDING",
        "Stavební parcela Ostrava|BUILDING",
        "Pozemek k bydlení, 1081 m2|BUILDING",
        "Pro bydlení|BUILDING",
        "Prodej, pozemky/bydlení, 4351 m2, Svojkov|BUILDING",
        "Pozemek ke stavbě rodinného domu|BUILDING",
        "Stavební pozemek s vlastním lesem|BUILDING",
        "Pozemek u lesa 1000 m2|UNKNOWN",
        "Stavební pozemek vedle louky|BUILDING",
        "Pozemek se zahradou, vhodný ke stavbě|BUILDING",
        "Zahrada vhodná k výstavbě rodinného domu|BUILDING",
        "Pozemek pro RD s výhledem na les|BUILDING",
        "Prodej pozemku s výhledem na les|UNKNOWN",
        "Pozemek přiléhá k lesu|UNKNOWN",
        "Prodej pozemku Louky|UNKNOWN",
        "Louky u Karviné|UNKNOWN",
        "Loučka|UNKNOWN",
        "Prodej pozemku Loučky 1000 m2|UNKNOWN",
        "Lesní|UNKNOWN",
        "Prodej pozemku Zahrádky|UNKNOWN",
        "Sady|UNKNOWN",
        "Prodej pozemku v lokalitě Sady|UNKNOWN",
        "Prodej pozemku u rybníka|UNKNOWN",
        "Zahrada 400 m2|OTHER",
        "Louka - 5000 m2|OTHER",
        "Prodej louky u potoka|OTHER",
        "Prodám sad 2000 m2|OTHER",
        "Prodám louku 2000 m2|OTHER",
        "Prodám zahradu|OTHER",
        "Prodám les|OTHER",
        "Nabízím ornou půdu|OTHER",
        "Prodám vinici|OTHER",
        "Prodám pastvinu|OTHER",
        "Prodám rybník|OTHER",
        "Prodám chmelnici|OTHER",
        "Prodám zemědělskou půdu|OTHER",
        "Prodám stavební pozemek se zahradou|BUILDING",
        "Prodám pozemek v obci Louky|UNKNOWN",
        "Zahrady|OTHER",
        "Lesy|OTHER",
        "Pole|OTHER",
        "Prodej pozemku Zahrady|UNKNOWN",
        "Prodej sadu|OTHER",
        "Lesní pozemek|OTHER",
        "STAVEBNI PARCELA|BUILDING",
        "prodej zahrady 621 m²|OTHER",
        "prodej pole 5 993 m²|OTHER",
        "prodej louky 10 128 m²|OTHER",
        "prodej lesa 1 699 m²|OTHER",
        "Prodej zemědělských pozemků 41343 m2|OTHER",
        "Orná půda|OTHER",
        "Prodej rybníka 2 ha|OTHER",
        "Vodní plocha|OTHER",
        "Ovocný sad 3000 m2|OTHER",
        "Vinice|OTHER",
        "Trvalý travní porost|OTHER",
        "LOUKA|OTHER",
        "ZAHRADA|OTHER",
        "Prodej pozemku 1500 m², Obec|UNKNOWN",
        "Investiční pozemek 31 054 m²|UNKNOWN",
        "prodej komerčního pozemku 2 032 m²|UNKNOWN",
        "Komerční|UNKNOWN",
        "Prodej rekreačního pozemku|UNKNOWN",
        "STAVEBNI_PARCELA|BUILDING",
      })
  void classifiesByTheFirstKindWord(String text, Kind expected) {
    assertThat(LandKinds.classify(text)).isEqualTo(expected);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void noTextIsUnknown(String text) {
    assertThat(LandKinds.classify(text)).isEqualTo(Kind.UNKNOWN);
  }

  @org.junit.jupiter.api.Test
  void theSubtypeValues() {
    assertThat(Kind.BUILDING.subtype()).isEqualTo("stavebni");
    assertThat(Kind.OTHER.subtype()).isEqualTo("ostatni");
    assertThat(Kind.UNKNOWN.subtype()).isNull();
  }
}
