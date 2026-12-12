package cz.propertytracker.source.sreality;

import static cz.propertytracker.source.sreality.SrealityFixtures.FLATS;
import static cz.propertytracker.source.sreality.SrealityFixtures.HOUSES;
import static cz.propertytracker.source.sreality.SrealityFixtures.edited;
import static cz.propertytracker.source.sreality.SrealityFixtures.item;
import static cz.propertytracker.source.sreality.SrealityFixtures.total;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.GeoPoint;
import cz.propertytracker.source.ListingState;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Locality;
import cz.propertytracker.source.Price;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.SellerKind;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ObjectNode;

/** The sreality search (docs/PLAN.md §10.5) on the 0F list fixtures, through a fake session. */
class SrealityCrawlTest {

  final SrealityAdapter adapter = new SrealityAdapter(URI.create(SrealityFixtures.BASE));
  final CollectingSink sink = new CollectingSink();

  CrawlResult crawl(FakeHttpSession http) {
    return crawl(SrealityAdapter.FLATS, TestCrawlContext.of(http));
  }

  CrawlResult crawl(cz.propertytracker.source.Partition p, TestCrawlContext ctx) {
    return adapter.crawl(p, CrawlMode.FULL, ctx, sink);
  }

  ListingSummary summary(String id) {
    return sink.summaries().stream()
        .filter(s -> s.externalId().equals(id))
        .findFirst()
        .orElseThrow();
  }

  List<String> ids() {
    return sink.summaries().stream().map(ListingSummary::externalId).toList();
  }

  // --- mapping ----------------------------------------------------------------------------------

  @Test
  void theFlatsListMapsEveryItemInOneRequest() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json");

    CrawlResult r = crawl(http);

    assertThat(http.requested()).containsExactly(URI.create(FLATS));
    assertThat(r.siteTotal()).isEqualTo(40);
    assertThat(r.pagesFetched()).isEqualTo(1);
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.parseErrors()).isZero();
    assertThat(r.incompleteReason()).isNull();
    assertThat(sink.summaries()).hasSize(40);
    assertThat(sink.duplicates()).isZero();
    assertThat(ids().getFirst()).isEqualTo("9000000001");
    assertThat(ids().getLast()).isEqualTo("9000000040");
    assertThat(sink.summaries())
        .allSatisfy(s -> {
          assertThat(s.type()).isEqualTo(PropertyType.FLAT);
          assertThat(s.locality().region()).isEqualTo("MSK");
          assertThat(s.locality().district()).isNotNull();
          assertThat(s.location()).isNotNull();
          assertThat(s.usableAreaM2()).isPositive();
          assertThat(s.url()).startsWith("https://www.sreality.cz/detail/prodej/byt/");
          assertThat(s.url()).endsWith("/" + s.externalId());
          assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
          assertThat(s.subtype()).isNull();
          assertThat(s.landAreaM2()).isNull();
          // search items carry no premise name and no date
          assertThat(s.agencyName()).isNull();
          assertThat(s.sourceCreatedAt()).isNull();
        });
  }

  @Test
  void theFirstFlatItem() {
    crawl(new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json"));

    ListingSummary s = sink.summaries().getFirst();
    assertThat(s.externalId()).isEqualTo("9000000001");
    assertThat(s.url())
        .isEqualTo(
            "https://www.sreality.cz/detail/prodej/byt/3+1/ostrava-modelova-ukazkova/9000000001");
    assertThat(s.title()).isEqualTo("Prodej bytu 3+1 65 m²");
    assertThat(s.disposition()).isEqualTo("3+1");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("65");
    assertThat(s.locality())
        .isEqualTo(
            new Locality("Ukázková, Ostrava - Modelová", "Ostrava", "Ostrava-město", "MSK", null));
    assertThat(s.location()).isEqualTo(new GeoPoint(49.783, 18.223));
    assertThat(s.price()).isEqualTo(Price.of(4_730_000));
    assertThat(s.sellerKind()).isEqualTo(SellerKind.AGENCY);
    assertThat(s.sellerGroupHash())
        .isEqualTo(TestCrawlContext.of(new FakeHttpSession()).pseudonymize("90000001"))
        .hasSize(64);
    assertThat(s.agencyRef()).isNull();
  }

  @Test
  void aListingWithoutStreetOrCityPartKeepsTheSlugHyphens() {
    crawl(new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json"));

    ListingSummary s = summary(SrealityFixtures.DETAIL_ID);
    assertThat(s.url()).isEqualTo(SrealityFixtures.DETAIL_URL);
    assertThat(s.locality())
        .isEqualTo(new Locality("Petřvald", "Petřvald", "Karviná", "MSK", null));
    assertThat(s.disposition()).isEqualTo("3+kk");
    assertThat(s.usableAreaM2()).isEqualByComparingTo("82");
    assertThat(s.price()).isEqualTo(Price.of(6_180_000));
  }

  @Test
  void priceZeroIsOnRequest() {
    crawl(new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json"));

    Price onRequest = summary("9000000012").price();
    assertThat(onRequest.onRequest()).isTrue();
    assertThat(onRequest.czk()).isNull();
    assertThat(onRequest.note()).isNull();
    assertThat(sink.summaries().stream().filter(s -> s.price().onRequest())).hasSize(1);
    assertThat(sink.summaries()).allSatisfy(s -> assertThat(s.price()).isNotNull());
  }

  @Test
  void flatDispositionsFollowTheCategorySubTable() {
    crawl(new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json"));

    Map<String, Long> counts =
        sink.summaries().stream()
            .collect(Collectors.groupingBy(ListingSummary::disposition, Collectors.counting()));
    assertThat(counts)
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "1+kk", 1L, "1+1", 2L, "2+kk", 12L, "2+1", 7L, "3+kk", 4L, "3+1", 8L, "4+kk", 3L,
                "4+1", 1L, "atyp", 2L));
    // the title says the same disposition for every item
    assertThat(sink.summaries())
        .allSatisfy(s -> {
          String shown = s.disposition().equals("atyp") ? "atypický" : s.disposition();
          assertThat(s.title()).contains(" " + shown + " ");
        });
    assertThat(summary("9000000036").url()).contains("/byt/atypicky/");
  }

  @Test
  void theHousesList() {
    FakeHttpSession http = new FakeHttpSession().on(HOUSES, "sreality", "houses_msk.json");

    CrawlResult r = crawl(SrealityAdapter.HOUSES, TestCrawlContext.of(http));

    assertThat(http.requested()).containsExactly(URI.create(HOUSES));
    assertThat(r.siteTotal()).isEqualTo(40);
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(sink.summaries()).hasSize(40);
    assertThat(ids().getFirst()).isEqualTo("9000000041");
    assertThat(ids().getLast()).isEqualTo("9000000080");
    assertThat(sink.summaries())
        .allSatisfy(s -> {
          assertThat(s.type()).isEqualTo(PropertyType.HOUSE);
          assertThat(s.disposition()).isNull();
          assertThat(s.landAreaM2()).isPositive();
          assertThat(s.url()).startsWith("https://www.sreality.cz/detail/prodej/dum/");
        });
    Map<String, Long> subtypes =
        sink.summaries().stream()
            .collect(Collectors.groupingBy(ListingSummary::subtype, Collectors.counting()));
    assertThat(subtypes).isEqualTo(Map.of("Rodinný", 36L, "Chata", 2L, "Chalupa", 2L));
    assertThat(
            sink.summaries().stream().filter(s -> s.price().onRequest()).map(s -> s.externalId()))
        .containsExactly("9000000063", "9000000068", "9000000069", "9000000070", "9000000074");

    ListingSummary first = sink.summaries().getFirst();
    assertThat(first.url())
        .isEqualTo("https://www.sreality.cz/detail/prodej/dum/rodinny/staric-staric-/9000000041");
    assertThat(first.title()).isEqualTo("Prodej rodinného domu 275 m², pozemek 799 m²");
    assertThat(first.usableAreaM2()).isEqualByComparingTo("275");
    assertThat(first.landAreaM2()).isEqualByComparingTo("799");
    assertThat(first.subtype()).isEqualTo("Rodinný");
    assertThat(first.locality())
        .isEqualTo(new Locality("Staříč", "Staříč", "Frýdek-Místek", "MSK", null));
    assertThat(first.price()).isEqualTo(Price.of(8_260_000));

    ListingSummary chalupa = summary("9000000059");
    assertThat(chalupa.subtype()).isEqualTo("Chalupa");
    assertThat(chalupa.landAreaM2()).isEqualByComparingTo("16300");
    assertThat(chalupa.locality().text()).isEqualTo("Slezské Rudoltice - Ukázková");
    assertThat(chalupa.url())
        .isEqualTo(
            "https://www.sreality.cz/detail/prodej/dum/chalupa/slezske-rudoltice-ukazkova-/9000000059");
    assertThat(summary("9000000062").subtype()).isEqualTo("Chata");
    assertThat(summary("9000000062").price()).isEqualTo(Price.of(2_520_000));
  }

  @Test
  void anItemWithoutPremiseIsAPrivateSeller() {
    crawl(
        SrealityAdapter.HOUSES,
        TestCrawlContext.of(new FakeHttpSession().on(HOUSES, "sreality", "houses_msk.json")));

    ListingSummary s = summary("9000000042");
    assertThat(s.sellerKind()).isEqualTo(SellerKind.PRIVATE);
    assertThat(s.sellerGroupHash()).isNull();
    assertThat(s.agencyName()).isNull();
    assertThat(sink.summaries().stream().filter(x -> x.sellerKind() == SellerKind.PRIVATE))
        .hasSize(4);
  }

  // --- guards -----------------------------------------------------------------------------------

  @Test
  void anItemOutsideRegion12IsNotEmittedAndTheCrawlIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                FLATS,
                edited(
                    "flats_msk.json",
                    root -> ((ObjectNode) item(root, 3).get("locality")).put("region_id", 10)));

    CrawlResult r = crawl(http);

    assertThat(r.incompleteReason())
        .isEqualTo("region-mismatch: 1 items outside locality_region_id 12");
    assertThat(r.itemsScanned()).isEqualTo(40);
    assertThat(r.siteTotal()).isEqualTo(40);
    assertThat(sink.summaries()).hasSize(39);
    assertThat(ids()).doesNotContain("9000000004");
  }

  @Test
  void anItemOfAnotherCategoryIsNotEmittedAndTheCrawlIsIncomplete() {
    // the houses list served for the flats partition: category_main_cb was ignored
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "sreality", "houses_msk.json");

    CrawlResult r = crawl(http);

    assertThat(r.incompleteReason())
        .isEqualTo("category-mismatch: 40 items not category_main_cb 1/category_type_cb 1");
    assertThat(sink.summaries()).isEmpty();
    assertThat(r.itemsScanned()).isEqualTo(40);
  }

  @Test
  void fewerItemsThanTheTotalIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS, edited("flats_msk.json", root -> total(root, 41)));

    CrawlResult r = crawl(http);

    assertThat(r.incompleteReason()).isEqualTo("count-mismatch: fetched 40 of total 41");
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.siteTotal()).isEqualTo(41);
    assertThat(sink.summaries()).hasSize(40);
  }

  @Test
  void moreItemsThanTheTotalIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS, edited("flats_msk.json", root -> total(root, 39)));

    CrawlResult r = crawl(http);

    assertThat(r.incompleteReason()).isEqualTo("count-mismatch: fetched 40 of total 39");
  }

  @Test
  void aTotalAboveTheLimitIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS, edited("flats_msk.json", root -> total(root, 2501)));

    CrawlResult r = crawl(http);

    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason())
        .isEqualTo("total-exceeds-limit: 2501 > 2500; count-mismatch: fetched 40 of total 2501");
    assertThat(SrealityAdapter.LIMIT).isLessThanOrEqualTo(SrealityAdapter.MAX_WINDOW);
  }

  @Test
  void aMissingTotalIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, edited("flats_msk.json", root -> root.remove("pagination")));

    CrawlResult r = crawl(http);

    assertThat(r.siteTotal()).isNull();
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.incompleteReason()).isEqualTo("no-total");
    assertThat(sink.summaries()).hasSize(40);
  }

  @ParameterizedTest
  @CsvSource({
    "34, ", // +17.6%
    "50, ", // -20% exactly
    "40, ",
    "33, 'total-jump: 40 vs previous 33 (±20%)'", // +21.2%
    "51, 'total-jump: 40 vs previous 51 (±20%)'", // -21.6%
    "0, ", // no usable previous total
  })
  void theTotalMustStayWithin20PercentOfThePreviousRun(int previous, String reason) {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json");

    CrawlResult r =
        crawl(
            SrealityAdapter.FLATS,
            TestCrawlContext.of(http).withPreviousSiteTotal(SrealityAdapter.FLATS, previous));

    assertThat(r.incompleteReason()).isEqualTo(reason);
    assertThat(sink.summaries()).hasSize(40);
  }

  @Test
  void anotherPartitionsPreviousTotalDoesNotCount() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json");

    CrawlResult r =
        crawl(
            SrealityAdapter.FLATS,
            TestCrawlContext.of(http).withPreviousSiteTotal(SrealityAdapter.HOUSES, 1500));

    assertThat(r.incompleteReason()).isNull();
  }

  @Test
  void aFailedFetchIsIncomplete() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(
                FLATS,
                uri -> {
                  throw new FetchFailedException(uri, 503, "503 three times", null);
                });

    CrawlResult r = crawl(http);

    assertThat(r.incompleteReason()).isEqualTo("fetch-failed: " + FLATS);
    assertThat(r.reachedEnd()).isFalse();
    assertThat(r.pagesFetched()).isZero();
    assertThat(sink.summaries()).isEmpty();
  }

  @Test
  void anUnexpectedStatusIsIncomplete() {
    CrawlResult r = crawl(new FakeHttpSession());

    assertThat(r.incompleteReason()).isEqualTo("unexpected-status 404: " + FLATS);
    assertThat(r.siteTotal()).isNull();
  }

  @Test
  void anUnparseableBodyIsIncomplete() {
    Function<URI, cz.propertytracker.crawl.http.HttpResponse> html =
        uri -> SrealityFixtures.response(uri, 200, "<html><body>consent</body></html>");
    CrawlResult r = crawl(new FakeHttpSession().on(FLATS, html));

    assertThat(r.incompleteReason()).isEqualTo("unparseable: " + FLATS);
    assertThat(r.parseErrors()).isEqualTo(1);
    assertThat(sink.summaries()).isEmpty();
  }

  @Test
  void anItemWithoutHashIdIsAParseError() {
    FakeHttpSession http =
        new FakeHttpSession()
            .on(FLATS, edited("flats_msk.json", root -> item(root, 0).remove("hash_id")));

    CrawlResult r = crawl(http);

    assertThat(r.parseErrors()).isEqualTo(1);
    assertThat(r.itemsScanned()).isEqualTo(39);
    assertThat(sink.summaries()).hasSize(39);
    // 39 of 40 scanned: the run's completeness tolerance decides
    assertThat(r.incompleteReason()).isNull();
  }

  @Test
  void maxPagesZeroFetchesNothing() {
    FakeHttpSession http = new FakeHttpSession().on(FLATS, "sreality", "flats_msk.json");

    CrawlResult r = crawl(SrealityAdapter.FLATS, TestCrawlContext.of(http).withMaxPages(0));

    assertThat(http.requested()).isEmpty();
    assertThat(r.incompleteReason()).isEqualTo("max-pages");
  }

  @Test
  void onlyFullModeAndItsOwnPartitions() {
    FakeHttpSession http = new FakeHttpSession();
    assertThat(adapter.code()).isEqualTo("sreality");
    assertThat(adapter.hosts()).containsExactly("www.sreality.cz");
    assertThat(adapter.modes()).containsExactly(CrawlMode.FULL);
    assertThat(adapter.partitions())
        .containsExactly(SrealityAdapter.FLATS, SrealityAdapter.HOUSES)
        .extracting(cz.propertytracker.source.Partition::key)
        .containsExactly("SALE/FLAT/MSK", "SALE/HOUSE/MSK");
    assertThatThrownBy(() ->
            adapter.crawl(SrealityAdapter.FLATS, CrawlMode.NEWEST, TestCrawlContext.of(http), sink))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(http.requested()).isEmpty();
  }
}
