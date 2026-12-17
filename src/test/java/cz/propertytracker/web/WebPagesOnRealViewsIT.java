package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cz.propertytracker.property.PropertyMatchingService;
import cz.propertytracker.watchlist.TestListings;
import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import cz.propertytracker.web.RemovedQueries.RemovedRow;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * P2-INT: the web pages on P2-A's <b>real</b> views ({@code v_property}, {@code
 * v_interest_properties}, the appended {@code property_id} / {@code relisted} of {@code
 * v_removed_listings}), with properties made by the real matcher. The other web tests run on the
 * stub views of {@code web/stub-property-views.sql} in their own database; this one runs in the
 * main test database after every migration, so a drift between the frozen columns and the views
 * fails here.
 */
@WatchlistIntegrationTest
class WebPagesOnRealViewsIT {

  @Autowired WebApplicationContext context;
  @Autowired JdbcClient jdbc;
  @Autowired PropertyMatchingService matching;

  MockMvc mvc;
  TestListings db;

  long idnes;
  long remax;
  long alone;
  long gone;
  long pair;

  @BeforeEach
  void seed() {
    mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    db = new TestListings(jdbc);
    db.truncate();
    jdbc.sql("delete from property").update();
    db.profiles(7_000_000L, "{}", "{}", true, true);
    // one flat on two sites: same spot, area and disposition (GPS_AREA)
    idnes =
        db.listing(
            "real-1",
            "source",
            "idnes",
            "url",
            "https://reality.idnes.cz/detail/prodej/byt/ostrava/real1/",
            "title",
            "Prodej bytu 2+kk 50 m² Ostrava idnes",
            "price_czk",
            4_800_000L);
    db.price(idnes, "2026-10-01T10:00:00Z", 5_200_000L);
    db.price(idnes, "2026-11-01T10:00:00Z", 4_800_000L);
    remax =
        db.listing(
            "real-2",
            "source",
            "remax",
            "url",
            "https://www.remax-czech.cz/reality/detail/111/real-2",
            "title",
            "Prodej bytu 2+kk 50 m² Ostrava remax",
            "price_czk",
            4_700_000L,
            "first_seen_at",
            "2026-10-02T10:00:00Z");
    db.price(remax, "2026-10-02T10:00:00Z", 4_700_000L);
    // a flat of its own elsewhere
    alone =
        db.listing(
            "real-3",
            "source",
            "bezrealitky",
            "url",
            "https://www.bezrealitky.cz/nemovitosti-byty-domy/333-prodej-bytu",
            "title",
            "Prodej bytu 3+1 80 m² Opava",
            "disposition",
            "3+1",
            "usable_area_m2",
            80,
            "city",
            "Opava",
            "district",
            "Opava",
            "price_czk",
            3_000_000L,
            "lat",
            49.94,
            "lon",
            17.90);
    db.price(alone, "2026-10-01T10:00:00Z", 3_000_000L);
    // a removed flat of its own
    gone =
        db.listing(
            "real-4",
            "source",
            "idnes",
            "url",
            "https://reality.idnes.cz/detail/prodej/byt/havirov/real4/",
            "title",
            "Prodej bytu 3+kk 61 m² Havířov removed",
            "disposition",
            "3+kk",
            "usable_area_m2",
            61,
            "city",
            "Havířov",
            "district",
            "Karviná",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-02T10:00:00Z",
            "last_seen_at",
            "2026-12-02T10:00:00Z",
            "removal_evidence",
            "idnes_inactive_page",
            "lat",
            49.78,
            "lon",
            18.43);
    db.price(gone, "2026-10-01T10:00:00Z", 3_900_000L);
    db.watch(remax, true, "real-views note");

    matching.rebuild();
    pair = propertyOf(idnes);
    assertThat(propertyOf(remax)).isEqualTo(pair);
    assertThat(propertyOf(alone)).isNotEqualTo(pair);
  }

  long propertyOf(long listingId) {
    return jdbc.sql("select property_id from listing where id = :id")
        .param("id", listingId)
        .query(Long.class)
        .single();
  }

  MvcResult page(String path, String... params) throws Exception {
    var r = get(path).with(user("test-user"));
    for (int i = 0; i < params.length; i += 2) {
      r.param(params[i], params[i + 1]);
    }
    return mvc.perform(r).andExpect(status().isOk()).andReturn();
  }

  @SuppressWarnings("unchecked")
  static <T> ResultPage<T> model(MvcResult r, String name) {
    return (ResultPage<T>) r.getModelAndView().getModel().get(name);
  }

  static List<Long> propertyIds(MvcResult r) {
    ResultPage<PropertyRow> p = model(r, "page");
    return p.rows().stream().map(PropertyRow::propertyId).toList();
  }

  @Test
  void theListOfPropertiesReadsTheRealViews() throws Exception {
    MvcResult interest = page("/");
    assertThat(propertyIds(interest)).containsExactlyInAnyOrder(pair, propertyOf(alone));
    ResultPage<PropertyRow> rows = model(interest, "page");
    PropertyRow merged =
        rows.rows().stream().filter(p -> p.propertyId() == pair).findFirst().orElseThrow();
    assertThat(merged.listingCount()).isEqualTo(2);
    assertThat(merged.sources()).containsExactly("idnes", "remax");
    assertThat(merged.bestPriceCzk()).isEqualTo(4_700_000L);
    assertThat(merged.status()).isEqualTo("ACTIVE");
    assertThat(merged.matchConfidence()).isNotNull();
    assertThat(interest.getResponse().getContentAsString())
        .contains("/property/" + pair)
        .contains("https://www.remax-czech.cz/reality/detail/111/real-2");

    assertThat(propertyIds(page("/", "scope", "all")))
        .containsExactlyInAnyOrder(pair, propertyOf(alone));
    assertThat(propertyIds(page("/", "scope", "all", "includeRemoved", "true")))
        .containsExactlyInAnyOrder(pair, propertyOf(alone), propertyOf(gone));

    MvcResult drop = page("/", "sort", "drop");
    assertThat(propertyIds(drop).getFirst()).isEqualTo(pair);
    ResultPage<PropertyRow> dropRows = model(drop, "page");
    assertThat(dropRows.rows().getFirst().peakPriceCzk()).isEqualTo(5_200_000L);
    assertThat(dropRows.rows().getFirst().dropPct()).isPositive();
  }

  @Test
  void thePropertyPageShowsEveryListing() throws Exception {
    MvcResult r = page("/property/" + pair);
    @SuppressWarnings("unchecked")
    List<PropertyListing> listings =
        (List<PropertyListing>) r.getModelAndView().getModel().get("listings");
    assertThat(listings)
        .extracting(PropertyListing::listingId)
        .containsExactlyInAnyOrder(idnes, remax);
    assertThat(r.getResponse().getContentAsString())
        .contains("https://reality.idnes.cz/detail/prodej/byt/ostrava/real1/")
        .contains("https://www.remax-czech.cz/reality/detail/111/real-2");

    mvc.perform(get("/property/" + (pair + 100_000)).with(user("test-user")))
        .andExpect(status().isNotFound());
  }

  @Test
  void watchlistAndRemovedPagesReadTheRealViews() throws Exception {
    String watchlist = page("/watchlist").getResponse().getContentAsString();
    assertThat(watchlist).contains("real-views note").contains("/property/" + pair);

    MvcResult removed = page("/removed");
    ResultPage<RemovedRow> rows = model(removed, "removed");
    assertThat(rows.rows()).extracting(RemovedRow::listingId).containsExactly(gone);
    assertThat(rows.rows().getFirst().propertyId()).isEqualTo(propertyOf(gone));
    assertThat(rows.rows().getFirst().relisted()).isFalse();
    ResultPage<RemovedRow> relisted = model(removed, "relisted");
    assertThat(relisted.rows()).isEmpty();
  }

  /**
   * P2-FIX-M removes properties whose listings are all not flat/house sales from {@code v_property}
   * while {@code listing.property_id} still points at them: 404 on the page, no dead link on the
   * removed and watchlist pages, nothing else breaks.
   */
  @Test
  void aPropertyThatIsNotInTheViewIsA404AndNoLink() throws Exception {
    long rental =
        db.listing(
            "real-5",
            "source",
            "idnes",
            "url",
            "https://reality.idnes.cz/detail/pronajem/byt/ostrava/real5/",
            "title",
            "Pronájem bytu 2+kk Ostrava",
            "last_detail_status",
            "NOT_SALE",
            "status",
            "REMOVED",
            "removed_at",
            "2026-12-03T10:00:00Z",
            "removal_evidence",
            "idnes_inactive_page");
    long ghost =
        jdbc.sql("insert into property default values returning id").query(Long.class).single();
    jdbc.sql("update listing set property_id = :p where id = :l")
        .param("p", ghost)
        .param("l", rental)
        .update();
    db.watch(rental, true, "rental note");

    // no sale property, but still a page (not a bare 404), listing the rental
    assertThat(page("/property/" + ghost).getResponse().getContentAsString())
        .contains("Not tracked: not a sale listing, or no longer watched");
    assertThat(
            jdbc.sql("select count(*) from v_property where property_id = :p")
                .param("p", ghost)
                .query(Long.class)
                .single())
        .isZero();

    String removed = page("/removed").getResponse().getContentAsString();
    assertThat(removed).doesNotContain("/property/" + ghost);
    assertThat(page("/watchlist").getResponse().getContentAsString())
        .contains("rental note")
        .doesNotContain("/property/" + ghost);
    page("/", "scope", "all", "includeRemoved", "true");
  }
}
