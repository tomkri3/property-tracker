package cz.propertytracker.web;

import cz.propertytracker.watchlist.WatchlistService;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The web UI's own watchlist SQL: editing a note ({@link WatchlistService} has no such operation)
 * and the property of each watched listing. Adding and removing go through {@link
 * WatchlistService}.
 */
@Repository
public class WebWatchlistQueries {

  private final JdbcClient jdbc;

  public WebWatchlistQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Sets the note of an actively watched listing; blank clears it. E-mail addresses, phone numbers
   * and personal names are replaced first ({@link WatchlistService#cleanNote}).
   *
   * @return false if the listing is not actively watched
   * @throws IllegalArgumentException if the note is longer than {@value WatchlistService#MAX_NOTE}
   *     characters
   */
  public boolean updateNote(long listingId, String note) {
    String text;
    try {
      text = WatchlistService.cleanNote(note);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "the note is longer than " + WatchlistService.MAX_NOTE + " characters");
    }
    return jdbc.sql("update watchlist set note = :note where listing_id = :id and active")
            .param("note", text)
            .param("id", listingId)
            .update()
        == 1;
  }

  /** {@code listing.property_id} of each listing whose property has a row in {@code v_property}. */
  public Map<Long, Long> propertyIds(Collection<Long> listingIds) {
    Map<Long, Long> out = new HashMap<>();
    if (listingIds.isEmpty()) {
      return out;
    }
    jdbc.sql(
            "select id, property_id from listing where id in (:ids) and property_id is not null"
                + " and exists (select 1 from v_property p where p.property_id = listing.property_id)")
        .param("ids", List.copyOf(listingIds))
        .query((RowCallbackHandler) rs -> out.put(rs.getLong("id"), rs.getLong("property_id")));
    return out;
  }
}
