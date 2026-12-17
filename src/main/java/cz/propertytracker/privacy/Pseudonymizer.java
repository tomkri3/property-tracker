package cz.propertytracker.privacy;

import cz.propertytracker.config.TrackerProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Pseudonymises seller grouping IDs (bazos user_id / phone_id): lower-case hex HMAC-SHA256 of the
 * raw ID keyed with {@code TRACKER_HASH_SALT}. Backs {@code CrawlContext.pseudonymize}. The raw ID
 * and the salt are never logged or stored.
 */
@Component
public class Pseudonymizer {

  private static final String ALGORITHM = "HmacSHA256";

  private final SecretKeySpec key;

  @Autowired
  public Pseudonymizer(TrackerProperties properties) {
    this(properties.hashSalt());
  }

  /** For tests and tools: a pseudonymizer with an explicit salt. */
  public Pseudonymizer(String salt) {
    if (salt == null || salt.isBlank()) {
      throw new IllegalStateException("tracker.hash-salt (TRACKER_HASH_SALT) is not set");
    }
    this.key = new SecretKeySpec(salt.getBytes(StandardCharsets.UTF_8), ALGORITHM);
  }

  /** HMAC-SHA256 of {@code rawId} (its exact UTF-8 bytes) as 64 lower-case hex digits. */
  public String pseudonymize(String rawId) {
    Objects.requireNonNull(rawId, "rawId");
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(key);
      byte[] digest = mac.doFinal(rawId.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (InvalidKeyException e) {
      throw new IllegalStateException("invalid hash salt", e);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(ALGORITHM + " is not available", e);
    }
  }
}
