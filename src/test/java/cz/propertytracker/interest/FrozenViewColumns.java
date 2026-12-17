package cz.propertytracker.interest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The frozen view columns of docs/CONTRACTS.md §5 ({@code v_interest_listings} in §5.2, {@code
 * v_watchlist} in §5.3), read from the document itself, and the actual columns of a view, both as
 * {@code "name type"} lines in order, so a test compares the two lists.
 */
public final class FrozenViewColumns {

  /** The contract document, relative to the project directory (Gradle's test working dir). */
  public static final Path CONTRACTS = Path.of("docs", "CONTRACTS.md");

  private static final Pattern ROW =
      Pattern.compile("^\\|\\s*(\\d+)\\s*\\|\\s*`([a-z0-9_]+)`\\s*\\|\\s*([^|]+?)\\s*\\|");

  /** Columns 1–33: the ones {@code v_watchlist} shares with {@code v_interest_listings} first. */
  public static final int SHARED = 33;

  /** The building-feature columns (FEAT) that end both views, in order. */
  public static final List<String> FEATURES =
      List.of(
          "heating text[]",
          "heating_raw text",
          "insulation text",
          "reconstructed text",
          "reconstruction_year integer",
          "building_condition text",
          "energy_class text");

  /**
   * P2-A (V7): the columns appended to {@code v_interest_listings}, {@code v_watchlist}, {@code
   * v_rpt_listings} and {@code v_removed_listings}, in order (CONTRACTS.md §5.2–§5.5 since the
   * phase-2 integration).
   */
  public static final List<String> PROPERTY = List.of("property_id bigint", "relisted boolean");

  private FrozenViewColumns() {}

  /**
   * {@code columns} followed by {@link #PROPERTY}, unless they already end with them (once
   * CONTRACTS.md lists them too).
   */
  public static List<String> withProperty(List<String> columns) {
    int n = columns.size();
    if (n >= PROPERTY.size() && columns.subList(n - PROPERTY.size(), n).equals(PROPERTY)) {
      return columns;
    }
    List<String> all = new ArrayList<>(columns);
    all.addAll(PROPERTY);
    return all;
  }

  /** {@code columns} without {@link #PROPERTY} at the end (which must be there). */
  public static List<String> withoutProperty(List<String> columns) {
    int n = columns.size();
    if (n < PROPERTY.size() || !columns.subList(n - PROPERTY.size(), n).equals(PROPERTY)) {
      throw new AssertionError("the view does not end with " + PROPERTY + ": " + columns);
    }
    return columns.subList(0, n - PROPERTY.size());
  }

  /** §5.2: the 40 columns of {@code v_interest_listings} (33, then the building features). */
  public static List<String> interestListings() {
    return rows(section("### 5.2 ", "### 5.3 "));
  }

  /**
   * §5.3: columns 1–33 of {@code v_interest_listings}, then the watchlist columns 34–41 and the
   * building features 42–48 (both listed in §5.3).
   */
  public static List<String> watchlist() {
    List<String> all = new ArrayList<>(interestListings().subList(0, SHARED));
    all.addAll(rows(section("### 5.3 ", "### 5.4 ")));
    return all;
  }

  /**
   * The columns of {@code view} in the database, as {@code "name type"} in the contract's terms.
   */
  public static List<String> actual(JdbcClient jdbc, String view) {
    return jdbc.sql(
            """
            select column_name, data_type, udt_name from information_schema.columns
            where table_schema = current_schema() and table_name = :view
            order by ordinal_position
            """)
        .param("view", view)
        .query((rs, n) ->
            rs.getString("column_name")
                + " "
                + contractType(rs.getString("data_type"), rs.getString("udt_name")))
        .list();
  }

  private static String contractType(String dataType, String udtName) {
    if ("ARRAY".equals(dataType)) {
      return udtName.substring(1) + "[]";
    }
    return Map.of("timestamp with time zone", "timestamptz").getOrDefault(dataType, dataType);
  }

  private static List<String> section(String from, String to) {
    List<String> lines;
    try {
      lines = Files.readAllLines(CONTRACTS, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    int start = -1;
    for (int i = 0; i < lines.size(); i++) {
      if (start < 0 && lines.get(i).startsWith(from)) {
        start = i;
      } else if (start >= 0 && lines.get(i).startsWith(to)) {
        return lines.subList(start, i);
      }
    }
    throw new IllegalStateException("section " + from + " not found in " + CONTRACTS);
  }

  private static List<String> rows(List<String> section) {
    List<String> out = new ArrayList<>();
    for (String line : section) {
      Matcher m = ROW.matcher(line);
      if (m.find()) {
        out.add(m.group(2) + " " + m.group(3).strip());
      }
    }
    return out;
  }
}
