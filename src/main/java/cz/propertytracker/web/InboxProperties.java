package cz.propertytracker.web;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Extra rules of the "New" inbox ({@code /new}, {@code tracker.inbox}), applied on top of the
 * interest set. Unlike the interest profile they exclude on an unknown value. They do not change
 * the interest views, Changes, Bargains or Metabase.
 *
 * @param requirePrice {@code INBOX_REQUIRE_PRICE}: the best price must be known (not on request)
 * @param flatMinRooms {@code INBOX_FLAT_MIN_ROOMS}: flats need a known disposition whose leading
 *     number is at least this; null = off
 * @param cities {@code INBOX_CITIES}: towns as stored in the city column; a property without a city
 *     matches by a whole word of the locality of one of its listings; empty = off
 */
@ConfigurationProperties("tracker.inbox")
public record InboxProperties(
    @DefaultValue("true") boolean requirePrice,
    Integer flatMinRooms,
    @DefaultValue List<String> cities) {

  public InboxProperties {
    if (flatMinRooms != null && flatMinRooms <= 0) {
      throw new IllegalStateException(
          "INBOX_FLAT_MIN_ROOMS must be positive or empty, not " + flatMinRooms);
    }
    List<String> clean = new ArrayList<>();
    if (cities != null) {
      for (String c : cities) {
        if (c != null && !c.isBlank()) {
          clean.add(c.strip());
        }
      }
    }
    cities = List.copyOf(new LinkedHashSet<>(clean));
  }

  /** The rules in one line for the page, or null when none is on. */
  public String describe() {
    List<String> parts = new ArrayList<>();
    if (requirePrice) {
      parts.add("known price");
    }
    if (flatMinRooms != null) {
      parts.add("flats " + flatMinRooms + "+ rooms");
    }
    if (!cities.isEmpty()) {
      parts.add(String.join(", ", cities));
    }
    return parts.isEmpty() ? null : String.join(" · ", parts);
  }

  /** Lower-case town names, for the comparison with the city column. */
  String[] cityNames() {
    return cities.stream().map(c -> c.toLowerCase(java.util.Locale.ROOT)).toArray(String[]::new);
  }

  /** One POSIX regex per town matching it as a whole word (case-insensitive with {@code ~*}). */
  String[] cityPatterns() {
    String b = String.valueOf((char) 92);
    return cities.stream()
        .map(c -> b + "m" + c.replaceAll("([^\\p{L}\\p{N} ])", b + b + "$1") + b + "M")
        .toArray(String[]::new);
  }
}
