package cz.propertytracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link PiiRedactor} after the R2 review (FIX-A): personal names, the phone and e-mail blind
 * spots, linear time, the length cap and listing URLs. {@link PrivacyTest} keeps the earlier cases.
 * Every name here is invented.
 */
class PiiRedactorTest {

  static final String NAME = PiiRedactor.NAME_PLACEHOLDER;
  static final String PHONE = PiiRedactor.PHONE_PLACEHOLDER;
  static final String EMAIL = PiiRedactor.EMAIL_PLACEHOLDER;

  @Nested
  class Names {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          // the review's three real patterns, with invented names
          "Pro prohlídku volejte Ing. Radoslav Vzorek. | Pro prohlídku volejte " + NAME + ".",
          "Nabízí realitní makléřka Jana Ukázková. | Nabízí realitní makléřka " + NAME + ".",
          "Jmenuji se Petr Pokusný a prodávám byt. | Jmenuji se " + NAME + " a prodávám byt.",
          // more cues
          "Váš makléř: Mgr. Tomáš Vzorek, Ph.D. | Váš makléř: " + NAME,
          "Kontaktní osoba: Eva Zkušební | Kontaktní osoba: " + NAME,
          "Prodávající Karel Vzorek nabízí | Prodávající " + NAME + " nabízí",
          "v zastoupení Ing. Bořek Pokus, | v zastoupení " + NAME + ",",
          "Majitelka Hana Testová ráda ukáže | Majitelka " + NAME + " ráda ukáže",
          "kontaktujte prosím paní Ukázkovou | kontaktujte prosím paní " + NAME,
          "zavolejte Janě Ukázkové | zavolejte " + NAME,
          "Informace podá pan Vzorek. | Informace podá pan " + NAME + ".",
          "Obraťte se na JUDr. Kvido Zkušební | Obraťte se na " + NAME,
          // a given name and a surname without a cue
          "Prohlídky zajišťuje Martin Vzorek. | Prohlídky zajišťuje " + NAME + ".",
          "Byt nabízí Lucie Testová. | Byt nabízí " + NAME + ".",
          "Ing. Jana Nováková-Ukázková, tel. | " + NAME + ", tel.",
        })
    void namesAfterACueOrAsGivenNameAndSurnameAreRedacted(String in, String out) {
      assertThat(PiiRedactor.redact(in)).isEqualTo(out);
    }

    @Test
    void aSignOffOnTheNextLineIsRedacted() {
      assertThat(PiiRedactor.redact("Děkuji.\nS pozdravem\nLenka Testová"))
          .isEqualTo("Děkuji.\nS pozdravem\n" + NAME);
    }

    @Test
    void theCueTextStaysAndOnlyTheNameGoes() {
      assertThat(
              PiiRedactor.redact(
                  "Volejte Ing. Radoslav Vzorek na 603 123 456 nebo pište na rv@example.cz."))
          .isEqualTo("Volejte " + NAME + " na " + PHONE + " nebo pište na " + EMAIL + ".");
    }

    /** Street and place names are often a person's name; they stay. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "Byt se nachází v ulici Karla Čapka v Ostravě.",
          "ulice Karla Čapka",
          "náměstí Míru 5",
          "Dr. E. Beneše 12, Ostrava",
          "Jana Palacha 1234/5, Ostrava-Poruba",
          "Byt na Jana Palacha v Porubě.",
          "v ulici Jana Palacha",
          "Petra Bezruče 15",
          "Boženy Němcové 3",
          "Marie Majerové",
          "kostel sv. Jana Nepomuckého",
          "T. G. Masaryka 5, Masarykovo náměstí",
          "ul. Jan Kotěra",
          "Adam Reality s.r.o. nabízí",
          "RE/MAX Ostrava, Century 21",
          "Prodej bytu 3+1 v Ostravě-Porubě, Moravskoslezský kraj",
          "S pozdravem Vaše RK Domov",
          "Kontakt: Tel. nebo e-mail.",
          "Prodej přímo od majitele. Byt je po rekonstrukci.",
          "Lada Niva v garáži",
          "Nikola Tesla",
          "Ostrava-Jih, Dubina",
          "Kontaktujte nás.",
          "Volejte Po–Pá",
        })
    void streetsPlacesAndCompaniesStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @Test
    void addressesKeepTheirNamesWithRedactContacts() {
      assertThat(PiiRedactor.redactContacts("Jan Vzorek, Jana Palacha 12, tel. 603 123 456"))
          .isEqualTo("Jan Vzorek, Jana Palacha 12, tel. " + PHONE);
    }

    @Test
    void namesInJsonStringValuesAreRedacted() {
      String out =
          PiiRedactor.redactJsonObject(
              "{\"description\":\"Volejte Ing. Radoslav Vzorek\",\"street\":\"Petra Bezruče\"}");
      assertThat(out)
          .contains("\"description\":\"Volejte " + NAME + "\"")
          .contains("\"street\":\"Petra Bezruče\"");
    }
  }

  @Nested
  class PhonesAndEmails {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "+420 603 12 34 56",
          "00420 603 12 34 56",
          "+421 903 12 34 56",
          "+420 603-123-456",
          "(+420) 603 123 456",
          "+420 6031 234 56",
          "603–123–456",
          "603—123—456",
          "603 – 123 – 456",
          "603 1234 56",
          "603-12-34-56",
          "603 123 456",
        })
    void reviewBlindSpotsAreRedacted(String phone) {
      assertThat(PiiRedactor.redact("Volejte " + phone + " po 17. hodině."))
          .isEqualTo("Volejte " + PHONE + " po 17. hodině.");
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "tel.777123456 | tel." + PHONE,
          "Mobil:777 123 456 | Mobil:" + PHONE,
          "Tel.: 777 123 456 | Tel.: " + PHONE,
        })
    void aNumberRightAfterAPhoneCueIsAPhone(String in, String out) {
      assertThat(PiiRedactor.redact(in)).isEqualTo(out);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "jan (at) seznam (dot) cz",
          "jan(at)seznam(dot)cz",
          "jan [at] seznam [dot] cz",
          "jan zavináč seznam tečka cz",
          "jan (zavináč) seznam.cz",
          "jan{at}seznam.cz",
          "j.vzorek%40example.cz",
        })
    void obfuscatedEmailsAreRedacted(String email) {
      assertThat(PiiRedactor.redact("Pište na " + email + ", děkuji."))
          .isEqualTo("Pište na " + EMAIL + ", děkuji.");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Účet 123456789/0800",
          "IČO 12345678",
          "Rok 2019-2020, sleva 10 %",
          "Cena 3 510 000 Kč, 3 020 000",
          "Parcela č. 1234/5, LV 603",
          "Otevřeno 9.00–17.00",
        })
    void numbersThatAreNoPhonesStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }
  }

  @Nested
  class LinearTimeAndCap {

    @Test
    void aLongDotRunWithoutAnAtIsFast() {
      String text = "a.".repeat(16_000);
      assertTimeoutPreemptively(
          Duration.ofSeconds(2), () -> assertThat(PiiRedactor.redact(text)).hasSize(20_000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a.", "a%40", "@a.", "a@", "1 ", "Aa ", "makléř ", "Jan ", "a-"})
    void pathologicalInputIsLinear(String unit) {
      String text = unit.repeat(200_000 / unit.length());
      assertTimeoutPreemptively(
          Duration.ofSeconds(3),
          () -> {
            PiiRedactor.redactEmails(text);
            PiiRedactor.redactPhones(text);
            PiiRedactor.redactNames(text);
          });
    }

    @Test
    void longTextIsCutTo20000CharactersWithAnEllipsis() {
      String text = "Slovo ".repeat(5_000);
      String out = PiiRedactor.redact(text);
      assertThat(out).hasSizeLessThanOrEqualTo(PiiRedactor.MAX_TEXT_LENGTH).endsWith("…");
      assertThat(out.length()).isGreaterThan(PiiRedactor.MAX_TEXT_LENGTH - 100);
      assertThat(PiiRedactor.redact(out)).isEqualTo(out);
      String exact = "x".repeat(PiiRedactor.MAX_TEXT_LENGTH);
      assertThat(PiiRedactor.redact(exact)).isEqualTo(exact);
    }

    @Test
    void aPhoneAtTheCutIsRedactedNotHalved() {
      String head = "a ".repeat((PiiRedactor.MAX_TEXT_LENGTH - 6) / 2);
      String out = PiiRedactor.redact(head + "603 123 456 " + "b ".repeat(500));
      assertThat(out).doesNotContain("603").doesNotContain("123").endsWith("…");
    }

    @Test
    void redactingTwiceChangesNothing() {
      String text =
          "Volejte Ing. Radoslav Vzorek, +420 603 12 34 56, jan (at) seznam (dot) cz. "
              + "Ulice Jana Palacha 5. Prodává Lucie Testová.";
      String once = PiiRedactor.redact(text);
      assertThat(PiiRedactor.redact(once)).isEqualTo(once);
      assertThat(once).doesNotContain("Vzorek", "603", "seznam", "Testová").contains("Palacha");
    }
  }

  @Nested
  class Urls {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "https://reality.bazos.cz/inzerat/900000025/byt-3-1-volejte-603-123-456.php"
              + " | https://reality.bazos.cz/inzerat/900000025/x.php",
          "https://reality.bazos.cz/inzerat/900000025/byt-tel-603123456.php"
              + " | https://reality.bazos.cz/inzerat/900000025/x.php",
          "https://reality.bazos.cz/inzerat/900000025/byt-420-603-12-34-56.php"
              + " | https://reality.bazos.cz/inzerat/900000025/x.php",
          "https://reality.bazos.cz/inzerat/900000025/byt-jan.vzorek%40example.cz.php"
              + " | https://reality.bazos.cz/inzerat/900000025/x.php",
          "https://example.test/detail/603-123-456/2345678901"
              + " | https://example.test/detail/x/2345678901",
          "https://example.test/kontakt?mail=jan.vzorek%40example.cz | https://example.test/kontakt",
        })
    void aSlugWithAPhoneOrEmailBecomesXAndTheIdStays(String in, String out) {
      assertThat(PiiRedactor.redactUrl(in)).isEqualTo(out);
      assertThat(PiiRedactor.redactUrl(out)).isEqualTo(out);
    }

    @Test
    void aLeadingIdOfTheSlugIsKept() {
      assertThat(
              PiiRedactor.redactUrl(
                  "https://www.bezrealitky.cz/nemovitosti-byty-domy/"
                      + "123456789-nabidka-prodej-bytu-volejte-777-123-456",
                  "123456789"))
          .isEqualTo("https://www.bezrealitky.cz/nemovitosti-byty-domy/123456789-x");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "https://reality.bazos.cz/inzerat/900000025/x.php",
          "https://reality.idnes.cz/detail/prodej/byt/ostrava-poruba/657123456ab664d7f2088d22/",
          "https://www.sreality.cz/detail/prodej/byt/2+kk/ostrava/2345678901",
          "https://www.remax-czech.cz/reality/detail/900124/prodej-bytu-3-1-68-m2-ostrava",
          "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu",
          "https://reality.bazos.cz/inzerat/900000025/x.php?a=1",
          "https://example.test/detail?id=777123456&page=2",
          "https://example.test",
          "",
        })
    void urlsWithoutContactsStayUnchanged(String url) {
      assertThat(PiiRedactor.redactUrl(url)).isSameAs(url);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "https://reality.bazos.cz/inzerat/900000025/prodej-bytu-ostrava-jan-vzorek.php",
          "https://reality.bazos.cz/inzerat/900000025/",
          "https://reality.bazos.cz/inzerat/900000025",
          "https://reality.bazos.cz/inzerat/900000025/x.php",
        })
    void aBazosSlugIsAlwaysXPhpBecauseItIsTheSellersText(String url) {
      assertThat(PiiRedactor.redactUrl(url, "900000025"))
          .isEqualTo("https://reality.bazos.cz/inzerat/900000025/x.php");
      assertThat(PiiRedactor.redactUrl("http://reality.bazos.cz/inzerat/1/a.php?utm=1"))
          .isEqualTo("http://reality.bazos.cz/inzerat/1/x.php?utm=1");
    }

    @Test
    void aNineDigitIdLeadingTheSlugIsNoPhoneWhenItIsTheListingId() {
      String url = "https://www.bezrealitky.cz/nemovitosti-byty-domy/723456789-nabidka-prodej";
      assertThat(PiiRedactor.redactUrl(url, "723456789")).isSameAs(url);
      assertThat(PiiRedactor.redactUrl(null)).isNull();
    }
  }

  /** FIX-C and the re-review of FIX-A: over- and under-redaction seen in live data. */
  @Nested
  class FixC {

    /**
     * After a cue: sentence starts, listing and feature vocabulary, towns, a line break or a full
     * stop. Every text stays as it is.
     */
    @ParameterizedTest
    @ValueSource(
        strings = {
          "Pro více informací volejte\nRádi Vám odpovíme.",
          "Pro více informací volejte. Rádi Vám odpovíme.",
          "Kontaktujte nás, Rádi Vám ukážeme",
          "Prodávající: Rádi Vám dům ukážeme",
          "Těšíme se na Vás, volejte\nTěšíme se.",
          "S pozdravem\nDěkujeme za zájem",
          "majitel: Byt je volný ihned",
          "Kontakt: Prohlídky kdykoliv",
          "Majitel Nabízí byt",
          "majitele Počet bytů celkem: 1",
          "Dle dohody s majiteli\nPočet bytů celkem: 1",
          "Přímý prodej od majitele: Neplatíte žádnou provizi",
          "Cena u makléře\nEvidenční číslo: 959639",
          "Financování a kontakt - Byt je možné financovat hypotékou",
          "majitel\nTato nemovitost je skvělá",
          "Dům čeká na svého nového majitele\nZateplená fasáda, nová okna.",
          "Prodej přímo od majitele\nRekonstrukce proběhla v roce 2019.",
          "Prodej od majitele: Elektrické vytápění, dům je zateplen.",
          "Kontakt\nPlynové topení, zateplení fasády.",
          "Prodávající: Zateplený dům po rekonstrukci.",
          "Prodej přímo od majitele Hlučín",
          "Prodám RD od majitele Bílovec - Lubojaty",
          "byt od majitele Petřvald u Karviné",
          "Prodávající Společenství vlastníků",
          "Prodávající Statutární město Ostrava",
          "Kontakt Kaufland Albert Lidl",
          "Kontaktujte Realitní kancelář Domov",
          "kontaktujte Makléře",
          "S pozdravem\nTým Reality Hlučín",
          "Prodávající\nNabízíme k prodeji",
        })
    void ordinaryWordsAfterACueStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          // weak cues: a title, a known given name or a surname in -ová
          "Prodej od majitele Petra Vzorka | Prodej od majitele " + NAME,
          "majitel Petr Vzorek nabízí | majitel " + NAME + " nabízí",
          "Kontakt: Ing. Xaver Pokus | Kontakt: " + NAME,
          "prodávající Ludoslava Ukázková | prodávající " + NAME,
          // a surname left after a placeholder, a middle word, an initial, many words, spacing
          "Kontaktní osoba: [jméno] Vzorkový | Kontaktní osoba: " + NAME,
          "Kontaktní osoba: [jméno] Vzorkový, tel. | Kontaktní osoba: " + NAME + ", tel.",
          "pan Tomáš Max Vzorek | pan " + NAME,
          "makléř Petr St. Vzorek | makléř " + NAME,
          "Petr St. Vzorek, makléř | " + NAME + ", makléř",
          "Kontaktní osoba: Jan Vzorek Testovací Pokusný Ukázka | Kontaktní osoba: " + NAME,
          "Volejte Ing.    Radoslav    Vzorek | Volejte " + NAME,
          // a signature on a line of its own after a strong cue
          "Vaše makléřka\\nIng. Xenie Ukázková\\nTel. | Vaše makléřka\\n" + NAME + "\\nTel.",
          // handles
          "Sledujte nás na @jana.ukazkova.reality a facebooku. | Sledujte nás na "
              + NAME
              + " a facebooku.",
          "RE/MAX Capital / @janukazkareality | RE/MAX Capital / " + NAME,
          "Pište na jan.vzorek@example.cz nebo @vzorek | Pište na " + EMAIL + " nebo " + NAME,
        })
    void namesAreRedacted(String in, String out) {
      String text = in.replace("\\n", "\n");
      String redacted = PiiRedactor.redact(text);
      assertThat(redacted).isEqualTo(out.replace("\\n", "\n"));
      assertThat(PiiRedactor.redact(redacted)).isEqualTo(redacted);
    }

    @Test
    void thinAndNonBreakingSpacesAreSpacesInANameButALineBreakIsNot() {
      assertThat(PiiRedactor.redact("Volejte Ing. Radoslav Vzorek, děkuji."))
          .isEqualTo("Volejte " + NAME + ", děkuji.");
      assertThat(PiiRedactor.redact("Volejte Ing. Radoslav Vzorek")).isEqualTo("Volejte " + NAME);
      assertThat(PiiRedactor.redact("Prodej od majitele\nRekonstrukce Bytu Rychle"))
          .isEqualTo("Prodej od majitele\nRekonstrukce Bytu Rychle");
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "Volejte 603 123 456 7 dní v týdnu | Volejte " + PHONE + " 7 dní v týdnu",
          "Mobil 603 123 456 24 hodin denně | Mobil " + PHONE + " 24 hodin denně",
          "Tel: 603 123 456 777 654 321 | Tel: " + PHONE + " " + PHONE,
          "603 123 456 - 777 654 321 | " + PHONE + " - " + PHONE,
          "Kontakt 603123456 777654321 | Kontakt " + PHONE + " " + PHONE,
          "volejte na číslo 603 12 34 56 8-20 h | volejte na číslo " + PHONE + " 8-20 h",
        })
    void aPhoneFollowedByMoreDigitsIsRedacted(String in, String out) {
      String redacted = PiiRedactor.redact(in);
      assertThat(redacted).isEqualTo(out);
      assertThat(PiiRedactor.redact(redacted)).isEqualTo(redacted);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "INS 23456/2023",
          "Insolvenční řízení sp. zn. KSOS 25 INS 23456/2023",
          "603 123 456 789 Kč",
          "Výměra 603 123 m2",
          "Pozemek 1 234 567 m2",
          "Rok 2019-2020, sleva 10 %",
        })
    void fileNumbersAndAmountsStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @Test
    void aLongWhitespaceRunIsLinear() {
      String spaces = " ".repeat(20_000) + "zavináč x";
      String tabs = "\t".repeat(20_000) + "tečka";
      assertTimeoutPreemptively(
          Duration.ofSeconds(1),
          () -> {
            PiiRedactor.redact(spaces);
            PiiRedactor.redact(tabs);
            PiiRedactor.redact(" ".repeat(19_000) + "a zavináč b tečka cz");
          });
    }
  }
}
