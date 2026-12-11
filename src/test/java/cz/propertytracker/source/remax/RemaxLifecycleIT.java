package cz.propertytracker.source.remax;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.listing.ListingLifecycleService;
import cz.propertytracker.listing.ListingLifecycleService.CrawlScope;
import cz.propertytracker.listing.RunSink;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.CrawlResult;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.RemovalEvidence;
import cz.propertytracker.support.FixtureLoader;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The RE/MAX adapter's output through the real lifecycle on PostGIS: a sold card in a FULL crawl
 * gives SOLD_CONFIRMED and keeps the last asking price (rules 1 and 7), and a RECONCILE crawl
 * followed by the lifecycle's reconcile step marks the listings it hides as reserved (rule 9).
 */
@CrawlIntegrationTest
class RemaxLifecycleIT {

  static final String BASE = "https://www.remax-czech.cz";
  static final String FLATS = BASE + "/reality/byty/prodej/moravskoslezky-kraj/";
  static final Pattern CARD_START =
      Pattern.compile("<div class=\"pl-items__item(?: pl-items__item--sold)?\"");

  @Autowired ListingLifecycleService lifecycle;
  @Autowired JdbcClient jdbc;

  final RemaxAdapter adapter = new RemaxAdapter(URI.create(BASE));
  long runId = 100;

  @BeforeEach
  void clean() {
    jdbc.sql("delete from listing where source = 'remax'").update();
    jdbc.sql("delete from crawl_run where source = 'remax'").update();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql("select * from listing where source = 'remax' and external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  long priceRows(String externalId) {
    return jdbc.sql(
            "select count(*) from listing_price p join listing l on l.id = p.listing_id"
                + " where l.source = 'remax' and l.external_id = :e")
        .param("e", externalId)
        .query(Long.class)
        .single();
  }

  /** One list page as the whole crawl (one page of the partition). */
  CrawlResult crawl(CrawlMode mode, String query, String html, Instant start) {
    FakeHttpSession http =
        new FakeHttpSession().on(FLATS + query, uri -> RemaxCrawlTest.html(uri, html));
    RunSink sink =
        lifecycle.openSink(
            new CrawlScope("remax", RemaxAdapter.FLATS, mode, runId++, start, false));
    CrawlResult r =
        adapter.crawl(RemaxAdapter.FLATS, mode, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(sink.errors()).isZero();
    return r;
  }

  /** {@code html} with the card of {@code id} shown as active with {@code price} (not sold). */
  static String unsold(String html, String id, String price) {
    int at = html.indexOf("data-url=\"/reality/detail/" + id + "/");
    assertThat(at).isPositive();
    int start = html.lastIndexOf("<div class=\"pl-items__item", at);
    Matcher next = CARD_START.matcher(html);
    int end = next.find(at) ? next.start() : html.indexOf("paginatorWrapper", at);
    String card =
        html.substring(start, end)
            .replace("pl-items__item--sold", "pl-items__item--was")
            .replace("tags__item--sold", "tags__item--was")
            .replace("data-price=\"Prodáno\"", "data-price=\"" + price + "\"")
            .replace("<strong>Prodáno</strong>", "<strong>" + price + "</strong>");
    return html.substring(0, start) + card + html.substring(end);
  }

  @Test
  void aSoldCardInAFullCrawlIsSoldConfirmedAndKeepsTheLastAskingPrice() {
    String p5 = FixtureLoader.text("remax", "msk-flats-p5.html");
    // the earlier state: 900103 still active at 3 190 000 Kč
    crawl(CrawlMode.FULL, "", unsold(p5, "900103", "3 190 000 Kč"), lifecycle.now());
    Map<String, Object> before = row("900103");
    assertThat(before.get("status")).isEqualTo("ACTIVE");
    assertThat(before.get("price_czk")).isEqualTo(3_190_000L);

    CrawlResult r = crawl(CrawlMode.FULL, "", p5, lifecycle.now());
    assertThat(r.parseErrors()).isZero();

    Map<String, Object> sold = row("900103");
    assertThat(sold.get("status")).isEqualTo("SOLD_CONFIRMED");
    assertThat(sold.get("removal_evidence")).isEqualTo(RemovalEvidence.REMAX_SOLD_BADGE);
    assertThat(sold.get("removed_at")).isNotNull();
    // "Prodáno" is not a price: the last asking price and its single price row stay
    assertThat(sold.get("price_czk")).isEqualTo(3_190_000L);
    assertThat(sold.get("price_on_request")).isEqualTo(false);
    assertThat(priceRows("900103")).isEqualTo(1L);
    assertThat(sold.get("agency_ref")).isEqualTo("993-NP00093");
    assertThat(sold.get("district")).isEqualTo("Karviná");
    assertThat(sold.get("partition_key")).isEqualTo("SALE/FLAT/MSK");

    // first seen already sold: SOLD_CONFIRMED without any price
    Map<String, Object> soldOnly = row("900083");
    assertThat(soldOnly.get("status")).isEqualTo("SOLD_CONFIRMED");
    assertThat(soldOnly.get("price_czk")).isNull();
    assertThat(priceRows("900083")).isZero();
    // the others stay active
    assertThat(row("900012").get("status")).isEqualTo("ACTIVE");

    // the sold detail confirms it and adds the floor; the price still stays
    ListingRef ref =
        new ListingRef(
            ((Number) sold.get("id")).longValue(),
            "900103",
            (String) sold.get("url"),
            PropertyType.FLAT);
    FakeHttpSession http =
        new FakeHttpSession().on((String) sold.get("url"), "remax", "detail-sold-900103.html");
    DetailResult result = adapter.fetchDetail(ref, TestCrawlContext.of(http));
    assertThat(result).isInstanceOf(DetailResult.Sold.class);
    lifecycle.applyDetail(ref, result);

    Map<String, Object> after = row("900103");
    assertThat(after.get("status")).isEqualTo("SOLD_CONFIRMED");
    assertThat(after.get("last_detail_status")).isEqualTo("SOLD");
    assertThat(after.get("removal_evidence")).isEqualTo(RemovalEvidence.REMAX_SOLD_BADGE);
    assertThat(after.get("removed_at")).isEqualTo(sold.get("removed_at"));
    assertThat(after.get("price_czk")).isEqualTo(3_190_000L);
    assertThat(after.get("floor_np")).isEqualTo(7);
    assertThat(after.get("agency_name")).isEqualTo("Realitka Beta s.r.o.");
    assertThat(priceRows("900103")).isEqualTo(1L);
  }

  @Test
  void reconcileMarksTheListingsItHidesAsReserved() {
    Instant fullStart = lifecycle.now();
    crawl(CrawlMode.FULL, "", FixtureLoader.text("remax", "msk-flats-p5.html"), fullStart);
    assertThat(row("900112").get("reserved")).isEqualTo(false);
    // the runner records it as a COMPLETE FULL run: reconcile reserves only what it saw (FIX-B)
    jdbc.sql(
            """
            insert into crawl_run (source, partition, kind, mode, started_at, finished_at, status)
            values ('remax', 'SALE/FLAT/MSK', 'FULL', 'FULL', :start, :start, 'COMPLETE')
            """)
        .param("start", java.time.OffsetDateTime.ofInstant(fullStart, java.time.ZoneOffset.UTC))
        .update();

    // the ?reserved=1 page as a whole, complete partition (header total = its 21 cards)
    String noReserved =
        RemaxCrawlTest.withTotal("msk-flats-noreserved-p5.html", 21).replace("title=\"další\"", "");
    Instant reconcileStart = lifecycle.now();
    CrawlResult r = crawl(CrawlMode.RECONCILE, "?reserved=1", noReserved, reconcileStart);
    assertThat(r.reachedEnd()).isTrue();
    assertThat(r.incompleteReason()).isNull();
    assertThat(r.itemsScanned()).isEqualTo(21);

    // what the runner does after a COMPLETE RECONCILE run (rule 9)
    int[] counts = lifecycle.reconcileReserved("remax", RemaxAdapter.FLATS, reconcileStart);
    assertThat(counts[0]).isEqualTo(RemaxListPageTest.RESERVED.size());

    for (String id : RemaxListPageTest.RESERVED) {
      assertThat(row(id).get("reserved")).as(id).isEqualTo(true);
      assertThat(row(id).get("status")).as(id).isEqualTo("ACTIVE");
    }
    for (String id : new String[] {"900012", "900010", "900011", "900008", "900006", "900005"}) {
      assertThat(row(id).get("reserved")).as(id).isEqualTo(false);
      assertThat(row(id).get("status")).as(id).isEqualTo("ACTIVE");
    }
    // sold listings are not ACTIVE, so reconcile leaves them alone; it never marks MISSING
    assertThat(row("900103").get("status")).isEqualTo("SOLD_CONFIRMED");
    assertThat(row("900103").get("reserved")).isEqualTo(false);
    assertThat(
            jdbc.sql("select count(*) from listing where source = 'remax' and status = 'MISSING'")
                .query(Long.class)
                .single())
        .isZero();

    // a later FULL crawl does not clear it: RE/MAX cards do not show reservations
    crawl(CrawlMode.FULL, "", FixtureLoader.text("remax", "msk-flats-p5.html"), lifecycle.now());
    assertThat(row("900112").get("reserved")).isEqualTo(true);

    // and the detail page agrees ("Rezervace")
    Map<String, Object> l = row("900112");
    ListingRef ref =
        new ListingRef(
            ((Number) l.get("id")).longValue(), "900112", (String) l.get("url"), PropertyType.FLAT);
    FakeHttpSession http =
        new FakeHttpSession().on((String) l.get("url"), "remax", "detail-reserved-900112.html");
    lifecycle.applyDetail(ref, adapter.fetchDetail(ref, TestCrawlContext.of(http)));
    Map<String, Object> detailed = row("900112");
    assertThat(detailed.get("reserved")).isEqualTo(true);
    assertThat(detailed.get("status")).isEqualTo("ACTIVE");
    assertThat(detailed.get("last_detail_status")).isEqualTo("ACTIVE");
    assertThat(detailed.get("floor_np")).isEqualTo(3);
    assertThat(detailed.get("floors_total")).isNull();
  }
}
