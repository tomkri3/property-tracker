package cz.propertytracker.mcp;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The {@code arguments} of a {@code tools/call}, read defensively (the SDK validates them against
 * the input schema first; this is the second line).
 */
final class ToolArgs {

  /** A tool call that cannot be answered: becomes a result with {@code isError: true}. */
  static final class ToolException extends RuntimeException {
    private final String error;

    ToolException(String error, String message) {
      super(message);
      this.error = error;
    }

    String error() {
      return error;
    }
  }

  private final Map<String, Object> args;

  ToolArgs(Map<String, Object> args) {
    this.args = args == null ? Map.of() : args;
  }

  static ToolException invalid(String message) {
    return new ToolException("invalid_arguments", message);
  }

  String requiredString(String name, int maxLength) {
    String s = optionalString(name, maxLength);
    if (s == null) {
      throw invalid(name + " is required");
    }
    return s;
  }

  /** A non-blank string (stripped), or null. */
  String optionalString(String name, int maxLength) {
    Object v = args.get(name);
    if (v == null) {
      return null;
    }
    if (!(v instanceof String s)) {
      throw invalid(name + " must be a string");
    }
    String t = s.strip();
    if (t.isEmpty()) {
      return null;
    }
    if (t.length() > maxLength) {
      throw invalid(name + " is longer than " + maxLength + " characters");
    }
    return t;
  }

  long requiredLong(String name, long min) {
    Long v = optionalLong(name, min, Long.MAX_VALUE);
    if (v == null) {
      throw invalid(name + " is required");
    }
    return v;
  }

  Long optionalLong(String name, long min, long max) {
    Object v = args.get(name);
    if (v == null) {
      return null;
    }
    long n;
    if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
      n = ((Number) v).longValue();
    } else if (v instanceof Number num && num.doubleValue() == Math.rint(num.doubleValue())) {
      n = (long) num.doubleValue();
    } else if (v instanceof String s && s.strip().matches("-?\\d{1,18}")) {
      n = Long.parseLong(s.strip());
    } else {
      throw invalid(name + " must be an integer");
    }
    if (n < min || n > max) {
      throw invalid(name + " must be between " + min + " and " + max);
    }
    return n;
  }

  Boolean optionalBoolean(String name) {
    Object v = args.get(name);
    if (v == null) {
      return null;
    }
    if (v instanceof Boolean b) {
      return b;
    }
    throw invalid(name + " must be true or false");
  }

  /** One of {@code allowed} (case-insensitive, returned upper case), or null. */
  String optionalEnum(String name, Set<String> allowed) {
    String s = optionalString(name, 40);
    if (s == null) {
      return null;
    }
    String u = s.toUpperCase(Locale.ROOT);
    if (!allowed.contains(u)) {
      throw invalid(name + " must be one of " + allowed.stream().sorted().toList());
    }
    return u;
  }

  /** A comma-separated string as a list of non-blank parts, or null. */
  List<String> optionalList(String name, int maxLength) {
    String s = optionalString(name, maxLength);
    if (s == null) {
      return null;
    }
    List<String> parts = List.of(s.split(",")).stream().map(String::strip).toList();
    return parts.stream().filter(p -> !p.isEmpty()).toList();
  }
}
