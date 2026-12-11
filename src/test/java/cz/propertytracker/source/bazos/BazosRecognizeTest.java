package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link BazosAdapter#recognize}: pure URL parsing for the watchlist. */
class BazosRecognizeTest {

  final BazosAdapter adapter = new BazosAdapter(URI.create("http://localhost:9"));

  @Test
  void aFlatUrl() {
    String url =
        "https://reality.bazos.cz/inzerat/900000025/prodam-byt-3-1-v-trinci-testovaci-inzerat.php";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(
            new UrlMatch(
                "900000025",
                "https://reality.bazos.cz/inzerat/900000025/x.php",
                PropertyType.FLAT));
  }

  @Test
  void normalisedToHttpsWithoutQueryOrFragment() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "http://REALITY.bazos.cz/inzerat/900000014/prodej-domu-5-1-v-kuncicich-pod-ondrejnikem.php?utm=x#foto")))
        .contains(
            new UrlMatch(
                "900000014",
                "https://reality.bazos.cz/inzerat/900000014/x.php",
                PropertyType.HOUSE));
  }

  @Test
  void withoutASlug() {
    assertThat(adapter.recognize(URI.create("https://reality.bazos.cz/inzerat/900000014/")))
        .contains(
            new UrlMatch(
                "900000014",
                "https://reality.bazos.cz/inzerat/900000014/x.php",
                PropertyType.UNKNOWN));
    assertThat(adapter.recognize(URI.create("https://reality.bazos.cz/inzerat/900000014")))
        .map(UrlMatch::externalId)
        .contains("900000014");
  }

  @ParameterizedTest
  @CsvSource({
    "prodej-bytu-v-os-vl-2-1-63-m2-s-balkonem-modelova-ul.php, FLAT",
    "garsonka-ostrava-poruba.php, FLAT",
    "prodej-domu-1000m2-pokusna-87.php, HOUSE",
    "prodej-rd-4kk1045-m2-s-pozemkem.php, HOUSE",
    "chalupa-v-beskydech.php, HOUSE",
    "byt-v-rodinnem-dome-ale-taky-prodej-domu-2-1-vzorova-52.php, UNKNOWN",
    "prodej-3kk-ostrava.php, UNKNOWN",
    "pozemek-hlucin.php, UNKNOWN",
  })
  void theTypeHintOnlyWhenTheSlugIsObvious(String slug, PropertyType hint) {
    assertThat(adapter.recognize(URI.create("https://reality.bazos.cz/inzerat/1/" + slug)))
        .map(UrlMatch::typeHint)
        .contains(hint);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://reality.bazos.cz/prodam/byt/",
        "https://reality.bazos.cz/prodam/byt/40/",
        "https://reality.bazos.cz/inzeraty/x/",
        "https://reality.bazos.cz/inzerat/abc/x.php",
        "https://auto.bazos.cz/inzerat/900000025/x.php",
        "https://www.bazos.cz/inzerat/900000025/x.php",
        "https://reality.bazos.sk/inzerat/900000025/x.php",
        "ftp://reality.bazos.cz/inzerat/900000025/x.php",
        "https://reality.idnes.cz/detail/prodej/byt/x/6a449d8faaaa000000000056/",
      })
  void otherUrlsAreNotRecognised(String url) {
    assertThat(adapter.recognize(URI.create(url))).isEmpty();
  }

  /**
   * Re-review (FIX-D): the slug is the seller's free text. Live sales were titled "Prodej bytu …"
   * under a {@code pronajem-bytu-…} slug, and "vhodný k pronájmu" is a sale. Only the page tells
   * (BazosDetailTest.aSaleUnderARentalSlugIsActive, aRentalAdIsNotASale).
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "pronajem-bytu-21-44-m-ul-habrova-trinec.php",
        "prodam-byt-21-vhodny-k-pronajmu.php",
        "prodam-byt-21-pronajmuty-do-2027.php",
        "pronajmu-byt-2-kk-havirov.php",
      })
  void theSlugNeverDecidesTheOffer(String slug) {
    assertThat(adapter.recognize(URI.create("https://reality.bazos.cz/inzerat/900000025/" + slug)))
        .map(UrlMatch::externalId)
        .contains("900000025");
  }

  @Test
  void relativeAndNull() {
    assertThat(adapter.recognize(URI.create("/inzerat/900000025/x.php"))).isEmpty();
    assertThat(adapter.recognize(null)).isEmpty();
  }
}
