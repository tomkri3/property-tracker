package cz.propertytracker.crawl.http;

import cz.propertytracker.config.TrackerProperties;
import cz.propertytracker.source.SourceAdapter;
import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Which hosts a session may contact. Checked by {@link DefaultPoliteHttpClient} before any I/O
 * (also before the robots.txt fetch) for the request URI and for every redirect hop; a violation
 * throws {@link HostNotAllowedException}.
 *
 * <ol>
 *   <li><b>sreality</b>: a session of source {@code sreality}, or any request to a {@code
 *       sreality.cz} host, is refused unless the owner opted in with {@code
 *       SOURCES_SREALITY_ENABLED=true} or {@code WATCHLIST_SREALITY_ENABLED=true}. With both false
 *       sreality gets zero requests, whatever else is configured (docs/PLAN.md §10.5).
 *   <li>If {@code tracker.http.allowed-hosts} is non-empty (the test profile: {@code [localhost]}),
 *       only those hosts are allowed.
 *   <li>Otherwise the session's source must be enabled and the host must be in its adapter's {@link
 *       SourceAdapter#hosts()}.
 * </ol>
 */
public class HostPolicy {

  /** Adapter code of sreality. */
  public static final String SREALITY = "sreality";

  private final Set<String> allowedHosts;
  private final Map<String, Boolean> enabledSources;
  private final boolean srealityOptIn;
  private final Supplier<? extends Collection<SourceAdapter>> adapters;

  /**
   * @param allowedHosts if non-empty, the only hosts allowed (lower-case)
   * @param enabledSources {@code tracker.sources.<code>.enabled} per code
   * @param srealityOptIn {@code SOURCES_SREALITY_ENABLED || WATCHLIST_SREALITY_ENABLED}
   * @param adapters the registered adapters (their {@code hosts()}); read on every check
   */
  public HostPolicy(
      Collection<String> allowedHosts,
      Map<String, Boolean> enabledSources,
      boolean srealityOptIn,
      Supplier<? extends Collection<SourceAdapter>> adapters) {
    this.allowedHosts =
        allowedHosts == null
            ? Set.of()
            : allowedHosts.stream()
                .filter(h -> h != null && !h.isBlank())
                .map(h -> h.strip().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    this.enabledSources = Map.copyOf(enabledSources);
    this.srealityOptIn = srealityOptIn;
    this.adapters = adapters == null ? List::of : adapters;
  }

  /** The policy of the application configuration. */
  public static HostPolicy from(
      TrackerProperties properties, Supplier<? extends Collection<SourceAdapter>> adapters) {
    Map<String, Boolean> enabled =
        properties.sources().entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().enabled()));
    return new HostPolicy(
        properties.http().allowedHosts(), enabled, srealityOptIn(properties), adapters);
  }

  /**
   * The owner's explicit opt-in for sreality: {@code SOURCES_SREALITY_ENABLED} or {@code
   * WATCHLIST_SREALITY_ENABLED} is true. Both default to false.
   */
  public static boolean srealityOptIn(TrackerProperties properties) {
    TrackerProperties.Source sreality = properties.sources().get(SREALITY);
    boolean crawl = sreality != null && sreality.enabled();
    boolean watchlist = properties.watchlist() != null && properties.watchlist().srealityEnabled();
    return crawl || watchlist;
  }

  /** True for {@code sreality.cz} and its sub-domains. */
  public static boolean isSrealityHost(String host) {
    if (host == null) {
      return false;
    }
    String h = host.toLowerCase(Locale.ROOT);
    return h.equals("sreality.cz") || h.endsWith(".sreality.cz");
  }

  /** True if the owner opted in to sreality (see {@link #srealityOptIn(TrackerProperties)}). */
  public boolean srealityOptIn() {
    return srealityOptIn;
  }

  /**
   * Throws {@link HostNotAllowedException} unless {@code source} may contact {@code uri}'s host.
   * Never does I/O.
   */
  public void check(String source, URI uri) {
    String host =
        uri == null || uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    String scheme =
        uri == null || uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (host.isEmpty() || !(scheme.equals("http") || scheme.equals("https"))) {
      throw new HostNotAllowedException(host, uri);
    }
    boolean sreality = SREALITY.equals(source) || isSrealityHost(host);
    if (sreality && !srealityOptIn) {
      throw new HostNotAllowedException(host, uri);
    }
    if (!allowedHosts.isEmpty()) {
      if (!allowedHosts.contains(host)) {
        throw new HostNotAllowedException(host, uri);
      }
      return;
    }
    if (!sourceMayFetch(source)) {
      throw new HostNotAllowedException(host, uri);
    }
    boolean ownHost =
        adapters.get().stream()
            .filter(a -> a.code().equals(source))
            .flatMap(a -> a.hosts().stream())
            .anyMatch(h -> h.equalsIgnoreCase(host));
    if (!ownHost) {
      throw new HostNotAllowedException(host, uri);
    }
  }

  /**
   * True if requests to {@code host} skip robots.txt. Only sreality, and only with the owner's
   * explicit opt-in: its robots.txt disallows everything, so enabling it at all is the owner's
   * decision to fetch against it (docs/PLAN.md §10.5). Every other host is always robots-checked.
   */
  public boolean skipsRobots(String host) {
    return srealityOptIn && isSrealityHost(host);
  }

  private boolean sourceMayFetch(String source) {
    if (SREALITY.equals(source)) {
      return srealityOptIn;
    }
    return Boolean.TRUE.equals(enabledSources.get(source));
  }
}
