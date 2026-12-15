package cz.propertytracker.source.idnes;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link IdnesAdapter#recognize}: pure URL parsing for the watchlist. */
class IdnesRecognizeTest {

  final IdnesAdapter adapter = new IdnesAdapter(URI.create("http://localhost:9"));

  @Test
  void aFlatUrl() {
    String url = "https://reality.idnes.cz/detail/prodej/byt/ukazka-19/6a449d8faaaa000000000056/";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("6a449d8faaaa000000000056", url, PropertyType.FLAT));
  }

  @Test
  void aHouseUrl() {
    String url = "https://reality.idnes.cz/detail/prodej/dum/hlucin/6a4e387daaaa000000000038/";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("6a4e387daaaa000000000038", url, PropertyType.HOUSE));
  }

  @Test
  void normalisedToHttpsWithoutQueryOrFragment() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "http://REALITY.idnes.cz/detail/prodej/byt/x-y/6A449D8FAAAA000000000056?utm_source=x#foto")))
        .contains(
            new UrlMatch(
                "6a449d8faaaa000000000056",
                "https://reality.idnes.cz/detail/prodej/byt/x-y/6a449d8faaaa000000000056/",
                PropertyType.FLAT));
  }

  @Test
  void aPlotUrlIsLand() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://reality.idnes.cz/detail/prodej/pozemek/hlucin/6a4e387daaaa000000000038/")))
        .map(UrlMatch::typeHint)
        .contains(PropertyType.LAND);
  }

  @Test
  void anotherCategoryHasNoTypeHint() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://reality.idnes.cz/detail/prodej/komercni/hlucin/6a4e387daaaa000000000038/")))
        .map(UrlMatch::typeHint)
        .contains(PropertyType.UNKNOWN);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/",
        "https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/?page=3",
        "https://reality.idnes.cz/",
        "https://reality.idnes.cz/detail/prodej/byt/ostrava/6a449d8f/",
        "https://reality.idnes.cz/detail/prodej/byt/ostrava/6a449d8faaaa000000000056x/",
        "https://reality.idnes.cz/makler/detail/anonym/6a449d8faaaa000000000056/",
        "https://www.sreality.cz/detail/prodej/byt/2+1/ostrava/6a449d8faaaa000000000056/",
        "https://reality.idnes.cz.example.com/detail/prodej/byt/x/6a449d8faaaa000000000056/",
        "https://example.com/detail/prodej/byt/x/6a449d8faaaa000000000056/",
        "ftp://reality.idnes.cz/detail/prodej/byt/x/6a449d8faaaa000000000056/",
        "mailto:info@example.invalid",
        // R1 (FIX-B): sales only
        "https://reality.idnes.cz/detail/pronajem/byt/ostrava-zabreh/6a449d8faaaa000000000056/",
        "https://reality.idnes.cz/detail/pronajem/dum/hlucin/6a4e387daaaa000000000038/",
      })
  void notAnIdnesListing(String url) {
    assertThat(adapter.recognize(URI.create(url))).isEmpty();
  }

  /** Re-review (FIX-D): only the offer segment tells a rental, never a locality ("…-rent"). */
  @Test
  void aRentalWordOutsideTheOfferSegmentIsASale() {
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://reality.idnes.cz/detail/prodej/byt/frydek-mistek-rent/"
                        + "657123456ab664d7f2088d22/")))
        .map(UrlMatch::externalId)
        .contains("657123456ab664d7f2088d22");
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://reality.idnes.cz/detail/prodej/byt/pronajem/657123456ab664d7f2088d22/")))
        .map(UrlMatch::externalId)
        .contains("657123456ab664d7f2088d22");
  }

  @Test
  void aUrlWithoutTheOfferIsRecognisedTheDetailChecksIt() {
    assertThat(
            adapter.recognize(
                URI.create("https://reality.idnes.cz/detail/6a449d8faaaa000000000056")))
        .map(UrlMatch::externalId)
        .contains("6a449d8faaaa000000000056");
  }

  @Test
  void nullIsNotRecognised() {
    assertThat(adapter.recognize(null)).isEmpty();
  }
}
