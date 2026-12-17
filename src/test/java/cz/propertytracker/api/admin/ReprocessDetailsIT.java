package cz.propertytracker.api.admin;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.RequestEvent;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.crawl.testing.FakeAdapter;
import cz.propertytracker.watchlist.TestListings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/admin/reprocess-details}: building features and the top floor re-read from the
 * stored details, without any HTTP request.
 */
@CrawlIntegrationTest
class ReprocessDetailsIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  /** An idnes house payload as IdnesDetailPage stores it (parameter table only). */
  static final String IDNES_HOUSE =
      """
      {"category": "Dům/Rodinný dům", "params": {"Topení": "ústřední - plynové",
       "Stav budovy": "po rekonstrukci", "Rekonstrukce": "2019",
       "PENB": "D (vyhl. č. 264/2020 Sb.)", "Sklep": true}}
      """;

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired DefaultPoliteHttpClient httpClient;

  @Autowired
  @Qualifier("fakeAdapter")
  FakeAdapter fake;

  TestListings db;
  final List<RequestEvent> requests = new CopyOnWriteArrayList<>();
  final Consumer<RequestEvent> listener = requests::add;

  @BeforeEach
  void clean() {
    db = new TestListings(jdbc);
    db.truncate();
    fake.reset();
    httpClient.addListener(listener);
  }

  @AfterEach
  void stopListening() {
    httpClient.removeListener(listener);
  }

  HttpResponse<String> post(String path, String token) throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .POST(HttpRequest.BodyPublishers.noBody());
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  void detail(long listingId, String payload, String description) {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, '2026-12-10T10:00:00Z', cast(:payload as jsonb), :description)
            """)
        .param("id", listingId)
        .param("payload", payload)
        .param("description", description)
        .update();
  }

  Map<String, Object> row(String externalId) {
    return jdbc.sql("select * from listing where external_id = :e")
        .param("e", externalId)
        .query()
        .singleRow();
  }

  static List<String> heating(Object array) throws SQLException {
    return array == null ? null : List.of((String[]) ((Array) array).getArray());
  }

  @Test
  void theTokenIsRequiredAndAnUnknownSourceIsABadRequest() throws Exception {
    assertThat(post("/api/admin/reprocess-details?source=all", null).statusCode()).isEqualTo(401);
    HttpResponse<String> unknown = post("/api/admin/reprocess-details?source=nope", TOKEN);
    assertThat(unknown.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(unknown.body()).get("message").asString()).contains("nope");
    assertThat(post("/api/admin/reprocess-details", TOKEN).statusCode()).isEqualTo(400);
  }

  @Test
  void featuresAndTopFloorAreReadFromTheStoredDetailsWithoutRequests() throws Exception {
    long house =
        db.listing(
            "6b17c840aaaa000000000032",
            "source",
            "idnes",
            "property_type",
            "HOUSE",
            "partition_key",
            "SALE/HOUSE/MSK",
            "disposition",
            null,
            "top_floor",
            null,
            "top_floor_evidence",
            null,
            "detail_fetched_at",
            "2026-12-10T10:00:00Z");
    detail(house, IDNES_HOUSE, "Dům je kompletně zateplený, nová okna.");
    // a flat fetched before FEAT: floors unknown, the description names the top floor
    long flat =
        db.listing(
            "6a449d8faaaa000000000056",
            "source",
            "idnes",
            "top_floor",
            "UNKNOWN",
            "top_floor_evidence",
            null,
            "floor_np",
            null,
            "floors_total",
            null,
            "detail_fetched_at",
            "2026-12-10T10:00:00Z");
    detail(flat, "{}", "Byt v posledním patře, před rekonstrukcí. Vytápění dálkové.");
    // a bazos ad (no structured fields) and an idnes listing without a stored detail
    long ad =
        db.listing(
            "900000025",
            "source",
            "bazos",
            "title",
            "Prodám byt 3+1 po rekonstrukci",
            "detail_fetched_at",
            "2026-12-10T10:00:00Z");
    detail(ad, "{\"category\": \"FLAT\"}", "Barák je zateplený. Energetická náročnost budovy C.");
    db.listing("never-fetched", "source", "idnes");

    HttpResponse<String> r = post("/api/admin/reprocess-details?source=idnes", TOKEN);

    assertThat(r.statusCode()).isEqualTo(200);
    JsonNode body = JSON.readTree(r.body());
    assertThat(body.get("source").asString()).isEqualTo("idnes");
    assertThat(body.get("listings").asInt()).isEqualTo(2);
    assertThat(body.get("changed").asInt()).isEqualTo(2);
    assertThat(body.get("featuresChanged").asInt()).isEqualTo(2);
    assertThat(body.get("topFloorChanged").asInt()).isEqualTo(1);
    assertThat(body.get("errors").asInt()).isZero();
    assertThat(body.get("sources")).hasSize(1);

    Map<String, Object> h = row("6b17c840aaaa000000000032");
    assertThat(heating(h.get("heating"))).containsExactly("GAS");
    assertThat(h.get("heating_raw")).isEqualTo("ústřední - plynové");
    assertThat(h.get("heating_evidence")).isEqualTo("field");
    assertThat(h.get("reconstructed")).isEqualTo("YES");
    assertThat(h.get("reconstruction_year")).isEqualTo(2019);
    assertThat(h.get("reconstruction_evidence")).isEqualTo("field");
    assertThat(h.get("building_condition")).isEqualTo("AFTER_RECONSTRUCTION");
    assertThat(h.get("building_condition_raw")).isEqualTo("po rekonstrukci");
    assertThat(h.get("energy_class")).isEqualTo("D");
    assertThat(h.get("insulation")).isEqualTo("YES");
    assertThat(h.get("insulation_evidence")).isEqualTo("text");
    assertThat(h.get("top_floor")).isNull();

    Map<String, Object> f = row("6a449d8faaaa000000000056");
    assertThat(f.get("top_floor")).isEqualTo("YES");
    assertThat(f.get("top_floor_evidence")).isEqualTo("text");
    assertThat(f.get("reconstructed")).isEqualTo("NO");
    assertThat(f.get("reconstruction_evidence")).isEqualTo("text");
    assertThat(heating(f.get("heating"))).containsExactly("DISTRICT");
    assertThat(f.get("heating_evidence")).isEqualTo("text");
    assertThat(f.get("heating_raw")).isEqualTo("Vytápění dálkové");

    // only the asked source; no request, no run
    assertThat(row("900000025").get("insulation")).isNull();
    assertThat(row("never-fetched").get("insulation")).isNull();
    assertThat(requests).isEmpty();
    assertThat(fake.detailCalls()).isEmpty();
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();

    // a second run changes nothing
    JsonNode again = JSON.readTree(post("/api/admin/reprocess-details?source=idnes", TOKEN).body());
    assertThat(again.get("listings").asInt()).isEqualTo(2);
    assertThat(again.get("changed").asInt()).isZero();

    // "all" covers every adapter, bazos with the text alone
    JsonNode all = JSON.readTree(post("/api/admin/reprocess-details?source=all", TOKEN).body());
    assertThat(all.get("source").asString()).isEqualTo("all");
    assertThat(all.get("listings").asInt()).isEqualTo(3);
    assertThat(all.get("changed").asInt()).isEqualTo(1);
    List<String> covered = new ArrayList<>();
    all.get("sources").forEach(c -> covered.add(c.get("source").asString()));
    assertThat(covered).contains("bazos", "bezrealitky", "idnes", "remax", "sreality");
    Map<String, Object> b = row("900000025");
    assertThat(b.get("insulation")).isEqualTo("YES");
    assertThat(b.get("reconstructed")).isEqualTo("YES");
    assertThat(b.get("energy_class")).isEqualTo("C");
    assertThat(requests).isEmpty();
  }

  @Test
  void aTextValueIsReReadButAFieldValueStays() throws Exception {
    long id = db.listing("a", "source", "idnes", "detail_fetched_at", "2026-12-10T10:00:00Z");
    detail(id, "{}", "Pěkný byt.");
    jdbc.sql(
            """
            update listing set heating = '{GAS}', heating_raw = 'plynový kotel',
              heating_evidence = 'text', insulation = 'YES', insulation_evidence = 'text',
              reconstructed = 'YES', reconstruction_year = 2001, reconstruction_evidence = 'field',
              energy_class = 'E', energy_class_evidence = 'field'
            where id = :id
            """)
        .param("id", id)
        .update();

    JsonNode body = JSON.readTree(post("/api/admin/reprocess-details?source=idnes", TOKEN).body());

    assertThat(body.get("featuresChanged").asInt()).isEqualTo(1);
    Map<String, Object> r = row("a");
    // the stored text no longer says it: the text values go
    assertThat(r.get("heating")).isNull();
    assertThat(r.get("heating_raw")).isNull();
    assertThat(r.get("insulation")).isEqualTo("UNKNOWN");
    assertThat(r.get("insulation_evidence")).isNull();
    // field values the reading does not give stay
    assertThat(r.get("reconstructed")).isEqualTo("YES");
    assertThat(r.get("energy_class")).isEqualTo("E");
    assertThat(r.get("energy_class_evidence")).isEqualTo("field");
    // FIX-B: the year of a field YES may have come from the text; only a reading that gives it
    // again keeps it
    assertThat(r.get("reconstruction_year")).isNull();
  }

  /**
   * R1: values an older extractor read from text (a land area "2000 m2" as the year of a field YES,
   * "Energetický průkaz: A" from "Ano") were never re-read.
   */
  @Test
  void reprocessingDropsATextYearOnAFieldYesAndATextEnergyClass() throws Exception {
    long id = db.listing("b", "source", "idnes", "detail_fetched_at", "2026-12-10T10:00:00Z");
    detail(
        id,
        "{\"params\": {\"Stav budovy\": \"po rekonstrukci\"}}",
        "Dům po rekonstrukci se zahradou. Energetický průkaz: Ano.");
    jdbc.sql(
            """
            update listing set reconstructed = 'YES', reconstruction_year = 2000,
              reconstruction_evidence = 'field', energy_class = 'A',
              energy_class_evidence = 'text'
            where id = :id
            """)
        .param("id", id)
        .update();

    post("/api/admin/reprocess-details?source=idnes", TOKEN);

    Map<String, Object> r = row("b");
    assertThat(r.get("reconstructed")).isEqualTo("YES");
    assertThat(r.get("reconstruction_evidence")).isEqualTo("field");
    assertThat(r.get("reconstruction_year")).isNull();
    assertThat(r.get("energy_class")).isNull();
    assertThat(r.get("energy_class_evidence")).isNull();
  }

  /**
   * FIX-C (V5): bezrealitky's {@code CENTRAL} was stored as OTHER. Reprocessing stores CENTRAL (the
   * CHECK constraint allows it), or the source the description names; a construction year goes.
   */
  @Test
  void bezrealitkyCentralHeatingIsCentralOrTheSourceTheTextNames() throws Exception {
    long central =
        db.listing("c1", "source", "bezrealitky", "detail_fetched_at", "2026-12-10T10:00:00Z");
    detail(central, "{\"heating\": \"CENTRAL\"}", "Kuchyň s plynovým sporákem.");
    long district =
        db.listing("c2", "source", "bezrealitky", "detail_fetched_at", "2026-12-10T10:00:00Z");
    detail(
        district,
        "{\"heating\": \"CENTRAL\"}",
        "Dálkové vytápění. Dům byl postaven v roce 1919 a prošel několika rekonstrukcemi.");
    jdbc.sql(
            """
            update listing set heating = '{OTHER}', heating_raw = 'CENTRAL',
              heating_evidence = 'field', reconstructed = 'YES', reconstruction_year = 1919,
              reconstruction_evidence = 'text'
            where source = 'bezrealitky'
            """)
        .update();

    JsonNode body =
        JSON.readTree(post("/api/admin/reprocess-details?source=bezrealitky", TOKEN).body());

    assertThat(body.get("errors").asInt()).isZero();
    Map<String, Object> c = row("c1");
    assertThat(heating(c.get("heating"))).containsExactly("CENTRAL");
    assertThat(c.get("heating_evidence")).isEqualTo("field");
    assertThat(c.get("reconstructed")).isEqualTo("UNKNOWN");
    Map<String, Object> d = row("c2");
    assertThat(heating(d.get("heating"))).containsExactly("DISTRICT");
    assertThat(d.get("heating_raw")).isEqualTo("CENTRAL, Dálkové vytápění");
    assertThat(d.get("reconstructed")).isEqualTo("YES");
    assertThat(d.get("reconstruction_year")).isNull();
    assertThat(requests).isEmpty();
  }
}
