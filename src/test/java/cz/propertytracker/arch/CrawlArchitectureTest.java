package cz.propertytracker.arch;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.core.domain.properties.HasParameterTypes.Predicates.rawParameterTypes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.net.Socket;
import java.net.URL;
import java.net.URLConnection;
import org.jsoup.Jsoup;

/**
 * Package 0B's architecture rules. Adapters ({@code ..source..}) never touch persistence: no
 * dependency on the lifecycle ({@code ..listing..}), the crawl framework ({@code ..crawl..} except
 * the HTTP contract in {@code crawl.http}), JDBC, Spring JDBC/transactions or Flyway. Adapters do
 * no network I/O of their own: every request goes through {@code crawl.http} (pacing, robots.txt,
 * request cap, host policy, cooldown). The HTTP client does not depend on the layers above it.
 */
@AnalyzeClasses(
    packages = "cz.propertytracker",
    importOptions = ImportOption.DoNotIncludeTests.class)
class CrawlArchitectureTest {

  @ArchTest
  static final ArchRule adaptersNeverTouchPersistence =
      noClasses()
          .that()
          .resideInAPackage("cz.propertytracker.source..")
          .should()
          .dependOnClassesThat(
              resideInAnyPackage(
                      "cz.propertytracker.listing..",
                      "cz.propertytracker.api..",
                      "java.sql..",
                      "javax.sql..",
                      "org.springframework.jdbc..",
                      "org.springframework.transaction..",
                      "org.springframework.dao..",
                      "org.flywaydb..",
                      "org.postgresql..")
                  .or(
                      resideInAPackage("cz.propertytracker.crawl..")
                          .and(not(resideInAPackage("cz.propertytracker.crawl.http")))))
          .because("adapters only parse and fetch; the lifecycle (package 0B) persists");

  /**
   * Only {@code crawl.http} does network I/O (FIX-A, R2 item 11). Adapters parse what {@code
   * HttpSession} fetched; they never open a connection: no {@code Jsoup.connect}, no {@code
   * Jsoup.parse(URL, int)}, no {@code java.net.http}, no {@code URL#openConnection} / {@code
   * openStream} / {@code getContent}, no {@code URLConnection} / {@code HttpURLConnection} / {@code
   * Socket}, no Apache HttpClient and no Spring HTTP clients.
   */
  @ArchTest
  static final ArchRule adaptersDoNoNetworkIo =
      noClasses()
          .that()
          .resideInAPackage("cz.propertytracker.source..")
          .should()
          .callMethodWhere(target(owner(assignableTo(Jsoup.class))).and(target(name("connect"))))
          .orShould()
          .callMethodWhere(
              target(owner(assignableTo(Jsoup.class)))
                  .and(target(name("parse")))
                  .and(target(rawParameterTypes(URL.class, int.class))))
          .orShould()
          .callMethodWhere(
              target(owner(assignableTo(URL.class)))
                  .and(target(nameMatching("openConnection|openStream|getContent"))))
          .orShould()
          .dependOnClassesThat(
              resideInAnyPackage(
                      "java.net.http..",
                      "org.apache.hc..",
                      "org.apache.http..",
                      "org.springframework.web.client..",
                      "org.springframework.web.reactive..",
                      "okhttp3..")
                  .or(assignableTo(URLConnection.class))
                  .or(assignableTo(Socket.class))
                  .or(assignableTo(org.jsoup.Connection.class)))
          .because(
              "only crawl.http fetches: pacing, robots.txt, caps and the host policy live there");

  @ArchTest
  static final ArchRule httpClientStaysBelowTheCrawlFramework =
      noClasses()
          .that()
          .resideInAPackage("cz.propertytracker.crawl.http..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "cz.propertytracker.crawl",
              "cz.propertytracker.listing..",
              "cz.propertytracker.api..",
              "org.springframework.jdbc..")
          .because("the HTTP client is a leaf the runner and the adapters use");

  @ArchTest
  static final ArchRule lifecycleDoesNotDependOnTheRunnerOrTheApi =
      noClasses()
          .that()
          .resideInAPackage("cz.propertytracker.listing..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("cz.propertytracker.crawl", "cz.propertytracker.api..")
          .because("the runner calls the lifecycle, not the other way round");
}
