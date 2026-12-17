package cz.propertytracker.privacy;

import java.sql.Types;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Re-applies {@link PiiRedactor} to what is already stored, so rows written before a redactor fix
 * lose their personal data too. No HTTP request, no {@code crawl_run} row.
 *
 * <ul>
 *   <li>{@code listing.title}, {@code heating_raw}, {@code building_condition_raw}: {@link
 *       PiiRedactor#redact};
 *   <li>{@code listing.locality_text}: {@link PiiRedactor#redactContacts} (street names stay);
 *   <li>{@code listing.url}: {@link PiiRedactor#redactUrl(String, String)} with the external ID (a
 *       bazos URL becomes {@code /inzerat/<id>/x.php}: its slug is the seller's title);
 *   <li>{@code watchlist.note}: {@link PiiRedactor#redactContacts};
 *   <li>{@code listing_detail.description_text}: {@link PiiRedactor#redact} (also the length cap);
 *   <li>{@code listing_detail.payload}: every string value, {@link PiiRedactor#redactJsonObject}.
 * </ul>
 *
 * <p>Rows are read in pages by id and only changed rows are written, each update on its own and
 * only if the row still holds the values that were read (a concurrent crawl wins; its values are
 * redacted on the way in anyway). Running it twice changes nothing the second time. Logs counts,
 * never values.
 */
@Service
public class StoredDataRedactor {

  private static final Logger log = LoggerFactory.getLogger(StoredDataRedactor.class);
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final int PAGE = 500;

  /**
   * What a pass changed.
   *
   * @param listings {@code listing} rows read
   * @param titles titles changed
   * @param urls URLs changed
   * @param localities locality texts changed
   * @param rawValues heating or building-condition raw values changed (rows)
   * @param details {@code listing_detail} rows read
   * @param descriptions descriptions changed
   * @param payloads payloads changed
   * @param notes watchlist notes changed
   * @param skipped rows changed by someone else between read and write (left for the next pass)
   * @param errors rows that could not be written (logged)
   */
  public record Report(
      int listings,
      int titles,
      int urls,
      int localities,
      int rawValues,
      int details,
      int descriptions,
      int payloads,
      int notes,
      int skipped,
      int errors) {

    /** Rows written. */
    public int changed() {
      return titles + urls + localities + rawValues + descriptions + payloads + notes;
    }
  }

  /** Another pass is running. */
  public static class BusyException extends RuntimeException {
    public BusyException() {
      super("a redact-stored pass is already running");
    }
  }

  private record ListingRow(
      long id,
      String externalId,
      String url,
      String title,
      String locality,
      String heatingRaw,
      String conditionRaw) {}

  private record DetailRow(long listingId, String description, String payload) {}

  private final ObjectProvider<JdbcClient> jdbcProvider;
  private final AtomicBoolean running = new AtomicBoolean();
  private JdbcClient jdbc;

  /**
   * @param jdbc resolved on first use: the live harness scans this package without a database
   */
  public StoredDataRedactor(ObjectProvider<JdbcClient> jdbc) {
    this.jdbcProvider = jdbc;
  }

  /**
   * One pass over {@code listing} and {@code listing_detail}.
   *
   * @throws BusyException if a pass is already running
   */
  public Report redactStored() {
    if (!running.compareAndSet(false, true)) {
      throw new BusyException();
    }
    try {
      jdbc = jdbcProvider.getObject();
      Counter c = new Counter();
      redactListings(c);
      redactDetails(c);
      redactNotes(c);
      Report r =
          new Report(
              c.listings,
              c.titles,
              c.urls,
              c.localities,
              c.rawValues,
              c.details,
              c.descriptions,
              c.payloads,
              c.notes,
              c.skipped,
              c.errors);
      log.info(
          "privacy redact-stored listings={} titles={} urls={} localities={} rawValues={}"
              + " details={} descriptions={} payloads={} notes={} skipped={} errors={}",
          r.listings(),
          r.titles(),
          r.urls(),
          r.localities(),
          r.rawValues(),
          r.details(),
          r.descriptions(),
          r.payloads(),
          r.notes(),
          r.skipped(),
          r.errors());
      return r;
    } finally {
      running.set(false);
    }
  }

  private static final class Counter {
    int listings;
    int titles;
    int urls;
    int localities;
    int rawValues;
    int details;
    int descriptions;
    int payloads;
    int notes;
    int skipped;
    int errors;
  }

  // --- listing ----------------------------------------------------------------------------------

  private void redactListings(Counter c) {
    long after = 0;
    while (true) {
      List<ListingRow> page =
          jdbc.sql(
                  """
                  select id, external_id, url, title, locality_text, heating_raw,
                    building_condition_raw
                  from listing where id > :after order by id limit :limit
                  """)
              .param("after", after)
              .param("limit", PAGE)
              .query((rs, n) ->
                  new ListingRow(
                      rs.getLong("id"),
                      rs.getString("external_id"),
                      rs.getString("url"),
                      rs.getString("title"),
                      rs.getString("locality_text"),
                      rs.getString("heating_raw"),
                      rs.getString("building_condition_raw")))
              .list();
      if (page.isEmpty()) {
        return;
      }
      for (ListingRow row : page) {
        c.listings++;
        redactListing(row, c);
      }
      after = page.getLast().id();
    }
  }

  private void redactListing(ListingRow row, Counter c) {
    String url = PiiRedactor.redactUrl(row.url(), row.externalId());
    String title = PiiRedactor.redact(row.title());
    String locality = PiiRedactor.redactContacts(row.locality());
    String heatingRaw = PiiRedactor.redact(row.heatingRaw());
    String conditionRaw = PiiRedactor.redact(row.conditionRaw());
    boolean urlChanged = !Objects.equals(url, row.url());
    boolean titleChanged = !Objects.equals(title, row.title());
    boolean localityChanged = !Objects.equals(locality, row.locality());
    boolean rawChanged =
        !Objects.equals(heatingRaw, row.heatingRaw())
            || !Objects.equals(conditionRaw, row.conditionRaw());
    if (!(urlChanged || titleChanged || localityChanged || rawChanged)) {
      return;
    }
    try {
      int updated =
          jdbc.sql(
                  """
                  update listing set url = :url, title = :title, locality_text = :locality,
                    heating_raw = :heatingRaw, building_condition_raw = :conditionRaw
                  where id = :id and url = :oldUrl
                    and title is not distinct from :oldTitle
                    and locality_text is not distinct from :oldLocality
                    and heating_raw is not distinct from :oldHeatingRaw
                    and building_condition_raw is not distinct from :oldConditionRaw
                  """)
              .paramSource(
                  new MapSqlParameterSource()
                      .addValue("id", row.id(), Types.BIGINT)
                      .addValue("url", url, Types.VARCHAR)
                      .addValue("title", title, Types.VARCHAR)
                      .addValue("locality", locality, Types.VARCHAR)
                      .addValue("heatingRaw", heatingRaw, Types.VARCHAR)
                      .addValue("conditionRaw", conditionRaw, Types.VARCHAR)
                      .addValue("oldUrl", row.url(), Types.VARCHAR)
                      .addValue("oldTitle", row.title(), Types.VARCHAR)
                      .addValue("oldLocality", row.locality(), Types.VARCHAR)
                      .addValue("oldHeatingRaw", row.heatingRaw(), Types.VARCHAR)
                      .addValue("oldConditionRaw", row.conditionRaw(), Types.VARCHAR))
              .update();
      if (updated == 0) {
        c.skipped++;
        return;
      }
      c.urls += urlChanged ? 1 : 0;
      c.titles += titleChanged ? 1 : 0;
      c.localities += localityChanged ? 1 : 0;
      c.rawValues += rawChanged ? 1 : 0;
    } catch (DataAccessException e) {
      c.errors++;
      log.warn("privacy redact-stored listing={} not written: {}", row.id(), e.getClass());
    }
  }

  // --- listing_detail ---------------------------------------------------------------------------

  private void redactDetails(Counter c) {
    long after = 0;
    while (true) {
      List<DetailRow> page =
          jdbc.sql(
                  """
                  select listing_id, description_text, payload::text as payload
                  from listing_detail where listing_id > :after order by listing_id limit :limit
                  """)
              .param("after", after)
              .param("limit", PAGE)
              .query((rs, n) ->
                  new DetailRow(
                      rs.getLong("listing_id"),
                      rs.getString("description_text"),
                      rs.getString("payload")))
              .list();
      if (page.isEmpty()) {
        return;
      }
      for (DetailRow row : page) {
        c.details++;
        redactDetail(row, c);
      }
      after = page.getLast().listingId();
    }
  }

  private void redactDetail(DetailRow row, Counter c) {
    String description = PiiRedactor.redact(row.description());
    boolean descriptionChanged = !Objects.equals(description, row.description());
    String payload = row.payload();
    String redactedPayload = PiiRedactor.redactJsonObject(row.payload());
    boolean payloadChanged = redactedPayload != null && !sameJson(row.payload(), redactedPayload);
    if (payloadChanged) {
      payload = redactedPayload;
    }
    if (!(descriptionChanged || payloadChanged)) {
      return;
    }
    try {
      int updated =
          jdbc.sql(
                  """
                  update listing_detail set description_text = :description,
                    payload = cast(:payload as jsonb)
                  where listing_id = :id
                    and description_text is not distinct from :oldDescription
                    and payload = cast(:oldPayload as jsonb)
                  """)
              .paramSource(
                  new MapSqlParameterSource()
                      .addValue("id", row.listingId(), Types.BIGINT)
                      .addValue("description", description, Types.VARCHAR)
                      .addValue("payload", payload, Types.VARCHAR)
                      .addValue("oldDescription", row.description(), Types.VARCHAR)
                      .addValue("oldPayload", row.payload(), Types.VARCHAR))
              .update();
      if (updated == 0) {
        c.skipped++;
        return;
      }
      c.descriptions += descriptionChanged ? 1 : 0;
      c.payloads += payloadChanged ? 1 : 0;
    } catch (DataAccessException e) {
      c.errors++;
      log.warn("privacy redact-stored detail={} not written: {}", row.listingId(), e.getClass());
    }
  }

  // --- watchlist --------------------------------------------------------------------------------

  private record NoteRow(long listingId, String note) {}

  private void redactNotes(Counter c) {
    long after = 0;
    while (true) {
      List<NoteRow> page =
          jdbc.sql(
                  """
                  select listing_id, note from watchlist
                  where listing_id > :after and note is not null order by listing_id limit :limit
                  """)
              .param("after", after)
              .param("limit", PAGE)
              .query((rs, n) -> new NoteRow(rs.getLong("listing_id"), rs.getString("note")))
              .list();
      if (page.isEmpty()) {
        return;
      }
      for (NoteRow row : page) {
        String note = PiiRedactor.redactContacts(row.note());
        if (Objects.equals(note, row.note())) {
          continue;
        }
        try {
          int updated =
              jdbc.sql("update watchlist set note = :note where listing_id = :id and note = :old")
                  .param("note", note)
                  .param("id", row.listingId())
                  .param("old", row.note())
                  .update();
          if (updated == 0) {
            c.skipped++;
          } else {
            c.notes++;
          }
        } catch (DataAccessException e) {
          c.errors++;
          log.warn(
              "privacy redact-stored watchlist note={} not written: {}",
              row.listingId(),
              e.getClass());
        }
      }
      after = page.getLast().listingId();
    }
  }

  /** Same JSON value, whatever the formatting and key order ({@code jsonb} reformats). */
  private static boolean sameJson(String a, String b) {
    try {
      return JSON.readTree(a).equals(JSON.readTree(b));
    } catch (JacksonException e) {
      return false;
    }
  }
}
