package cz.propertytracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link Pseudonymizer} and {@link PiiRedactor}. */
class PrivacyTest {

  @Nested
  class PseudonymizerTest {

    @Test
    void isLowerHexHmacSha256OfTheRawId() throws Exception {
      Pseudonymizer p = new Pseudonymizer("test-hash-salt");
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec("test-hash-salt".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      String expected =
          HexFormat.of().formatHex(mac.doFinal("98000123".getBytes(StandardCharsets.UTF_8)));

      assertThat(p.pseudonymize("98000123")).isEqualTo(expected).matches("[0-9a-f]{64}");
    }

    @Test
    void stableAndSaltDependent() {
      Pseudonymizer a = new Pseudonymizer("salt-a");
      assertThat(a.pseudonymize("x")).isEqualTo(a.pseudonymize("x"));
      assertThat(a.pseudonymize("x")).isNotEqualTo(a.pseudonymize("y"));
      assertThat(a.pseudonymize("x")).isNotEqualTo(new Pseudonymizer("salt-b").pseudonymize("x"));
      assertThat(a.pseudonymize("x")).doesNotContain("x".repeat(2));
    }

    @Test
    void requiresASalt() {
      assertThatThrownBy(() -> new Pseudonymizer(" ")).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> new Pseudonymizer((String) null))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Nested
  class PiiRedactorTest {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "jan.novak@example.cz",
          "Jan.Novak+reality@example.org",
          "novak (at) seznam.cz",
          "novak[at]email.cz",
          "novak zavináč seznam.cz",
          "info&#64;example.invalid",
        })
    void emails(String email) {
      String out = PiiRedactor.redact("Pište na " + email + ", děkuji.");
      assertThat(out).isEqualTo("Pište na " + PiiRedactor.EMAIL_PLACEHOLDER + ", děkuji.");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "+420 603 123 456",
          "+420603123456",
          "00420 603 123 456",
          "+421 903 123 456",
          "603 123 456",
          "603123456",
          "603-123-456",
          "603 123 456",
          "603 12 34 56",
          "596 123 456",
        })
    void phones(String phone) {
      String out = PiiRedactor.redact("Volejte " + phone + " po 17. hodině.");
      assertThat(out).isEqualTo("Volejte " + PiiRedactor.PHONE_PLACEHOLDER + " po 17. hodině.");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Cena 4 510 000 Kč, 3+1, 68 m², 2. patro.",
          "Cena 250 000 000 Kč za celý areál.",
          "Pozemek 1 250 m2, zastavěná plocha 120 m2.",
          "Cena 3.200.000,- Kč",
          "Rok výstavby 1975, rekonstrukce 2019, PSČ 708 00.",
          "Číslo zakázky 923-NP00023.",
          "Vlastnictví osobní, 4 510 000 CZK",
          "Plocha 12 345 678 m2",
        })
    void pricesAreasAndCodesStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    /** Only standalone tokens are phones: IDs, URLs and references that contain digits stay. */
    @ParameterizedTest
    @ValueSource(
        strings = {
          // idnes ObjectIds (24 hex digits) that start with nine digits
          "123456789ab664d7f2088d22",
          "657123456ab664d7f2088d22",
          "Inzerát 657123456ab664d7f2088d22, Ostrava",
          "id=657123456ab664d7f2088d22",
          // sreality hash IDs (10 digits)
          "2345678901",
          "Inzerát 2345678901 je aktivní.",
          "https://www.sreality.cz/detail/prodej/byt/2+kk/ostrava/2345678901",
          // bazos IDs (9 digits) in URLs and paths
          "https://reality.bazos.cz/inzerat/900000025/byt-3-1-ostrava.php",
          "reality.bazos.cz/inzerat/900000025/byt-3-1-ostrava.php",
          "/inzerat/900000025/",
          "Viz www.example.test/inzerat?id=777123456.",
          "https://example.test/detail?id=900000025&page=2",
          // RE/MAX references
          "930-NP00030",
          "Číslo zakázky 930-NP00030.",
          // prices
          "6 290 000 Kč",
          "13 010 000",
          "Cena 13 010 000, 3+1, 2. patro.",
          // digits glued to letters are codes, not phones
          "Kód A777123456B",
        })
    void idsUrlsReferencesAndPricesStay(String text) {
      assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"+420 777 123 456", "777123456", "777 123 456"})
    void standalonePhonesAreRedacted(String phone) {
      String p = PiiRedactor.PHONE_PLACEHOLDER;
      assertThat(PiiRedactor.redact(phone)).isEqualTo(p);
      assertThat(PiiRedactor.redact("Tel. " + phone + ", volejte."))
          .isEqualTo("Tel. " + p + ", volejte.");
      assertThat(PiiRedactor.redact("(" + phone + ")")).isEqualTo("(" + p + ")");
      assertThat(PiiRedactor.redact("Kontakt:" + phone)).isEqualTo("Kontakt:" + p);
      assertThat(
              PiiRedactor.redact(
                  "Viz https://reality.bazos.cz/inzerat/900000025/ nebo volejte " + phone + "."))
          .isEqualTo("Viz https://reality.bazos.cz/inzerat/900000025/ nebo volejte " + p + ".");
    }

    @Test
    void emailsAreRedactedAlsoInsideUrls() {
      assertThat(PiiRedactor.redact("https://example.test/kontakt?mail=jan.novak@example.cz"))
          .isEqualTo("https://example.test/kontakt?mail=" + PiiRedactor.EMAIL_PLACEHOLDER);
    }

    @Test
    void jsonIdsAndUrlsStayIntact() {
      String json =
          "{\"id\":\"657123456ab664d7f2088d22\","
              + "\"url\":\"https://reality.bazos.cz/inzerat/900000025/byt.php\","
              + "\"ref\":\"930-NP00030\",\"hash\":\"2345678901\",\"price\":\"6 290 000 Kč\"}";
      assertThat(PiiRedactor.redactJsonObject(json)).isEqualTo(json);
    }

    @Test
    void nullAndEmptyStay() {
      assertThat(PiiRedactor.redact(null)).isNull();
      assertThat(PiiRedactor.redact("")).isEmpty();
    }

    @Test
    void jsonStringValuesAreRedactedAndTheObjectStaysValid() {
      String json =
          "{\"title\":\"Byt 2+kk, tel. 603 123 456\",\"n\":4510000,"
              + "\"contact\":{\"mail\":\"a.b@example.cz\",\"list\":[\"x\",\"777 888 999\",1]},"
              + "\"escaped\":\"+420\\u00a0603\\u00a0123\\u00a0456\"}";
      String out = PiiRedactor.redactJsonObject(json);
      assertThat(out)
          .contains("\"title\":\"Byt 2+kk, tel. [telefon]\"")
          .contains("\"n\":4510000")
          .contains("\"mail\":\"[e-mail]\"")
          .contains("[\"x\",\"[telefon]\",1]")
          .contains("\"escaped\":\"[telefon]\"")
          .doesNotContain("603")
          .doesNotContain("seznam");
    }

    @Test
    void invalidOrNonObjectJsonGivesNull() {
      assertThat(PiiRedactor.redactJsonObject("[1,2]")).isNull();
      assertThat(PiiRedactor.redactJsonObject("{not json")).isNull();
      assertThat(PiiRedactor.redactJsonObject("\"text\"")).isNull();
      assertThat(PiiRedactor.redactJsonObject(null)).isNull();
      assertThat(PiiRedactor.redactJsonObject("{}")).isEqualTo("{}");
    }
  }
}
