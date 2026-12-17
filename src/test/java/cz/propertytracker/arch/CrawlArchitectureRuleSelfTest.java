package cz.propertytracker.arch;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/**
 * {@link CrawlArchitectureTest}'s adapter rules are not vacuous: they reject test-only classes in
 * {@code ..source..} that touch persistence or do network I/O themselves, and accept one that only
 * uses the HTTP contract and the helpers.
 */
class CrawlArchitectureRuleSelfTest {

  @Test
  void theAdapterRuleCatchesAViolation() throws Exception {
    JavaClasses bad =
        new ClassFileImporter()
            .importClasses(
                Class.forName("cz.propertytracker.source.archviolation.PersistingAdapter"));
    assertThatThrownBy(() -> CrawlArchitectureTest.adaptersNeverTouchPersistence.check(bad))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("JdbcClient")
        .hasMessageContaining("ListingRepository")
        .hasMessageContaining("CrawlRunner")
        .message()
        .doesNotContain("<cz.propertytracker.crawl.http.HttpSession>");

    JavaClasses good =
        new ClassFileImporter()
            .importClasses(Class.forName("cz.propertytracker.source.archviolation.CleanAdapter"));
    assertThatCode(() -> CrawlArchitectureTest.adaptersNeverTouchPersistence.check(good))
        .doesNotThrowAnyException();
  }

  @Test
  void theNetworkRuleCatchesEveryWayAroundTheClient() throws Exception {
    JavaClasses bad =
        new ClassFileImporter()
            .importClasses(
                Class.forName("cz.propertytracker.source.archviolation.NetworkingAdapter"));
    assertThatThrownBy(() -> CrawlArchitectureTest.adaptersDoNoNetworkIo.check(bad))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Jsoup.connect")
        .hasMessageContaining("Jsoup.parse(java.net.URL, int)")
        .hasMessageContaining("URL.openConnection")
        .hasMessageContaining("URL.openStream")
        .hasMessageContaining("java.net.http.HttpClient")
        .hasMessageContaining("java.net.HttpURLConnection")
        .hasMessageContaining("org.apache.hc.client5");

    JavaClasses good =
        new ClassFileImporter()
            .importClasses(Class.forName("cz.propertytracker.source.archviolation.CleanAdapter"));
    assertThatCode(() -> CrawlArchitectureTest.adaptersDoNoNetworkIo.check(good))
        .doesNotThrowAnyException();
  }
}
