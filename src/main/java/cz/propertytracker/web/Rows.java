package cz.propertytracker.web;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Lenient column readers: whole numbers are read through {@link BigDecimal}, so a column works
 * whether the view declares it integer, bigint or numeric.
 */
final class Rows {

  private Rows() {}

  static Long longOrNull(ResultSet rs, String column) throws SQLException {
    BigDecimal v = rs.getBigDecimal(column);
    return v == null ? null : v.longValue();
  }

  static Integer intOrNull(ResultSet rs, String column) throws SQLException {
    BigDecimal v = rs.getBigDecimal(column);
    return v == null ? null : v.intValue();
  }

  static Double doubleOrNull(ResultSet rs, String column) throws SQLException {
    double v = rs.getDouble(column);
    return rs.wasNull() ? null : v;
  }

  /** A boolean column; null reads as false. */
  static boolean flag(ResultSet rs, String column) throws SQLException {
    return rs.getBoolean(column);
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  /** A text[] column; null reads as an empty list, null elements are dropped. */
  static List<String> strings(ResultSet rs, String column) throws SQLException {
    Array array = rs.getArray(column);
    if (array == null) {
      return List.of();
    }
    try {
      return Arrays.stream((Object[]) array.getArray())
          .filter(Objects::nonNull)
          .map(String::valueOf)
          .toList();
    } finally {
      array.free();
    }
  }

  /** Any column as text (numbers without trailing zeros), or null. */
  static String text(ResultSet rs, String column) throws SQLException {
    Object v = rs.getObject(column);
    if (v == null) {
      return null;
    }
    if (v instanceof BigDecimal d) {
      return d.stripTrailingZeros().toPlainString();
    }
    return String.valueOf(v);
  }
}
