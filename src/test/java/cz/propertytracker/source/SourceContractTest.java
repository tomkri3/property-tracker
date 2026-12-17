package cz.propertytracker.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Invariants of the frozen contract records (docs/CONTRACTS.md). */
class SourceContractTest {

  @Test
  void partitionKeyRoundTrips() {
    Partition p = new Partition(OfferType.SALE, PropertyType.FLAT, "MSK");
    assertThat(p.key()).isEqualTo("SALE/FLAT/MSK");
    assertThat(Partition.parse("SALE/HOUSE/MSK"))
        .isEqualTo(new Partition(OfferType.SALE, PropertyType.HOUSE, "MSK"));
    assertThatThrownBy(() -> new Partition(OfferType.SALE, PropertyType.UNKNOWN, "MSK"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Partition.parse("SALE/FLAT"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void priceInvariant() {
    assertThat(Price.of(4_500_000)).isEqualTo(new Price(4_500_000L, false, null));
    assertThat(Price.onRequest("Dohodou")).isEqualTo(new Price(null, true, "Dohodou"));
    assertThat(Price.onRequest(" ").note()).isNull();
    assertThatThrownBy(() -> new Price(null, false, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Price(1L, true, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Price.of(-1)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void builderDefaultsAndRoundTrip() {
    ListingSummary s =
        ListingSummary.builder("abc", "https://example.invalid/abc", PropertyType.FLAT)
            .disposition("3+kk")
            .usableAreaM2(new BigDecimal("67.5"))
            .price(Price.of(5_000_000))
            .locality(new Locality(" Ostrava ", "Ostrava", "Ostrava-město", "MSK", "70030"))
            .location(new GeoPoint(49.83, 18.29))
            .title("  ")
            .build();
    assertThat(s.state()).isEqualTo(ListingState.ACTIVE);
    assertThat(s.sellerKind()).isNull();
    assertThat(s.title()).isNull();
    assertThat(s.locality().text()).isEqualTo("Ostrava");
    assertThat(s.toBuilder().build()).isEqualTo(s);
  }

  @ParameterizedTest
  @ValueSource(strings = {"1+kk", "2+1", "6+kk", "10+2", "atyp", "garsoniera"})
  void canonicalDispositionsAreAccepted(String disposition) {
    assertThat(summary().disposition(disposition).build().disposition()).isEqualTo(disposition);
  }

  @ParameterizedTest
  @ValueSource(strings = {"2kk", "2+KK", "3 + 1", "0+1", "1,5+1", "Garsoniéra", "2+kk "})
  void nonCanonicalDispositionsAreRejected(String disposition) {
    if (disposition.equals("2+kk ")) {
      // surrounding blanks are stripped, not rejected
      assertThat(summary().disposition(disposition).build().disposition()).isEqualTo("2+kk");
      return;
    }
    assertThatThrownBy(() -> summary().disposition(disposition).build())
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void requiredFieldsAndRanges() {
    assertThatThrownBy(() -> ListingSummary.builder(" ", "u", PropertyType.FLAT).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ListingSummary.builder("a", "u", null).build())
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> summary().usableAreaM2(BigDecimal.ZERO).build())
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoPoint(0, 0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoPoint(91, 18)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Locality(null, null, null, null, "703 00"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void detailPayloadIsCapped() {
    String big = "{\"x\":\"" + "a".repeat(ListingDetail.MAX_PAYLOAD_BYTES) + "\"}";
    assertThatThrownBy(() -> new ListingDetail(summary().build(), 3, 3, 0, null, big, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ListingDetail(summary().build(), 3, 0, 0, null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new ListingDetail(summary().build(), 3, 3, null, " ", " ", null).payloadJson())
        .isNull();
  }

  @Test
  void detailResultIsExhaustive() {
    DetailResult r = new DetailResult.NotFound(410, RemovalEvidence.HTTP_410);
    String kind =
        switch (r) {
          case DetailResult.Active a -> "ACTIVE";
          case DetailResult.Inactive i -> "INACTIVE";
          case DetailResult.NotFound n -> "NOT_FOUND";
          case DetailResult.Sold s -> "SOLD";
          case DetailResult.Error e -> "ERROR";
        };
    assertThat(kind).isEqualTo("NOT_FOUND");
  }

  private static ListingSummary.Builder summary() {
    return ListingSummary.builder("abc", "https://example.invalid/abc", PropertyType.FLAT);
  }
}
