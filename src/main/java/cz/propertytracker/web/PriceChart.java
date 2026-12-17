package cz.propertytracker.web;

import cz.propertytracker.watchlist.WatchedListing.PricePoint;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Geometry of the server-rendered price charts (inline SVG, no JavaScript): the merged price
 * history of a property (one step line per listing, coloured by its order, at most 8 colours and
 * then grey) and the sparklines of the watchlist. A price holds from its observation until the next
 * one, so the lines are steps; a line runs on to the listing's last sighting (or removal). Points
 * without a price (on request) are left out of the lines.
 *
 * <p>Coordinates are SVG user units with one decimal ({@code "64.0,12.0 …"}), ready for {@code
 * points} attributes.
 *
 * @param width viewBox width
 * @param height viewBox height
 * @param series one line per listing with a price
 * @param yTicks horizontal gridlines with their price labels
 * @param xTicks date labels under the plot
 */
public record PriceChart(
    int width, int height, List<Series> series, List<Tick> yTicks, List<Tick> xTicks) {

  public static final int WIDTH = 640;
  public static final int HEIGHT = 240;
  static final int LEFT = 64;
  static final int RIGHT = 16;
  static final int TOP = 12;
  static final int BOTTOM = 28;
  static final int COLOURS = 8;

  public static final int SPARK_WIDTH = 120;
  public static final int SPARK_HEIGHT = 28;
  static final int SPARK_PAD = 3;

  /**
   * One listing's history to draw.
   *
   * @param label legend text, e.g. "idnes #12"
   * @param points its price history, oldest first
   * @param end the line runs on to here (last sighting or removal); null = its last point
   */
  public record Input(String label, List<PricePoint> points, Instant end) {}

  /**
   * One line.
   *
   * @param cssClass {@code s1}–{@code s8}, then {@code s-other}
   * @param points the {@code points} attribute of the step polyline
   * @param markers one per observed price
   */
  public record Series(String label, String cssClass, String points, List<Marker> markers) {}

  /** An observed price; {@code title} is its tooltip. */
  public record Marker(String cx, String cy, String title) {}

  /** A label at {@code pos} (y for price ticks, x for date ticks). */
  public record Tick(String pos, String label) {}

  /**
   * A sparkline.
   *
   * @param points the {@code points} attribute of the step polyline
   * @param endX x of the current price's dot
   * @param endY y of the current price's dot
   * @param trend {@code down}, {@code up} or {@code flat}: last price against the first
   */
  public record Sparkline(String points, String endX, String endY, String trend) {}

  /** True if no listing has a price: nothing to draw. */
  public boolean empty() {
    return series.isEmpty();
  }

  public int plotLeft() {
    return LEFT;
  }

  public int plotRight() {
    return width - RIGHT;
  }

  public int plotBottom() {
    return height - BOTTOM;
  }

  /** The chart of {@code inputs}, in their order (the order decides the colours). */
  public static PriceChart of(List<Input> inputs) {
    List<Input> drawn = inputs.stream().filter(i -> !priced(i.points()).isEmpty()).toList();
    if (drawn.isEmpty()) {
      return new PriceChart(WIDTH, HEIGHT, List.of(), List.of(), List.of());
    }
    Instant t0 = null;
    Instant t1 = null;
    long lo = Long.MAX_VALUE;
    long hi = Long.MIN_VALUE;
    for (Input in : drawn) {
      for (PricePoint p : priced(in.points())) {
        t0 = t0 == null || p.observedAt().isBefore(t0) ? p.observedAt() : t0;
        t1 = t1 == null || p.observedAt().isAfter(t1) ? p.observedAt() : t1;
        lo = Math.min(lo, p.priceCzk());
        hi = Math.max(hi, p.priceCzk());
      }
      if (in.end() != null && in.end().isAfter(t1)) {
        t1 = in.end();
      }
    }
    Scale x = Scale.time(t0, t1, LEFT, WIDTH - RIGHT);
    Scale y = Scale.price(lo, hi, HEIGHT - BOTTOM, TOP);

    List<Series> series = new ArrayList<>();
    for (int i = 0; i < drawn.size(); i++) {
      Input in = drawn.get(i);
      List<PricePoint> pts = priced(in.points());
      List<Marker> markers =
          pts.stream()
              .map(p ->
                  new Marker(
                      num(x.at(p.observedAt())),
                      num(y.at(p.priceCzk())),
                      Format.dateText(p.observedAt())
                          + " · "
                          + Format.czkText(p.priceCzk())
                          + " · "
                          + in.label()))
              .toList();
      series.add(
          new Series(
              in.label(),
              i < COLOURS ? "s" + (i + 1) : "s-other",
              steps(pts, in.end(), x, y),
              markers));
    }

    List<Tick> yTicks = new ArrayList<>();
    if (lo == hi) {
      yTicks.add(new Tick(num(y.at(lo)), Format.millions(lo)));
    } else {
      for (long v : new long[] {hi, lo + (hi - lo) / 2, lo}) {
        yTicks.add(new Tick(num(y.at(v)), Format.millions(v)));
      }
    }
    List<Tick> xTicks = new ArrayList<>();
    xTicks.add(new Tick(num(LEFT), Format.dateText(t0)));
    if (!Format.dateText(t0).equals(Format.dateText(t1))) {
      xTicks.add(new Tick(num(WIDTH - RIGHT), Format.dateText(t1)));
    }
    return new PriceChart(WIDTH, HEIGHT, List.copyOf(series), yTicks, xTicks);
  }

  /** The sparkline of one history, or null without any price. */
  public static Sparkline sparkline(List<PricePoint> history, Instant end) {
    List<PricePoint> pts = priced(history);
    if (pts.isEmpty()) {
      return null;
    }
    long lo = pts.stream().mapToLong(PricePoint::priceCzk).min().orElseThrow();
    long hi = pts.stream().mapToLong(PricePoint::priceCzk).max().orElseThrow();
    Instant t0 = pts.getFirst().observedAt();
    Instant t1 = pts.getLast().observedAt();
    if (end != null && end.isAfter(t1)) {
      t1 = end;
    }
    Scale x = Scale.time(t0, t1, SPARK_PAD, SPARK_WIDTH - SPARK_PAD);
    Scale y = Scale.span(lo, hi, SPARK_HEIGHT - SPARK_PAD, SPARK_PAD);
    long first = pts.getFirst().priceCzk();
    long last = pts.getLast().priceCzk();
    return new Sparkline(
        steps(pts, end, x, y),
        num(x.at(t1)),
        num(y.at(last)),
        last < first ? "down" : last > first ? "up" : "flat");
  }

  // ---------------------------------------------------------------------------------------------

  /** The points with a price, oldest first. */
  static List<PricePoint> priced(List<PricePoint> points) {
    return points == null
        ? List.of()
        : points.stream()
            .filter(p -> p.priceCzk() != null && p.observedAt() != null)
            .sorted((a, b) -> a.observedAt().compareTo(b.observedAt()))
            .toList();
  }

  /**
   * The step polyline: each price runs horizontally to the next observation, then the line moves
   * vertically to the new price; the last price runs on to {@code end}.
   */
  static String steps(List<PricePoint> pts, Instant end, Scale x, Scale y) {
    List<double[]> v = new ArrayList<>();
    for (int i = 0; i < pts.size(); i++) {
      double xi = x.at(pts.get(i).observedAt());
      double yi = y.at(pts.get(i).priceCzk());
      if (i > 0) {
        add(v, xi, y.at(pts.get(i - 1).priceCzk()));
      }
      add(v, xi, yi);
    }
    Instant last = pts.getLast().observedAt();
    if (end != null && end.isAfter(last)) {
      add(v, x.at(end), y.at(pts.getLast().priceCzk()));
    }
    if (v.size() == 1) {
      // a single observation with nothing after it: a short dash so the line is visible
      add(v, v.getFirst()[0] + 0.1, v.getFirst()[1]);
    }
    StringBuilder b = new StringBuilder();
    for (double[] p : v) {
      if (!b.isEmpty()) {
        b.append(' ');
      }
      b.append(num(p[0])).append(',').append(num(p[1]));
    }
    return b.toString();
  }

  private static void add(List<double[]> v, double px, double py) {
    if (!v.isEmpty()) {
      double[] prev = v.getLast();
      if (num(prev[0]).equals(num(px)) && num(prev[1]).equals(num(py))) {
        return;
      }
    }
    v.add(new double[] {px, py});
  }

  static String num(double d) {
    return String.format(Locale.ROOT, "%.1f", d);
  }

  /** A linear map from a domain to [from, to] (to may be smaller: y grows downwards). */
  record Scale(double d0, double d1, double from, double to) {

    static Scale time(Instant t0, Instant t1, double from, double to) {
      double a = t0.toEpochMilli();
      double b = t1.toEpochMilli();
      if (b <= a) {
        // one instant: put it in the middle of a two-day domain
        a -= Duration.ofDays(1).toMillis();
        b += Duration.ofDays(1).toMillis();
      }
      return new Scale(a, b, from, to);
    }

    /** Prices padded by 10% of the range (5% of the price when flat), never below 0. */
    static Scale price(long lo, long hi, double from, double to) {
      double pad = hi == lo ? Math.max(hi * 0.05, 1) : (hi - lo) * 0.1;
      return new Scale(Math.max(0, lo - pad), hi + pad, from, to);
    }

    /** Prices without padding (a flat history sits in the middle). */
    static Scale span(long lo, long hi, double from, double to) {
      return hi == lo ? new Scale(lo - 1, hi + 1, from, to) : new Scale(lo, hi, from, to);
    }

    double at(Instant t) {
      return at((double) t.toEpochMilli());
    }

    double at(double value) {
      return from + (value - d0) / (d1 - d0) * (to - from);
    }
  }
}
