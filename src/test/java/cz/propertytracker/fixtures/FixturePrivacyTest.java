package cz.propertytracker.fixtures;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps personal data out of the committed parser fixtures.
 *
 * <p>Every file under {@code src/test/resources/fixtures} is scanned for e-mail addresses and Czech
 * or Slovak phone numbers: in the raw text, after decoding HTML entities, after decoding
 * percent-escapes and after decoding JSON unicode escapes. The only values allowed are the scrub
 * placeholders: the domain {@code example.invalid} and the numbers {@code +420 000 000 0NN}. It
 * also checks that bazos seller labels and sreality user IDs stay anonymous. The fixtures are
 * produced by {@code tools/fixtures/scrub.py}; see {@code tools/fixtures/README.md}.
 */
class FixturePrivacyTest {

  private static final Path SOURCE_DIR = Path.of("src", "test", "resources", "fixtures");
  private static final int MIN_FILES = 50;
  private static final String ALLOWED_EMAIL_DOMAIN = "example.invalid";
  private static final Pattern PLACEHOLDER_PHONE = Pattern.compile("0000000\\d\\d");
  private static final Set<String> FILE_TLDS =
      Set.of("png", "jpg", "jpeg", "gif", "svg", "webp", "js", "css", "woff", "woff2", "ico");
  private static final String BAZOS_SELLER_PLACEHOLDER = "Prodejce";

  private static final int FLAGS = Pattern.UNICODE_CHARACTER_CLASS;
  private static final String NBSP = "\\x{a0}";
  private static final String BACKSLASH = "\\\\";

  /** The six characters of the JSON escape for a no-break space. */
  private static final String JSON_NBSP = "\\" + "u00a0";

  private static final String SEP = "(?:[ " + NBSP + ".\\-]|" + BACKSLASH + "u00a0|&nbsp;)";

  private static final Pattern EMAIL =
      Pattern.compile(
          "([A-Za-z0-9._%+\\-]+)(?:@|&#64;|&#x40;|%40|"
              + BACKSLASH
              + "u0040)([A-Za-z0-9\\-]+(?:\\.[A-Za-z0-9\\-]+)*\\.([A-Za-z]{2,}))");

  private static final List<Pattern> PHONES =
      List.of(
          // +420 / +421 / 00420 followed by nine digits, grouped or not
          Pattern.compile(
              "(?<![\\w+])(?:\\+|00)\\s?42[01]"
                  + SEP
                  + "?\\d{3}"
                  + SEP
                  + "?\\d{3}"
                  + SEP
                  + "?\\d{3}(?!\\d)",
              FLAGS),
          // national number grouped 3-3-3, not part of a longer number, not a price or an area
          Pattern.compile(
              "(?<![\\w.,/+\\-])(?<!\\d[ "
                  + NBSP
                  + ".])[2-9]\\d{2}"
                  + SEP
                  + "\\d{3}"
                  + SEP
                  + "\\d{3}(?!\\d)(?![ "
                  + NBSP
                  + ".\\-]\\d)(?!\\s?(?:Kč|Kc|CZK|EUR|€|,-|m²|m2))",
              FLAGS),
          // ungrouped Czech mobile number outside URLs, IDs and JSON numbers
          Pattern.compile(
              "(?<![\\w/=.:#%&?+\\-\\[,])(?:60[1-8]|70[2-5]|7[2-9]\\d)\\d{6}(?!\\w)", FLAGS),
          // Slovak national mobile number
          Pattern.compile("(?<![\\w+])09\\d{2}" + SEP + "?\\d{3}" + SEP + "?\\d{3}(?!\\d)", FLAGS),
          // any nine digits right after a contact word
          Pattern.compile(
              "(?i)\\b(?:tel|telefon|mobil|mob|volejte|volat|kontakt)\\w*\\.?:?\\s{0,3}"
                  + "((?:\\+\\s?42[01])?(?:[ "
                  + NBSP
                  + "./\\-]?\\d){9})(?!\\d)",
              FLAGS),
          // tel: links
          Pattern.compile("(?i)tel:([+\\d][\\d " + NBSP + "().\\-/]*\\d)", FLAGS));

  private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(?:(\\d+)|[xX]([0-9a-fA-F]+));");
  private static final Pattern JSON_ESCAPE = Pattern.compile(BACKSLASH + "u([0-9a-fA-F]{4})");
  private static final Pattern BAZOS_RATING =
      Pattern.compile("odeslatakci\\('rating','(\\d+)','(\\d+)','([^']*)'\\)");
  private static final Pattern JSON_USER_ID = Pattern.compile("\"user_id\":\\s*(\\d+)");

  @Test
  void fixturesContainNoEmailAddressesOrPhoneNumbers() throws Exception {
    Set<String> findings = new LinkedHashSet<>();
    List<Path> files = fixtureFiles();
    for (Path file : files) {
      String name = fixturesRoot().relativize(file).toString().replace('\\', '/');
      String raw = Files.readString(file, StandardCharsets.UTF_8);
      for (String text : views(raw)) {
        findEmails(name, text, findings);
        findPhones(name, text, findings);
      }
    }
    assertTrue(
        findings.isEmpty(),
        () ->
            "personal data in fixtures (scrub with tools/fixtures/scrub.py):\n"
                + String.join("\n", findings));
  }

  @Test
  void bazosSellersAndSrealityUsersStayAnonymous() throws Exception {
    List<String> findings = new ArrayList<>();
    for (Path file : fixtureFiles()) {
      String name = fixturesRoot().relativize(file).toString().replace('\\', '/');
      String raw = Files.readString(file, StandardCharsets.UTF_8);
      Matcher rating = BAZOS_RATING.matcher(raw);
      while (rating.find()) {
        if (!rating.group(3).equals(BAZOS_SELLER_PLACEHOLDER)) {
          findings.add(name + ": bazos seller label " + mask(rating.group(3)));
        }
      }
      if (name.endsWith(".json")) {
        Matcher userId = JSON_USER_ID.matcher(raw);
        while (userId.find()) {
          if (!userId.group(1).equals("0")) {
            findings.add(name + ": sreality user_id " + mask(userId.group(1)));
          }
        }
      }
    }
    assertTrue(findings.isEmpty(), () -> String.join("\n", findings));
  }

  private static void findEmails(String name, String text, Set<String> findings) {
    Matcher m = EMAIL.matcher(text);
    while (m.find()) {
      String tld = m.group(3).toLowerCase(Locale.ROOT);
      if (FILE_TLDS.contains(tld) || m.group(2).equalsIgnoreCase(ALLOWED_EMAIL_DOMAIN)) {
        continue;
      }
      findings.add(name + ": e-mail " + mask(m.group()));
    }
  }

  private static void findPhones(String name, String text, Set<String> findings) {
    for (Pattern phone : PHONES) {
      Matcher m = phone.matcher(text);
      while (m.find()) {
        String number = m.groupCount() > 0 ? m.group(1) : m.group();
        String digits = number.replace(JSON_NBSP, " ").replaceAll("\\D", "");
        if (digits.length() < 9) {
          continue;
        }
        String core = digits.substring(digits.length() - 9);
        if (!PLACEHOLDER_PHONE.matcher(core).matches()) {
          findings.add(name + ": phone " + mask(core));
        }
      }
    }
  }

  /** The raw text plus its entity-, percent- and JSON-decoded forms, where they differ. */
  private static List<String> views(String raw) {
    Set<String> views = new LinkedHashSet<>();
    views.add(raw);
    views.add(decodeEntities(raw));
    views.add(percentDecode(raw));
    views.add(jsonUnescape(raw));
    return new ArrayList<>(views);
  }

  private static String decodeEntities(String s) {
    Matcher m = NUMERIC_ENTITY.matcher(s);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      int cp = m.group(1) != null ? parse(m.group(1), 10) : parse(m.group(2), 16);
      String repl = Character.isValidCodePoint(cp) ? Character.toString(cp) : m.group();
      m.appendReplacement(out, Matcher.quoteReplacement(repl));
    }
    m.appendTail(out);
    return out.toString()
        .replace("&nbsp;", String.valueOf((char) 0xA0))
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&");
  }

  private static int parse(String digits, int radix) {
    try {
      return Integer.parseInt(digits, radix);
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  /** Lenient percent-decoding: valid %XX runs are read as UTF-8, everything else is kept. */
  private static String percentDecode(String s) {
    StringBuilder out = new StringBuilder(s.length());
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '%' && i + 2 < s.length() && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2))) {
        bytes.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
        i += 2;
        continue;
      }
      if (bytes.size() > 0) {
        out.append(bytes.toString(StandardCharsets.UTF_8));
        bytes.reset();
      }
      out.append(c);
    }
    if (bytes.size() > 0) {
      out.append(bytes.toString(StandardCharsets.UTF_8));
    }
    return out.toString();
  }

  private static boolean isHex(char c) {
    return Character.digit(c, 16) >= 0;
  }

  private static String jsonUnescape(String s) {
    Matcher m = JSON_ESCAPE.matcher(s);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String repl = Character.toString((char) Integer.parseInt(m.group(1), 16));
      m.appendReplacement(out, Matcher.quoteReplacement(repl));
    }
    m.appendTail(out);
    return out.toString();
  }

  /** Shows enough of a hit to find it without repeating the personal value in test reports. */
  private static String mask(String value) {
    int keep = Math.min(3, value.length());
    return value.substring(0, keep) + "*".repeat(value.length() - keep);
  }

  private static List<Path> fixtureFiles() throws IOException, URISyntaxException {
    Path root = fixturesRoot();
    List<Path> files;
    try (Stream<Path> walk = Files.walk(root)) {
      files = walk.filter(Files::isRegularFile).sorted().toList();
    }
    assertTrue(
        files.size() >= MIN_FILES,
        "expected at least "
            + MIN_FILES
            + " fixture files under "
            + root
            + ", got "
            + files.size());
    return files;
  }

  private static Path fixturesRoot() throws URISyntaxException {
    if (Files.isDirectory(SOURCE_DIR)) {
      return SOURCE_DIR;
    }
    URL url = FixturePrivacyTest.class.getResource("/fixtures");
    assertNotNull(url, "fixtures directory not found: " + SOURCE_DIR.toAbsolutePath());
    return Path.of(url.toURI());
  }
}
