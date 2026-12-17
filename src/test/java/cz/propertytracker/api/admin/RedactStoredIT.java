package cz.propertytracker.api.admin;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.http.DefaultPoliteHttpClient;
import cz.propertytracker.crawl.http.RequestEvent;
import cz.propertytracker.crawl.testing.CrawlIntegrationTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
 * {@code POST /api/admin/redact-stored}: the current redactor re-applied to stored rows, without
 * any HTTP request, idempotent. Every name and number here is invented.
 */
@CrawlIntegrationTest
class RedactStoredIT {

  static final String TOKEN = "test-api-token";
  static final HttpClient HTTP = HttpClient.newHttpClient();
  static final JsonMapper JSON = JsonMapper.shared();

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired DefaultPoliteHttpClient httpClient;

  final List<RequestEvent> requests = new CopyOnWriteArrayList<>();
  final Consumer<RequestEvent> listener = requests::add;

  @BeforeEach
  void clean() {
    jdbc.sql(
            "truncate listing, listing_price, listing_detail, watchlist, crawl_run"
                + " restart identity cascade")
        .update();
    httpClient.addListener(listener);
  }

  @AfterEach
  void stopListening() {
    httpClient.removeListener(listener);
  }

  HttpResponse<String> post(String token) throws IOException, InterruptedException {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/admin/redact-stored"))
            .POST(HttpRequest.BodyPublishers.noBody());
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  long listing(String externalId, String url, String title, String locality) {
    return jdbc.sql(
            """
            insert into listing (source, external_id, url, partition_key, property_type, title,
              locality_text, heating, heating_raw, heating_evidence, status, first_seen_at,
              last_seen_at)
            values ('bazos', :e, :url, 'SALE/FLAT/MSK', 'FLAT', :title, :locality, '{GAS}',
              'ústřední plynové', 'field', 'ACTIVE', now(), now())
            returning id
            """)
        .param("e", externalId)
        .param("url", url)
        .param("title", title)
        .param("locality", locality)
        .query(Long.class)
        .single();
  }

  void detail(long id, String description, String payload) {
    jdbc.sql(
            """
            insert into listing_detail (listing_id, fetched_at, payload, description_text)
            values (:id, now(), cast(:payload as jsonb), :description)
            """)
        .param("id", id)
        .param("payload", payload)
        .param("description", description)
        .update();
  }

  Map<String, Object> row(long id) {
    return jdbc.sql(
            """
            select l.url, l.title, l.locality_text, l.heating_raw, d.description_text,
              d.payload::text as payload
            from listing l left join listing_detail d on d.listing_id = l.id where l.id = :id
            """)
        .param("id", id)
        .query()
        .singleRow();
  }

  @Test
  void theTokenIsRequired() throws Exception {
    assertThat(post(null).statusCode()).isEqualTo(401);
    assertThat(post("wrong-token").statusCode()).isEqualTo(401);
  }

  @Test
  void storedPersonalDataIsRedactedOnceWithoutRequests() throws Exception {
    long dirty =
        listing(
            "900000025",
            "https://reality.bazos.cz/inzerat/900000025/byt-3-1-volejte-603-123-456.php",
            "Byt 3+1, volejte 603 12 34 56",
            "Jana Palacha 12, tel.777123456");
    detail(
        dirty,
        "Krásný byt. Pro prohlídku volejte Ing. Radoslav Vzorek, +420 603 12 34 56, "
            + "jan (at) seznam (dot) cz. Jmenuji se Petr Pokusný.",
        "{\"note\": \"realitní makléřka Jana Ukázková\", \"n\": 4520000,"
            + " \"list\": [\"tel. 603–123–456\", 1]}");
    long clean =
        listing(
            "900000026",
            "https://reality.bazos.cz/inzerat/900000026/byt-3-1-ostrava.php",
            "Byt 3+1, Ostrava",
            "Petra Bezruče 15, Ostrava");
    detail(clean, "Byt v ulici Karla Čapka, 68 m², cena 4 520 000 Kč.", "{\"a\": \"b\"}");
    long tooLong =
        listing("900000027", "https://reality.bazos.cz/inzerat/900000027/x.php", "x", null);
    detail(tooLong, "Slovo ".repeat(5_000), "{}");
    jdbc.sql(
            "insert into watchlist (listing_id, note) values (:a, 'volat 603 12 34 56'),"
                + " (:b, 'pekny byt')")
        .param("a", dirty)
        .param("b", clean)
        .update();
    Map<String, Object> cleanBefore = new java.util.HashMap<>(row(clean));
    cleanBefore.put("url", "https://reality.bazos.cz/inzerat/900000026/x.php");

    HttpResponse<String> response = post(TOKEN);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode counts = JSON.readTree(response.body());
    assertThat(counts.get("listings").asInt()).isEqualTo(3);
    assertThat(counts.get("titles").asInt()).isEqualTo(1);
    // both bazos slugs become x.php: the slug is the seller's title
    assertThat(counts.get("urls").asInt()).isEqualTo(2);
    assertThat(counts.get("notes").asInt()).isEqualTo(1);
    assertThat(
            jdbc.sql("select note from watchlist where listing_id = :id")
                .param("id", dirty)
                .query(String.class)
                .single())
        .isEqualTo("volat [telefon]");
    assertThat(counts.get("localities").asInt()).isEqualTo(1);
    assertThat(counts.get("details").asInt()).isEqualTo(3);
    assertThat(counts.get("descriptions").asInt()).isEqualTo(2);
    assertThat(counts.get("payloads").asInt()).isEqualTo(1);
    assertThat(counts.get("errors").asInt()).isZero();

    Map<String, Object> d = row(dirty);
    assertThat(d.get("url")).isEqualTo("https://reality.bazos.cz/inzerat/900000025/x.php");
    assertThat(d.get("title")).isEqualTo("Byt 3+1, volejte [telefon]");
    assertThat(d.get("locality_text")).isEqualTo("Jana Palacha 12, tel.[telefon]");
    assertThat(d.get("heating_raw")).isEqualTo("ústřední plynové");
    assertThat((String) d.get("description_text"))
        .isEqualTo(
            "Krásný byt. Pro prohlídku volejte [jméno], [telefon], [e-mail]."
                + " Jmenuji se [jméno].");
    JsonNode payload = JSON.readTree((String) d.get("payload"));
    assertThat(payload.get("note").asString()).isEqualTo("realitní makléřka [jméno]");
    assertThat(payload.get("n").asLong()).isEqualTo(4_520_000L);
    assertThat(payload.get("list").get(0).asString()).isEqualTo("tel. [telefon]");
    assertThat(row(clean)).isEqualTo(cleanBefore);
    String cut = (String) row(tooLong).get("description_text");
    assertThat(cut).hasSizeLessThanOrEqualTo(20_000).endsWith("…");

    // idempotent: a second pass changes nothing
    JsonNode again = JSON.readTree(post(TOKEN).body());
    assertThat(again.get("listings").asInt()).isEqualTo(3);
    for (String field :
        List.of("titles", "urls", "localities", "rawValues", "descriptions", "payloads", "notes")) {
      assertThat(again.get(field).asInt()).as(field).isZero();
    }
    assertThat(requests).isEmpty();
    assertThat(jdbc.sql("select count(*) from crawl_run").query(Integer.class).single()).isZero();
  }
}
