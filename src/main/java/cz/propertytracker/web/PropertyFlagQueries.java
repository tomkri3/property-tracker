package cz.propertytracker.web;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only SQL of the red-flag and renovation badges: the view {@code v_property_flags}. */
@Repository
public class PropertyFlagQueries {

  private final JdbcClient jdbc;

  public PropertyFlagQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The flags of these properties, by property id; a property without flags and without a
   * renovation state is left out of the map.
   */
  public Map<Long, PropertyFlags> byProperty(Collection<Long> propertyIds) {
    Map<Long, PropertyFlags> out = new HashMap<>();
    if (propertyIds.isEmpty()) {
      return out;
    }
    jdbc.sql(
            "select property_id, flags, renovation from v_property_flags"
                + " where property_id in (:ids) and (flagged or renovation is not null)")
        .param("ids", List.copyOf(propertyIds))
        .query((rs, n) ->
            new PropertyFlags(
                rs.getLong("property_id"),
                Arrays.asList((String[]) rs.getArray("flags").getArray()),
                rs.getString("renovation")))
        .list()
        .forEach(f -> out.put(f.propertyId(), f));
    return out;
  }
}
