package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * The vendored front-end files are the upstream bytes: {@code .gitattributes} marks them {@code
 * -text} (no line-ending conversion), and this test pins their SHA-256 (base64, the form of an
 * {@code integrity="sha256-..."} attribute). A change that is not an upgrade fails here.
 *
 * <p>The Leaflet 1.9.4 values are the ones the upstream release (unpkg / the 1.9.4 zip) is recorded
 * with; {@code leaflet.css} is the CRLF original. The htmx value is the hash of the file as
 * vendored: <b>not yet compared with upstream</b> (no download was made); compare it with the
 * 2.0.11 release and drop this note.
 */
class VendoredFilesTest {

  static final String LEAFLET_JS = "20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo=";
  static final String LEAFLET_CSS = "p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=";

  /** htmx 2.0.11 as vendored; NOT YET COMPARED WITH UPSTREAM. */
  static final String HTMX = "1v3HXyBOa976mbab8ebUrGm4o2T3eSn0XBNHa0AA9xc=";

  static String sha256(String resource) throws Exception {
    try (InputStream in = VendoredFilesTest.class.getResourceAsStream(resource)) {
      assertThat(in).as(resource).isNotNull();
      return Base64.getEncoder()
          .encodeToString(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
    }
  }

  @Test
  void leafletJsIsTheUpstreamFile() throws Exception {
    assertThat(sha256("/static/vendor/leaflet-1.9.4/leaflet.js")).isEqualTo(LEAFLET_JS);
  }

  @Test
  void leafletCssIsTheUpstreamFileWithItsCrlfLineEndings() throws Exception {
    assertThat(sha256("/static/vendor/leaflet-1.9.4/leaflet.css")).isEqualTo(LEAFLET_CSS);
    try (InputStream in =
        VendoredFilesTest.class.getResourceAsStream("/static/vendor/leaflet-1.9.4/leaflet.css")) {
      String css = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
      assertThat(css).contains("\r\n");
      assertThat(css.replace("\r\n", "")).doesNotContain("\n");
    }
  }

  @Test
  void htmxIsTheFileThatWasVendored() throws Exception {
    assertThat(sha256("/static/vendor/htmx-2.0.11/htmx.min.js")).isEqualTo(HTMX);
  }

  @Test
  void gitattributesKeepsVendoredFilesUntouched() throws IOException {
    java.nio.file.Path file = java.nio.file.Path.of(".gitattributes");
    if (java.nio.file.Files.isRegularFile(file)) {
      assertThat(java.nio.file.Files.readAllLines(file))
          .contains("src/main/resources/static/vendor/** -text");
    }
  }
}
