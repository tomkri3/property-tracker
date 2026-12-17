package cz.propertytracker.support;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.HttpResponse;
import java.net.URI;
import org.junit.jupiter.api.Test;

/** {@link FixtureLoader} reads package 0F's layout: {@code <stem>.headers} and headers-only. */
class FixtureLoaderTest {

  @Test
  void stemSidecarGivesStatusAndHeaders() {
    HttpResponse r = FixtureLoader.load("bazos", "detail_900000001.html");
    assertThat(r.status()).isEqualTo(200);
    assertThat(r.header("content-type")).contains("text/html; charset=UTF-8");
    assertThat(r.header("X-Robots-Tag"))
        .contains("unavailable_after: Wed, 09 Dec 2026 00:51:42 GMT");
    assertThat(r.header("Last-Modified")).isPresent();
    assertThat(r.body()).isNotEmpty();
  }

  @Test
  void non200StatusLineIsRead() {
    assertThat(FixtureLoader.load("idnes", "detail_404.html").status()).isEqualTo(404);
    assertThat(FixtureLoader.load("remax", "detail-dropped-900063.html").status()).isEqualTo(410);
  }

  @Test
  void headersOnlyRedirectFixtureHasEmptyBody() {
    assertThat(FixtureLoader.exists("idnes", "list_byty_p71")).isTrue();
    HttpResponse r = FixtureLoader.load("idnes", "list_byty_p71");
    assertThat(r.status()).isEqualTo(302);
    assertThat(r.header("Location"))
        .contains("https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/?page=70");
    assertThat(r.body()).isEmpty();

    HttpResponse relative = FixtureLoader.load("bezrealitky", "detail_9000033_noslug");
    assertThat(relative.status()).isEqualTo(308);
    assertThat(relative.header("location")).get().asString().startsWith("/nemovitosti-byty-domy/");

    HttpResponse byFullName = FixtureLoader.load("bazos", "detail_301.headers");
    assertThat(byFullName.status()).isEqualTo(301);
    assertThat(byFullName.body()).isEmpty();
  }

  @Test
  void lowerCaseHeaderNamesAreCaseInsensitive() {
    HttpResponse r = FixtureLoader.load("robots", "sreality.txt");
    assertThat(r.header("Content-Type")).contains("text/plain; charset=utf-8");
    assertThat(r.text()).contains("Disallow: /");
  }

  @Test
  void requestUriCanBeGiven() {
    URI uri = URI.create("http://localhost:1234/robots.txt");
    assertThat(FixtureLoader.load("robots", "idnes.txt", uri).requestUri()).isEqualTo(uri);
  }

  @Test
  void missingFixtureDoesNotExist() {
    assertThat(FixtureLoader.exists("idnes", "no_such_page.html")).isFalse();
  }

  @Test
  void parseSidecarKeepsColonsInValuesAndLastBlockWins() {
    FixtureLoader.Sidecar s =
        FixtureLoader.parseSidecar(
            "HTTP/1.1 301 Moved\nLocation: /a\n\nHTTP/2 200\nX-Robots-Tag: unavailable_after: x\n");
    assertThat(s.status()).isEqualTo(200);
    assertThat(s.headers()).containsOnlyKeys("X-Robots-Tag");
    assertThat(s.headers().get("X-Robots-Tag")).containsExactly("unavailable_after: x");
  }
}
