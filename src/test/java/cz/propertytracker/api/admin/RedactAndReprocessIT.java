package cz.propertytracker.api.admin;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.RequestEvent;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import cz.propertytracker.watchlist.TestListings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Array;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * FIX-A's {@code POST /api/admin/redact-stored} and FIX-B's {@code POST
 * /api/admin/reprocess-details} on the same stored listing: they work on the same text and never
 * undo each other. The deploy order is redact first, then reprocess (which then reads the redacted
 * description and payload); the other order ends in the same state. Every name and number here is
 * invented.
 */
@CrawlIntegrationTest
class RedactAndReprocessIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  static final String EXTERNAL_ID = "6c0ffee0bad5eed5c0ffee01";
  static final String URL =
      "https://reality.idnes.cz/detail/prodej/dum/ostrava/volejte-603-123-456/" + EXTERNAL_ID + "/";
  static final String TITLE = "Prodej domu 5+1, volejte 603 12 34 56";

  /** An idnes house payload whose heating field carries a phone and a name. */
  static final String PAYLOAD =
      """
      {"category": "Dům/Rodinný dům", "params": {
       "Topení": "ústřední - plynové, servis zajistí pan Radoslav Vzorek 603 123 456",
       "Stav budovy": "po rekonstrukci", "Rekonstrukce": "2019", "PENB": "C"}}
      """;

  static final String DESCRIPTION =
      "Dům je kompletně zateplený, nová okna. Prohlídky: Váš makléř Ing. Radoslav Vzorek,"
          + " tel. 603 123 456, vzorek (at) example (dot) cz.";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired DefaultPoliteHttpClient httpClient;

  TestListings db;
  final List<RequestEvent> requests = new CopyOnWriteArrayList<>();
  final Consumer<RequestEvent> listener = requests::add;

  @BeforeEach
  void seed() {
    db = new TestListings(jdbc);
    db.truncate();
    httpClient.addListener(listener);
    long id =
        db.listing(
            EXTERNAL_ID,
            "source",
            "idnes",
            "url",
            URL,
            "title",
            TITLE,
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
    // stored by an older extractor and an older redactor: a text heating with a phone in its raw
    // value and a false text energy class
    jdbc.sql(
            """
            update listing set heating = '{SOLID_FUEL}', heating_evidence = 'text',
              heating_raw = 'kotel na tuhá paliva, tel. 777 123 456',
              energy_class = 'A', energy_class_evidence = 'text'
            where id = :id
            """)
        .param("id", id)
        .update();
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, '2026-12-10T10:00:00Z', cast(:payload as jsonb), :description)
            """)
        .param("id", id)
        .param("payload", PAYLOAD)
        .param("description", DESCRIPTION)
        .update();
  }

  @AfterEach
  void stopListening() {
    httpClient.removeListener(listener);
  }

  JsonNode post(String path) throws IOException, InterruptedException {
    HttpResponse<String> r =
        HTTP.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + TOKEN)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(r.statusCode()).as(path).isEqualTo(200);
    return JSON.readTree(r.body());
  }

  JsonNode redact() throws Exception {
    return post("/api/admin/redact-stored");
  }

  JsonNode reprocess() throws Exception {
    return post("/api/admin/reprocess-details?source=all");
  }

  /** The columns both endpoints touch, arrays as lists. */
  Map<String, Object> row() throws SQLException {
    Map<String, Object> r =
        new LinkedHashMap<>(
            jdbc.sql(
                    """
                    select l.url, l.title, l.locality_text, l.heating, l.heating_raw,
                      l.heating_evidence, l.insulation, l.insulation_evidence, l.reconstructed,
                      l.reconstruction_year, l.reconstruction_evidence, l.building_condition,
                      l.building_condition_raw, l.energy_class, l.energy_class_evidence,
                      l.top_floor, d.description_text, d.payload::text as payload
                    from listing l join listing_detail d on d.listing_id = l.id
                    where l.external_id = :e
                    """)
                .param("e", EXTERNAL_ID)
                .query()
                .singleRow());
    r.put("heating", heating(r.get("heating")));
    return r;
  }

  static List<String> heating(Object array) throws SQLException {
    return array == null ? null : List.of((String[]) ((Array) array).getArray());
  }

  static int written(JsonNode redactReport) {
    int n = 0;
    for (String field :
        List.of("titles", "urls", "localities", "rawValues", "descriptions", "payloads")) {
      n += redactReport.get(field).asInt();
    }
    return n;
  }

  /** No phone, e-mail or name of the seed survives in any stored text. */
  static void assertNoPersonalData(Map<String, Object> r) {
    String all = r.toString();
    assertThat(all)
        .doesNotContain("603", "777", "Vzorek", "Radoslav", "(at)", "example (dot)")
        .contains("[telefon]", "[jméno]", "[e-mail]");
  }

  /** What reprocessing reads from the (redacted) stored detail. */
  static void assertRecomputedFeatures(Map<String, Object> r) {
    // the field heating replaces the old text one; its raw value is redacted
    assertThat(r.get("heating")).isEqualTo(List.of("GAS"));
    assertThat(r.get("heating_evidence")).isEqualTo("field");
    assertThat((String) r.get("heating_raw"))
        .startsWith("ústřední - plynové")
        .contains("[telefon]")
        .doesNotContain("603", "Vzorek");
    // the false text class is dropped and the PENB field read
    assertThat(r.get("energy_class")).isEqualTo("C");
    assertThat(r.get("energy_class_evidence")).isEqualTo("field");
    assertThat(r.get("reconstructed")).isEqualTo("YES");
    assertThat(r.get("reconstruction_year")).isEqualTo(2019);
    assertThat(r.get("reconstruction_evidence")).isEqualTo("field");
    // from the redacted description
    assertThat(r.get("insulation")).isEqualTo("YES");
    assertThat(r.get("insulation_evidence")).isEqualTo("text");
  }

  @Test
  void redactFirstThenReprocessReadsTheRedactedTextAndNeitherUndoesTheOther() throws Exception {
    JsonNode redacted = redact();

    assertThat(redacted.get("titles").asInt()).isEqualTo(1);
    assertThat(redacted.get("urls").asInt()).isEqualTo(1);
    assertThat(redacted.get("rawValues").asInt()).isEqualTo(1);
    assertThat(redacted.get("descriptions").asInt()).isEqualTo(1);
    assertThat(redacted.get("payloads").asInt()).isEqualTo(1);
    assertThat(redacted.get("errors").asInt()).isZero();
    Map<String, Object> afterRedact = row();
    assertNoPersonalData(afterRedact);
    assertThat((String) afterRedact.get("url")).endsWith("/" + EXTERNAL_ID + "/");
    // redaction alone leaves the derived values as they were
    assertThat(afterRedact.get("heating")).isEqualTo(List.of("SOLID_FUEL"));
    assertThat(afterRedact.get("energy_class")).isEqualTo("A");

    JsonNode reprocessed = reprocess();

    assertThat(reprocessed.get("listings").asInt()).isEqualTo(1);
    assertThat(reprocessed.get("featuresChanged").asInt()).isEqualTo(1);
    assertThat(reprocessed.get("errors").asInt()).isZero();
    Map<String, Object> afterReprocess = row();
    assertRecomputedFeatures(afterReprocess);
    assertNoPersonalData(afterReprocess);
    // reprocessing writes no text of the detail and keeps the redacted URL and title
    assertThat(afterReprocess.get("description_text"))
        .isEqualTo(afterRedact.get("description_text"));
    assertThat(afterReprocess.get("payload")).isEqualTo(afterRedact.get("payload"));
    assertThat(afterReprocess.get("url")).isEqualTo(afterRedact.get("url"));
    assertThat(afterReprocess.get("title")).isEqualTo(afterRedact.get("title"));

    // both are idempotent and do not undo each other
    assertThat(written(redact())).isZero();
    assertThat(reprocess().get("changed").asInt()).isZero();
    assertThat(row()).isEqualTo(afterReprocess);
    assertThat(requests).isEmpty();
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();
  }

  @Test
  void reprocessFirstEndsInTheSameState() throws Exception {
    JsonNode reprocessed = reprocess();

    assertThat(reprocessed.get("featuresChanged").asInt()).isEqualTo(1);
    // a raw value written by reprocessing is redacted on the way in
    assertThat((String) row().get("heating_raw")).contains("[telefon]").doesNotContain("603");

    JsonNode redacted = redact();

    // ... so the redaction pass finds no raw value left to change
    assertThat(redacted.get("rawValues").asInt()).isZero();
    assertThat(redacted.get("descriptions").asInt()).isEqualTo(1);
    assertThat(redacted.get("payloads").asInt()).isEqualTo(1);
    Map<String, Object> r = row();
    assertRecomputedFeatures(r);
    assertNoPersonalData(r);
    // the redacted text gives the same reading
    assertThat(reprocess().get("changed").asInt()).isZero();
    assertThat(written(redact())).isZero();
    assertThat(requests).isEmpty();
  }
}
