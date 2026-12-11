package cz.propertytracker;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.FetchOptions;
import cz.propertytracker.crawl.http.HostNotAllowedException;
import cz.propertytracker.crawl.http.HttpResponse;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.crawl.http.PoliteHttpClient;
import cz.propertytracker.crawl.http.RequestBudgetExceededException;
import cz.propertytracker.crawl.http.RobotsDisallowedException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.CrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSink;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.OfferType;
import cz.propertytracker.source.Partition;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.source.SellerKind;
import cz.propertytracker.source.SourceAdapter;
import cz.propertytracker.source.UpsertOutcome;
import cz.propertytracker.source.UrlMatch;

/**
 * The frozen contract types depend on the JDK and each other only: no Jackson (Boot 4 ships Jackson
 * 3), no Spring, no JDBC. Package 0B adds its own architecture rules in its own class.
 */
@AnalyzeClasses(
    packages = "cz.propertytracker",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ContractArchTest {

  static final Class<?>[] CONTRACT_TYPES = {
    OfferType.class,
    PropertyType.class,
    CrawlMode.class,
    ListingState.class,
    SellerKind.class,
    UpsertOutcome.class,
    Partition.class,
    Price.class,
    GeoPoint.class,
    Locality.class,
    ListingSummary.class,
    ListingDetail.class,
    BuildingFeatures.class,
    DetailResult.class,
    CrawlResult.class,
    ListingSink.class,
    ListingRef.class,
    UrlMatch.class,
    CrawlContext.class,
    SourceAdapter.class,
    RemovalEvidence.class,
    PoliteHttpClient.class,
    HttpSession.class,
    FetchOptions.class,
    HttpResponse.class,
    SourceBlockedException.class,
    RobotsDisallowedException.class,
    HostNotAllowedException.class,
    RequestBudgetExceededException.class,
    FetchFailedException.class,
  };

  @ArchTest
  static final ArchRule contractsDependOnTheJdkOnly =
      noClasses()
          .that()
          .belongToAnyOf(CONTRACT_TYPES)
          .should()
          .dependOnClassesThat()
          .resideOutsideOfPackages(
              "java..", "cz.propertytracker.source", "cz.propertytracker.crawl.http")
          .because("contract signatures must stay free of Jackson, Spring and JDBC types");
}
