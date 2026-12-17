package cz.propertytracker.mcp;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.RowMapper;

/**
 * Maps a row to a compact JSON-ready map: column name to value, null columns left out, timestamps
 * as ISO-8601 instants, arrays as lists, whole numerics as longs.
 */
final class CompactRows implements RowMapper<Map<String, Object>> {

  static final CompactRows INSTANCE = new CompactRows();

  private CompactRows() {}

  @Override
  public Map<String, Object> mapRow(ResultSet rs, int rowNum) throws SQLException {
    ResultSetMetaData md = rs.getMetaData();
    Map<String, Object> row = new LinkedHashMap<>();
    for (int i = 1; i <= md.getColumnCount(); i++) {
      Object value = value(rs, i, md.getColumnType(i));
      if (value != null) {
        row.put(md.getColumnLabel(i), value);
      }
    }
    return row;
  }

  private static Object value(ResultSet rs, int i, int type) throws SQLException {
    return switch (type) {
      case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> {
        Timestamp t = rs.getTimestamp(i);
        yield t == null ? null : t.toInstant().toString();
      }
      case Types.DATE -> {
        java.sql.Date d = rs.getDate(i);
        yield d == null ? null : d.toLocalDate().toString();
      }
      case Types.ARRAY -> {
        Array a = rs.getArray(i);
        yield a == null ? null : Arrays.asList((Object[]) a.getArray());
      }
      case Types.NUMERIC, Types.DECIMAL -> number(rs.getBigDecimal(i));
      default -> rs.getObject(i);
    };
  }

  /** 65.00 becomes 65, 5.50 becomes 5.5 (never in exponent notation). */
  static Object number(BigDecimal value) {
    if (value == null) {
      return null;
    }
    BigDecimal n = value.stripTrailingZeros();
    if (n.scale() <= 0) {
      return n.toBigIntegerExact().longValueExact();
    }
    return n;
  }
}
