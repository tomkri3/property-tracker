package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.watchlist.WatchedListing.PricePoint;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceChartTest {

  static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");
  static final Instant T1 = T0.plus(Duration.ofDays(4));
  static final Instant T2 = T0.plus(Duration.ofDays(10));

  static PricePoint pp(Instant at, Long price) {
    return new PricePoint(at, price, price == null);
  }

  @Test
  void aPriceDropIsAStepLineThatRunsOnToTheLastSighting() {
    // x: T0..T2 over 64..624; y: 5.45M..6.05M (10% padding) over 212..12
    PriceChart chart =
        PriceChart.of(
            List.of(
                new PriceChart.Input(
                    "idnes #1", List.of(pp(T0, 6_000_000L), pp(T1, 5_500_000L)), T2)));

    assertThat(chart.series()).hasSize(1);
    PriceChart.Series s = chart.series().getFirst();
    assertThat(s.points()).isEqualTo("64.0,28.7 288.0,28.7 288.0,195.3 624.0,195.3");
    assertThat(s.markers())
        .extracting(PriceChart.Marker::cx, PriceChart.Marker::cy)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("64.0", "28.7"),
            org.assertj.core.groups.Tuple.tuple("288.0", "195.3"));
    assertThat(s.markers().getFirst().title()).isEqualTo("2026-12-01 · 6 000 000 Kč · idnes #1");
    assertThat(s.cssClass()).isEqualTo("s1");
    assertThat(chart.yTicks())
        .extracting(PriceChart.Tick::label)
        .containsExactly("6.00M", "5.75M", "5.50M");
    assertThat(chart.xTicks())
        .extracting(PriceChart.Tick::pos, PriceChart.Tick::label)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("64.0", "2026-12-01"),
            org.assertj.core.groups.Tuple.tuple("624.0", "2026-12-11"));
  }

  @Test
  void listingsShareTheScalesAndKeepTheirOrderForColours() {
    PriceChart chart =
        PriceChart.of(
            List.of(
                new PriceChart.Input("idnes #1", List.of(pp(T0, 6_000_000L)), T2),
                new PriceChart.Input("bazos #2", List.of(pp(null, null), pp(T0, null)), T2),
                new PriceChart.Input("RE/MAX #3", List.of(pp(T1, 5_500_000L)), T2)));

    // the on-request-only listing has no line; the others keep slots 1 and 2
    assertThat(chart.series())
        .extracting(PriceChart.Series::label, PriceChart.Series::cssClass)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("idnes #1", "s1"),
            org.assertj.core.groups.Tuple.tuple("RE/MAX #3", "s2"));
    assertThat(chart.series().get(0).points()).isEqualTo("64.0,28.7 624.0,28.7");
    assertThat(chart.series().get(1).points()).isEqualTo("288.0,195.3 624.0,195.3");
  }

  @Test
  void aNinthListingIsGreyNotANewColour() {
    List<PriceChart.Input> inputs = new ArrayList<>();
    for (int i = 0; i < 9; i++) {
      inputs.add(new PriceChart.Input("l" + i, List.of(pp(T0, 1_000_000L + i)), T2));
    }
    assertThat(PriceChart.of(inputs).series())
        .extracting(PriceChart.Series::cssClass)
        .containsExactly("s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s-other");
  }

  @Test
  void aSingleObservationSitsInTheMiddle() {
    PriceChart chart =
        PriceChart.of(List.of(new PriceChart.Input("idnes #1", List.of(pp(T0, 4_000_000L)), null)));
    assertThat(chart.series().getFirst().points()).isEqualTo("344.0,112.0 344.1,112.0");
    assertThat(chart.yTicks()).extracting(PriceChart.Tick::label).containsExactly("4.00M");
    assertThat(chart.xTicks()).hasSize(1);
  }

  @Test
  void noPriceMeansAnEmptyChart() {
    assertThat(PriceChart.of(List.of()).empty()).isTrue();
    assertThat(PriceChart.of(List.of(new PriceChart.Input("x", List.of(pp(T0, null)), T2))).empty())
        .isTrue();
  }

  @Test
  void sparklineStepsDownAndEndsAtTheLastCheck() {
    PriceChart.Sparkline s =
        PriceChart.sparkline(List.of(pp(T0, 6_000_000L), pp(T1, 5_500_000L)), T2);
    assertThat(s.points()).isEqualTo("3.0,3.0 48.6,3.0 48.6,25.0 117.0,25.0");
    assertThat(s.endX()).isEqualTo("117.0");
    assertThat(s.endY()).isEqualTo("25.0");
    assertThat(s.trend()).isEqualTo("down");
  }

  @Test
  void sparklineOfAFlatOrMissingHistory() {
    assertThat(PriceChart.sparkline(List.of(pp(T0, 5L), pp(T1, 5L)), T2).trend()).isEqualTo("flat");
    assertThat(PriceChart.sparkline(List.of(pp(T0, 5L), pp(T1, 7L)), null).trend()).isEqualTo("up");
    assertThat(PriceChart.sparkline(List.of(pp(T0, null)), T2)).isNull();
    assertThat(PriceChart.sparkline(List.of(), T2)).isNull();
  }
}
