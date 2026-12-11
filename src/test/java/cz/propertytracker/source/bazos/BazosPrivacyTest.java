package cz.propertytracker.source.bazos;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.crawl.testing.CollectingSink;
import cz.propertytracker.crawl.testing.FakeHttpSession;
import cz.propertytracker.crawl.testing.TestCrawlContext;
import cz.propertytracker.source.CrawlMode;
import cz.propertytracker.source.DetailResult;
import cz.propertytracker.source.ListingDetail;
import cz.propertytracker.source.ListingRef;
import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.PropertyType;
import cz.propertytracker.source.common.AgencyNames;
import cz.propertytracker.support.FixtureLoader;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The seller's label (often a private person's name) never leaves the adapter: not in any field of
 * any summary or detail, also when the ad's own text repeats it. Checked over every record
 * component, recursively (docs/CONTRACTS.md §3 rule 3).
 */
class BazosPrivacyTest {

  /** An invented person; the fixtures' labels are scrubbed to "Prodejce". */
  static final String NAME = "Zdeňka Mrázková";

  static final List<String> NAME_PARTS = List.of("Zdeňka", "Mrázková", "Prodejce");

  /** Every String reachable from {@code value} through record components. */
  static List<String> strings(Object value) {
    List<String> out = new ArrayList<>();
    collect(value, out);
    return out;
  }

  private static void collect(Object value, List<String> out) {
    if (value == null) {
      return;
    }
    if (value instanceof CharSequence s) {
      out.add(s.toString());
      return;
    }
    if (value instanceof Iterable<?> it) {
      it.forEach(v -> collect(v, out));
      return;
    }
    if (value.getClass().isRecord()) {
      for (RecordComponent c : value.getClass().getRecordComponents()) {
        try {
          collect(c.getAccessor().invoke(value), out);
        } catch (ReflectiveOperationException e) {
          throw new IllegalStateException(e);
        }
      }
      return;
    }
    out.add(String.valueOf(value));
  }

  static void assertNoName(Object emitted) {
    List<String> all = strings(emitted);
    assertThat(all).isNotEmpty();
    for (String part : NAME_PARTS) {
      assertThat(all).noneMatch(s -> s.contains(part));
    }
    assertThat(emitted.toString()).doesNotContain(NAME_PARTS);
  }

  /** The label replaced by {@link #NAME} in the rating calls; the name added to the ad text. */
  static String withName(String html) {
    return html.replace("'Prodejce')", "'" + NAME + "')")
        .replaceAll("(<h2 class=nadpis><a [^>]*>)", "$1" + NAME + " – ")
        .replace("<div class=popis>", "<div class=popis>Volejte " + NAME + ", p. Mrázková. ")
        .replace(
            "<div class=popisdetail>",
            "<div class=popisdetail>Kontakt: " + NAME.toUpperCase() + " nebo Mrázková. ");
  }

  @Test
  void theWalkSeesNestedValues() {
    assertThat(strings(new ListingRef(1, "a", "b", PropertyType.FLAT))).contains("a", "b", "FLAT");
  }

  @Test
  void noSummaryOfACrawlCarriesTheName() {
    String o0 = withName(BazosPages.page("list_byt_o0.html", 1, 40, 80, 0));
    String o4560 = withName(BazosPages.page("list_byt_o4560.html", 41, 80, 80, 0));
    FakeHttpSession http =
        new FakeHttpSession()
            .on(BazosPages.flats(0), uri -> BazosPages.html(uri, o0))
            .on(BazosPages.flats(40), uri -> BazosPages.html(uri, o4560));
    CollectingSink sink = new CollectingSink();
    new BazosAdapter(URI.create(BazosPages.BASE))
        .crawl(BazosAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http), sink);

    assertThat(sink.summaries()).hasSize(13);
    assertThat(sink.summaries()).allSatisfy(x -> assertThat(x.title()).startsWith("[jméno] – "));
    for (ListingSummary s : sink.summaries()) {
      assertNoName(s);
    }
  }

  @Test
  void noDetailCarriesTheName() {
    for (String id : List.of("900000025", "900000014", "900000001")) {
      String url = BazosPages.BASE + "/inzerat/" + id + "/x.php";
      String html = withName(FixtureLoader.text("bazos", "detail_" + id + ".html"));
      FakeHttpSession http =
          new FakeHttpSession()
              .on(
                  url,
                  uri ->
                      BazosPages.response(
                          200,
                          uri,
                          html.replace(
                              "<H1 class=nadpisdetail>", "<H1 class=nadpisdetail>" + NAME + ": ")));
      DetailResult r =
          new BazosAdapter(URI.create(BazosPages.BASE))
              .fetchDetail(
                  new ListingRef(1, id, url, PropertyType.UNKNOWN), TestCrawlContext.of(http));
      assertThat(r).isInstanceOf(DetailResult.Active.class);
      ListingDetail d = ((DetailResult.Active) r).detail();
      assertThat(d.descriptionText()).contains("Kontakt: [jméno] nebo [jméno].");
      assertThat(d.fields().title()).startsWith("[jméno]: ");
      assertNoName(d);
    }
  }

  @Test
  void theUnscrubbedFixturesNeverEmitTheirLabelEither() {
    // the scrubbed label "Prodejce" stands for a name: it is redacted from the ads' text as well
    String html =
        FixtureLoader.text("bazos", "list_byt_o0.html")
            .replace(
                ">Prodám byt 3+1 v Třinci, testovací inzerát.</a></h2>",
                ">Prodejce prodá byt 3+1 v Třinci</a></h2>");
    FakeHttpSession http =
        new FakeHttpSession().on(BazosPages.flats(0), uri -> BazosPages.html(uri, html));
    CollectingSink sink = new CollectingSink();
    new BazosAdapter(URI.create(BazosPages.BASE))
        .crawl(BazosAdapter.FLATS, CrawlMode.FULL, TestCrawlContext.of(http).withMaxPages(1), sink);
    assertThat(sink.summaries()).hasSize(8);
    assertThat(sink.summaries())
        .filteredOn(x -> x.externalId().equals("900000025"))
        .singleElement()
        .satisfies(x -> assertThat(x.title()).isEqualTo("[jméno] prodá byt 3+1 v Třinci"));
    sink.summaries().forEach(BazosPrivacyTest::assertNoName);
  }

  @Test
  void theSellerNeverPrintsItsLabel() {
    BazosSeller s = BazosSeller.parse("odeslatakci('rating','1','2','" + NAME + "')");
    assertThat(s).isNotNull();
    assertThat(s.toString()).doesNotContain("Zdeňka", "Mrázková", "1", "2");
    assertThat(s.agencyName()).isNull();
    assertThat(s.redact("Volám " + NAME + " a paní MRÁZKOVÁ, Ostrava"))
        .isEqualTo("Volám [jméno] a paní [jméno], Ostrava");
  }

  /** INT: the live site form-encodes the label; the scrubbed fixtures did not show it. */
  @Test
  void aFormEncodedLabelIsDecodedBeforeUse() {
    BazosSeller mixed =
        BazosSeller.parse(
            "odeslatakci('rating','1','2','Zde%C5%88ka+Mr%C3%A1zkov%C3%A1+-+TESTREALITY%2C+s.r.o.')");
    assertThat(mixed.agencyName())
        .isNotNull()
        .isEqualTo(AgencyNames.companyOrNull("Zdeňka Mrázková - TESTREALITY, s.r.o."))
        .doesNotContain("Zde", "Vzor", "%", "+");
    BazosSeller person =
        BazosSeller.parse("odeslatakci('rating','1','2','Zde%C5%88ka+Mr%C3%A1zkov%C3%A1')");
    assertThat(person.agencyName()).isNull();
    assertThat(person.redact("Volejte Zdeňka Mrázková, Ostrava"))
        .isEqualTo("Volejte [jméno], Ostrava");
    BazosSeller notEncoded = BazosSeller.parse("odeslatakci('rating','1','2','Sleva 100%')");
    assertThat(notEncoded).isNotNull();
    assertThat(notEncoded.agencyName()).isNull();
  }

  @Test
  void companyLabelsAndListingWordsStayInTheText() {
    BazosSeller company =
        BazosSeller.parse("odeslatakci('rating','1','2','Bydlení Ostrava s.r.o.')");
    assertThat(company.redact("Bydlení Ostrava s.r.o. nabízí"))
        .isEqualTo("Bydlení Ostrava s.r.o. nabízí");
    BazosSeller word = BazosSeller.parse("odeslatakci('rating','1','2','Majitel')");
    assertThat(word.redact("Přímý majitel prodává")).isEqualTo("Přímý majitel prodává");
    BazosSeller okres = BazosSeller.parse("odeslatakci('rating','1','2','Petr Opava')");
    assertThat(okres.redact("Byt v Opavě, Opava, volejte Petr Opava"))
        .isEqualTo("Byt v Opavě, Opava, volejte [jméno]");
  }
}
