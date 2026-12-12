package cz.propertytracker.source.common;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The okresy (districts) of the Czech Republic with their kraj, read once from the bundled Česká
 * pošta table {@code geo/zv_cobce_psc.csv} (cp1250, {@code ;}-separated, columns {@code
 * …;kodokresu;nazokresu;kodkraj;nazevkraj;…}). Read-only and shared; the postcode lookup itself is
 * the bazos package's {@code geo.PostcodeRegistry}.
 */
public final class OkresTable {

  /** {@code kodkraj} of Moravskoslezský kraj. */
  public static final int MSK_KRAJ_CODE = 132;

  /** Classpath location of the Česká pošta table. */
  public static final String RESOURCE = "geo/zv_cobce_psc.csv";

  private static final Charset CP1250 = Charset.forName("windows-1250");

  /**
   * One okres.
   *
   * @param code {@code kodokresu}, e.g. 3807
   * @param name {@code nazokresu} in Česká pošta spelling, e.g. "Ostrava-město"
   * @param krajCode {@code kodkraj}, e.g. 132
   * @param krajName {@code nazevkraj}, e.g. "Moravskoslezský"
   */
  public record Okres(int code, String name, int krajCode, String krajName) {}

  private static volatile OkresTable instance;

  private final List<Okres> all;

  private OkresTable(List<Okres> all) {
    this.all = List.copyOf(all);
  }

  /** The table loaded from the classpath (cached). */
  public static OkresTable get() {
    OkresTable t = instance;
    if (t == null) {
      synchronized (OkresTable.class) {
        t = instance;
        if (t == null) {
          t = load();
          instance = t;
        }
      }
    }
    return t;
  }

  /** Every okres, ordered by code. */
  public List<Okres> all() {
    return all;
  }

  /** The okresy of one kraj, ordered by code. */
  public List<Okres> inKraj(int krajCode) {
    return all.stream().filter(o -> o.krajCode() == krajCode).toList();
  }

  /** The okres with exactly this Česká pošta name. */
  public Optional<Okres> byName(String name) {
    return all.stream().filter(o -> o.name().equals(name)).findFirst();
  }

  private static OkresTable load() {
    try (InputStream in = OkresTable.class.getClassLoader().getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException(RESOURCE + " is not on the classpath");
      }
      Map<Integer, Okres> byCode = new LinkedHashMap<>();
      BufferedReader reader = new BufferedReader(new InputStreamReader(in, CP1250));
      String header = reader.readLine();
      List<String> columns = header == null ? List.of() : List.of(header.split(";", -1));
      int code = columns.indexOf("kodokresu");
      int name = columns.indexOf("nazokresu");
      int kraj = columns.indexOf("kodkraj");
      int krajName = columns.indexOf("nazevkraj");
      if (code < 0 || name < 0 || kraj < 0 || krajName < 0) {
        throw new IllegalStateException(RESOURCE + ": unexpected header " + header);
      }
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        String[] f = line.split(";", -1);
        if (f.length <= Math.max(Math.max(code, name), Math.max(kraj, krajName))
            || f[code].isBlank()) {
          continue;
        }
        int c = Integer.parseInt(f[code].strip());
        byCode.putIfAbsent(
            c,
            new Okres(c, f[name].strip(), Integer.parseInt(f[kraj].strip()), f[krajName].strip()));
      }
      List<Okres> list = new ArrayList<>(byCode.values());
      list.sort((a, b) -> Integer.compare(a.code(), b.code()));
      return new OkresTable(Collections.unmodifiableList(list));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
