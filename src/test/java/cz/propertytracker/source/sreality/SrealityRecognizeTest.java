package cz.propertytracker.source.sreality;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link SrealityAdapter#recognize}: pure URL parsing for the watchlist, which must recognise
 * sreality URLs while the source is disabled. No request is made.
 */
class SrealityRecognizeTest {

  final SrealityAdapter adapter = new SrealityAdapter(URI.create(SrealityFixtures.BASE));

  @Test
  void aFlatUrl() {
    assertThat(adapter.recognize(URI.create(SrealityFixtures.DETAIL_URL)))
        .contains(new UrlMatch("9000000006", SrealityFixtures.DETAIL_URL, PropertyType.FLAT));
  }

  @Test
  void aHouseUrl() {
    String url = "https://www.sreality.cz/detail/prodej/dum/rodinny/staric-staric-/9000000041";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("9000000041", url, PropertyType.HOUSE));
  }

  @Test
  void theCrawledUrlsAreRecognisedAsThemselves() {
    String url =
        "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-modelova-ukazkova/9000000001";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("9000000001", url, PropertyType.FLAT));
  }

  @Test
  void normalisedToHttpsWwwWithoutQueryFragmentOrTrailingSlash() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "http://SREALITY.cz/detail/prodej/byt/3%2Bkk/petrvald-petrvald-/9000000006/"
                        + "?utm_source=x#foto")))
        .contains(new UrlMatch("9000000006", SrealityFixtures.DETAIL_URL, PropertyType.FLAT));
  }

  @Test
  void anotherCategoryHasNoTypeHint() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://www.sreality.cz/detail/prodej/pozemek/bydleni/petrvald-petrvald-/123456789")))
        .map(UrlMatch::typeHint)
        .contains(PropertyType.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://www.sreality.cz/",
        "https://www.sreality.cz/hledani/prodej/byty/moravskoslezsky-kraj",
        "https://www.sreality.cz/api/v1/estates/9000000006",
        "https://www.sreality.cz/detail/pronajem/byt/3+kk/petrvald-petrvald-/9000000006",
        "https://www.sreality.cz/detail/prodej/byt/9000000006",
        "https://www.sreality.cz/detail/prodej/byt/3+kk/petrvald-petrvald-/09000000006",
        "https://www.sreality.cz/detail/prodej/byt/3+kk/petrvald-petrvald-/9000000006x",
        "https://www.sreality.cz/detail/prodej/byt/3+kk/petrvald-petrvald-/x",
        "https://www.sreality.cz.example.com/detail/prodej/byt/3+kk/x/9000000006",
        "https://example.com/detail/prodej/byt/3+kk/x/9000000006",
        "https://reality.idnes.cz/detail/prodej/byt/ostrava/aaaa00000000000000000001/",
        "ftp://www.sreality.cz/detail/prodej/byt/3+kk/x/9000000006",
        "mailto:info@example.invalid",
      })
  void notASrealityListing(String url) {
    assertThat(adapter.recognize(URI.create(url))).isEmpty();
  }

  @Test
  void nullIsNotRecognised() {
    assertThat(adapter.recognize(null)).isEmpty();
  }
}
