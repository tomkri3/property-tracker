package cz.propertytracker.source.remax;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.UrlMatch;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link RemaxAdapter#recognize}: watchlist URLs (docs/PLAN.md §7a). */
class RemaxRecognizeTest {

  final RemaxAdapter adapter = new RemaxAdapter(URI.create("http://localhost:9"));

  @Test
  void aFlatUrl() {
    String url =
        "https://www.remax-czech.cz/reality/detail/900124/prodej-bytu-4-1-v-druzstevnim-vlastnictvi-81-m2-bruntal";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("900124", url, PropertyType.FLAT));
  }

  @Test
  void aHouseUrl() {
    String url = "https://www.remax-czech.cz/reality/detail/900121/prodej-domu-105-m2-ostrava";
    assertThat(adapter.recognize(URI.create(url)))
        .contains(new UrlMatch("900121", url, PropertyType.HOUSE));
  }

  @Test
  void withoutASlugTheTypeIsUnknown() {
    assertThat(adapter.recognize(URI.create("https://www.remax-czech.cz/reality/detail/900124/")))
        .contains(
            new UrlMatch(
                "900124",
                "https://www.remax-czech.cz/reality/detail/900124/",
                PropertyType.UNKNOWN));
    assertThat(adapter.recognize(URI.create("https://www.remax-czech.cz/reality/detail/900124")))
        .contains(
            new UrlMatch(
                "900124",
                "https://www.remax-czech.cz/reality/detail/900124/",
                PropertyType.UNKNOWN));
  }

  @Test
  void normalisedToHttpsWwwWithoutQueryFragmentOrTrailingSlash() {
    String canonical = "https://www.remax-czech.cz/reality/detail/900112/prodej-bytu-3-kk-havirov";
    assertThat(
            adapter.recognize(
                URI.create(
                    "http://WWW.Remax-Czech.cz/reality/detail/900112/prodej-bytu-3-kk-havirov/?utm_source=x#foto")))
        .contains(new UrlMatch("900112", canonical, PropertyType.FLAT));
    assertThat(
            adapter.recognize(
                URI.create(
                    "https://remax-czech.cz/reality/detail/900112/prodej-bytu-3-kk-havirov")))
        .contains(new UrlMatch("900112", canonical, PropertyType.FLAT));
  }

  @Test
  void theCanonicalUrlOfACardIsTheCardUrl() {
    RemaxListPage.Card card = RemaxListPageTest.page("msk-houses-p1.html").cards().getFirst();
    assertThat(adapter.recognize(URI.create(card.summary().url())))
        .contains(new UrlMatch(card.id(), card.summary().url(), PropertyType.HOUSE));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://www.remax-czech.cz/reality/byty/prodej/moravskoslezky-kraj/?stranka=2",
        "https://www.remax-czech.cz/reality/detail/abc/prodej-bytu",
        "https://www.remax-czech.cz/reality/en/detail/900124/flat",
        "https://www.remax-czech.cz/reality/realitka-alfa/",
        "https://www.remax-czech.cz/",
        "https://reality.idnes.cz/detail/prodej/byt/x/6a449d8faaaa000000000056/",
        "https://evil.example/reality/detail/900124/prodej-bytu",
        "ftp://www.remax-czech.cz/reality/detail/900124/",
        "mailto:info@example.invalid",
      })
  void otherUrlsAreNotRecognised(String url) {
    assertThat(adapter.recognize(URI.create(url))).isEmpty();
  }

  /**
   * Re-review (FIX-D): the slug never decides the offer ("…-moznost-pronajmu", "…-s-najemnikem" and
   * "…-rent-…" are sales); the page does (RemaxDetailTest.aRentalPageIsNotASale).
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "prodej-bytu-2-kk-46-m2-ostrava-moznost-pronajmu",
        "prodej-bytu-2-kk-ostrava-rent-house",
        "prodej-bytu-1-kk-s-najemnikem",
        "pronajem-bytu-2-kk-52-m2-ostrava",
      })
  void theSlugNeverDecidesTheOffer(String slug) {
    assertThat(
            adapter.recognize(
                URI.create("https://www.remax-czech.cz/reality/detail/900003/" + slug)))
        .map(UrlMatch::externalId)
        .contains("900003");
  }
}
