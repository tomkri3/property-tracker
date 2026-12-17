package cz.propertytracker.api.admin;

import cz.propertytracker.privacy.StoredDataRedactor;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Privacy maintenance (behind {@code ApiTokenFilter}, like every {@code /api/**} path).
 *
 * <ul>
 *   <li>{@code POST /api/admin/redact-stored}: 200 with the counts of {@link
 *       StoredDataRedactor.Report}; re-applies the current redactor to the stored titles, URLs,
 *       locality texts, raw feature values, descriptions, payloads and watchlist notes, without any
 *       HTTP request. Idempotent. 409 while a pass is running.
 * </ul>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminPrivacyController {

  private final StoredDataRedactor redactor;

  public AdminPrivacyController(StoredDataRedactor redactor) {
    this.redactor = redactor;
  }

  @PostMapping("/redact-stored")
  public StoredDataRedactor.Report redactStored() {
    return redactor.redactStored();
  }

  @ExceptionHandler(StoredDataRedactor.BusyException.class)
  ResponseEntity<Map<String, Object>> busy(StoredDataRedactor.BusyException e) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(Map.of("status", 409, "error", "busy", "message", e.getMessage()));
  }
}
