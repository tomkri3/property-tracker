package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.crawl.http.FetchFailedException;
import cz.propertytracker.crawl.http.SourceBlockedException;
import java.net.URI;
import org.junit.jupiter.api.Test;

class WatchlistServiceTest {

  @Test
  void aFailedFetchIsReportedAsAFixedCodeNeverAsExceptionText() {
    URI uri = URI.create("https://reality.idnes.cz/detail/x");
    assertThat(
            WatchlistService.failureCode(
                new FetchFailedException(uri, 503, "gave up after 3 tries", null)))
        .isEqualTo("failed: HTTP 503");
    assertThat(
            WatchlistService.failureCode(
                new FetchFailedException(uri, null, "connection reset", new RuntimeException("x"))))
        .isEqualTo("failed: network");
    assertThat(
            WatchlistService.failureCode(
                new IllegalStateException("jdbc:postgresql://db:5432 password=hunter2")))
        .isEqualTo("failed: internal error")
        .doesNotContain("hunter2");
    assertThat(
            WatchlistService.failureCode(new SourceBlockedException("reality.idnes.cz", 429, uri)))
        .isEqualTo("failed: HTTP 429");
    assertThat(WatchlistService.failureCode(new NullPointerException())).doesNotContain("Null");
  }

  @Test
  void aNoteLosesContactsAndNamesBeforeItIsStored() {
    String note = WatchlistService.cleanNote("  volat 603 123 456, pan@example.invalid  ");
    assertThat(note).contains("[telefon]").contains("[e-mail]");
    assertThat(note).doesNotContain("603").doesNotContain("example.com");
    assertThat(WatchlistService.cleanNote("balkon na jih, 3. patro"))
        .isEqualTo("balkon na jih, 3. patro");
  }

  @Test
  void aBlankNoteIsNullAndATooLongOneIsRefused() {
    assertThat(WatchlistService.cleanNote(null)).isNull();
    assertThat(WatchlistService.cleanNote("   ")).isNull();
    assertThatThrownBy(() -> WatchlistService.cleanNote("x".repeat(2001)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(WatchlistService.cleanNote("x".repeat(2000))).hasSize(2000);
  }

  @Test
  void aRedactedNoteNeverExceedsTheColumn() {
    // a short phone number becomes a longer placeholder; the column holds 2000
    String phones = ("603 123 456 ").repeat(166); // 1992 characters
    assertThat(WatchlistService.cleanNote(phones).length())
        .isLessThanOrEqualTo(WatchlistService.MAX_NOTE);
  }
}
