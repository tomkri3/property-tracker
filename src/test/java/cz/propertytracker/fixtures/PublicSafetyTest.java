package cz.propertytracker.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Generic public-repo gate over the test fixtures, run in every build.
 *
 * <p>The same patterns as {@code tools/fixtures/check_public.py}, which also scans every tracked
 * file and can take a local denylist of real values. Here only the generic patterns run:
 * third-party keys and tracking IDs (Google API keys, GTM, GA4, Clarity, reCAPTCHA site keys, map
 * keys passed as {@code key=}), JWTs, private IPv4 addresses, e-mail addresses outside the example
 * domains and Czech phone numbers outside a small synthetic allowlist.
 */
class PublicSafetyTest {

  private static final Path FIXTURES = Path.of("src", "test", "resources", "fixtures");
  private static final Set<String> EXAMPLE_DOMAINS =
      Set.of("example.com", "example.org", "example.net", "example.cz", "example.invalid");
  private static final Set<String> PHONE_ALLOWLIST =
      Set.of(
          "603123456",
          "777123456",
          "777654321",
          "777888999",
          "596123456",
          "903123456",
          "123456789",
          "987654321",
          "000000000",
          "456777654",
          "421903123");

  private static final Pattern GOOGLE_API_KEY = Pattern.compile("AIza[0-9A-Za-z_\\-]{35}");
  private static final Pattern GTM_ID = Pattern.compile("GTM-[A-Z0-9]{4,}");
  private static final Pattern GA4_ID =
      Pattern.compile("(?<![A-Za-z0-9_])G-[A-Z0-9]{8,}(?![A-Za-z0-9])");
  private static final Pattern CLARITY =
      Pattern.compile("clarity\\(\\s*['\"]set['\"]|clarity\\.ms/tag/");
  private static final Pattern RECAPTCHA_KEY = Pattern.compile("6L[0-9A-Za-z_\\-]{38}");
  private static final Pattern MAP_KEY_PARAM = Pattern.compile("key=[0-9A-Za-z_\\-]{20,}");
  private static final Pattern JWT =
      Pattern.compile("eyJ[0-9A-Za-z_\\-]{5,}\\.[0-9A-Za-z_\\-]{5,}\\.[0-9A-Za-z_\\-]{5,}");
  private static final Pattern PRIVATE_IPV4 =
      Pattern.compile(
          "(?<![0-9.])(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3}|"
              + "172\\.(1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})(?![0-9.])");
  private static final Pattern EMAIL =
      Pattern.compile(
          "(?<![A-Za-z0-9._%+\\-])[A-Za-z0-9._%+\\-]+@([A-Za-z0-9\\-]+\\.)+[A-Za-z]{2,}");
  private static final Pattern CZECH_PHONE =
      Pattern.compile(
          "(?<![0-9])(?:\\+420|00420)[ \\-]?\\d{3}[ \\-]?\\d{3}[ \\-]?\\d{3}(?![0-9])"
              + "|(?<![0-9.,])[2-9]\\d{2}[ \\-]\\d{3}[ \\-]\\d{3}(?![0-9])");
  private static final Pattern PRICE_AFTER = Pattern.compile("\\s*(Kč|CZK|m²|m2)");

  @Test
  void fixturesHoldNoThirdPartyKeysTrackingIdsOrRealLookingContactData() throws IOException {
    List<String> hits = new ArrayList<>();
    int files = 0;
    try (Stream<Path> walk = Files.walk(FIXTURES)) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        if (text.indexOf('\u0000') >= 0) {
          continue;
        }
        files++;
        String name = FIXTURES.relativize(file).toString().replace('\\', '/');
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
          scanLine(name, i + 1, lines[i], hits);
        }
      }
    }
    assertThat(files).as("fixture files scanned").isGreaterThan(50);
    assertThat(hits).as("generic public-safety hits").isEmpty();
  }

  private static void scanLine(String file, int lineNo, String line, List<String> hits) {
    check(file, lineNo, "google-api-key", GOOGLE_API_KEY, line, hits);
    check(file, lineNo, "gtm-id", GTM_ID, line, hits);
    check(file, lineNo, "ga4-id", GA4_ID, line, hits);
    check(file, lineNo, "clarity", CLARITY, line, hits);
    check(file, lineNo, "recaptcha-site-key", RECAPTCHA_KEY, line, hits);
    check(file, lineNo, "map-key-param", MAP_KEY_PARAM, line, hits);
    check(file, lineNo, "jwt", JWT, line, hits);
    check(file, lineNo, "private-ipv4", PRIVATE_IPV4, line, hits);
    Matcher email = EMAIL.matcher(line);
    while (email.find()) {
      String domain = email.group().substring(email.group().lastIndexOf('@') + 1).toLowerCase();
      if (!EXAMPLE_DOMAINS.contains(domain)) {
        hits.add(file + ":" + lineNo + " [email]");
      }
    }
    Matcher phone = CZECH_PHONE.matcher(line);
    while (phone.find()) {
      if (PRICE_AFTER.matcher(line).region(phone.end(), line.length()).lookingAt()) {
        continue;
      }
      String digits = phone.group().replaceAll("\\D", "");
      if (digits.startsWith("00420")) {
        digits = digits.substring(5);
      } else if (digits.startsWith("420")) {
        digits = digits.substring(3);
      }
      String core = digits.substring(Math.max(0, digits.length() - 9));
      if (!PHONE_ALLOWLIST.contains(core) && !core.startsWith("000")) {
        hits.add(file + ":" + lineNo + " [czech-phone]");
      }
    }
  }

  private static void check(
      String file, int lineNo, String rule, Pattern pattern, String line, List<String> hits) {
    if (pattern.matcher(line).find()) {
      hits.add(file + ":" + lineNo + " [" + rule + "]");
    }
  }
}
