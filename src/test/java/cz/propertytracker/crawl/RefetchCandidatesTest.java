package cz.propertytracker.crawl;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The redaction-damage heuristic of {@link RefetchCandidates} on invented text. */
class RefetchCandidatesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Kontakt:\n[jméno] číslo zakázky: 1234",
        "Byt 3+1. [jméno] podlaží: 4.",
        "Prodávající\n[jméno] nemovitost je po rekonstrukci.",
        "[jméno]  místností: 3",
        "Dlužník: INS [telefon]/2023, prodej mimo dražbu.",
        "Řízení vedené pod sp. zn. [telefon]/2022",
        "Insolvenční řízení: č.j. [telefon]",
        "spisová značka: INS[telefon]",
        "Číslo řízení [telefon] / 2021.",
        "[jméno] číslo: 12",
        "Financování a kontakt - [jméno] je možné financovat",
        "Popis.\n[jméno] nemovitost je po rekonstrukci.",
      })
  void overRedactedTextIsACandidate(String text) {
    assertThat(RefetchCandidates.looksOverRedacted(text)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Kontaktujte makléře [jméno], tel. [telefon].",
        "Volejte [jméno] na tel. [telefon]",
        "Váš makléř [jméno] z RK Domov.",
        "[jméno] rád zodpoví vaše dotazy.",
        "Ing. [jméno] [jméno], [e-mail]",
        "Prohlídky: [jméno]\nTelefon: [telefon]",
        "Info na [telefon] / [telefon].",
        "Volejte [telefon] / 24h",
        "Makléřka [jméno] si vyhrazuje právo na změnu.",
        "Jsem certifikovaný [jméno] certifikovaný makléř.",
        "Váš [jméno] gentleman vám pomůže.",
        "Makléř\n[jméno] gentleman vám ukáže byt.",
        "Kontaktujte\n[jméno] ochotně poradí.",
        "Dobrý den, [jméno] vám rád poradí.",
        "Volejte [jméno] si vás rád vyslechne.",
        "Pěkný byt v klidné lokalitě.",
        "",
      })
  void ordinaryRedactionsAreNot(String text) {
    assertThat(RefetchCandidates.looksOverRedacted(text)).isFalse();
  }
}
