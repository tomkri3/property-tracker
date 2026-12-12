package cz.propertytracker.source.bezrealitky;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link BezrealitkyAdapter#recognize}: pure URL parsing for the watchlist. */
class BezrealitkyRecognizeTest {

  static final String DETAIL = "https://www.bezrealitky.cz/nemovitosti-byty-domy/";

  final BezrealitkyAdapter adapter = new BezrealitkyAdapter(URI.create("http://localhost:9"));

  @Test
  void aFlatUrl() {
    String url = DETAIL + "9000033-nabidka-prodej-bytu-testovaci-ostrava";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("9000033", url, PropertyType.FLAT));
  }

  @Test
  void aHouseUrl() {
    String url = DETAIL + "9000010-nabidka-prodej-domu-ukazkova-ostrava";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("9000010", url, PropertyType.HOUSE));
    String noStreet = DETAIL + "9000046-nabidka-prodej-domu";
    assertThat(adapter.recognize(URI.create(noStreet)))
        .contains(new UrlMatch("9000046", noStreet, PropertyType.HOUSE));
  }

  @Test
  void theBareIdHasNoTypeHint() {
    assertThat(adapter.recognize(URI.create(DETAIL + "9000033")))
        .contains(new UrlMatch("9000033", DETAIL + "9000033", PropertyType.UNKNOWN));
  }

  @Test
  void normalisedToHttpsWwwWithoutQueryFragmentOrSlash() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "http://BEZREALITKY.cz/nemovitosti-byty-domy/9000033-Nabidka-Prodej-Bytu-Testovaci-Ostrava/?utm_source=x#foto")))
        .contains(
            new UrlMatch(
                "9000033",
                DETAIL + "9000033-nabidka-prodej-bytu-testovaci-ostrava",
                PropertyType.FLAT));
  }

  @ParameterizedTest
  @CsvSource({
    "9000033-nabidka-prodej-bytu-u-domu-ostrava, FLAT",
    "9000033-nabidka-prodej-domu-ostrava, HOUSE",
    "9000033-nabidka-prodej-pozemku-u-domu, UNKNOWN",
    "9000033-nabidka-prodej-rekreacniho-objektu-ostrava, UNKNOWN",
    "9000033-ostrava, UNKNOWN",
  })
  void theTypeHintIsTheWordAfterTheOffer(String uri, PropertyType hint) {
    assertThat(adapter.recognize(URI.create(DETAIL + uri))).map(UrlMatch::typeHint).contains(hint);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://www.bezrealitky.cz/vypis/nabidka-prodej/byt/moravskoslezsky-kraj",
        "https://www.bezrealitky.cz/vypis/nabidka-prodej/byt/moravskoslezsky-kraj?page=2",
        "https://www.bezrealitky.cz/",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/abc-nabidka-prodej-bytu",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/0123-nabidka-prodej-bytu",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-x/fotky",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-x%20y",
        "https://www.bezrealitky.cz/detail/9000033",
        "https://api.bezrealitky.cz/nemovitosti-byty-domy/9000033",
        "https://www.bezrealitky.cz.example.com/nemovitosti-byty-domy/9000033",
        "https://reality.idnes.cz/nemovitosti-byty-domy/9000033",
        "ftp://www.bezrealitky.cz/nemovitosti-byty-domy/9000033",
        "mailto:info@example.invalid",
        // R1 (FIX-B): sales only, where the slug tells
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-pronajem-bytu-testovaci-ostrava",
        "https://www.bezrealitky.cz/nemovitosti-byty-domy/9000033-nabidka-podnajem-bytu-ostrava",
      })
  void notABezrealitkyAdvert(String url) {
    assertThat(adapter.recognize(URI.create(url))).isEmpty();
  }

  /** Re-review (FIX-D): only the leading offer words tell a rental, not "vhodný k pronájmu". */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "9000033-nabidka-prodej-bytu-vhodny-k-pronajmu-ostrava",
        "9000033-nabidka-prodej-bytu-pronajem-do-2027-ostrava",
        "9000033-nabidka-prodej-domu-rent-ostrava",
      })
  void aRentalWordAfterASaleOfferIsASale(String uri) {
    assertThat(adapter.recognize(URI.create(DETAIL + uri)))
        .map(UrlMatch::externalId)
        .contains("9000033");
  }

  @Test
  void nullIsNotRecognised() {
    assertThat(adapter.recognize(null)).isEmpty();
  }
}
