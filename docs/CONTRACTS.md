# Property tracker: contracts (phase 1 and phase 2)

This file is the shared contract between the phase-1 work packages. Everything here was frozen at
the end of wave 0 (package 0A). **Agents never edit a frozen file**; they file a contract change
request instead (section 7). The design rationale is in [`PLAN.md`](PLAN.md).

Since the phase-1 integration (tag `p1-integrated`) the freeze for parallel work is over: contracts
may change, and every change is recorded in the changelog (section 9) together with the sections
and tests it affects.

**Phase 2** (tag `p2-integrated`) added property matching and
relists (P2-A: §3.1, §4.2, §5, §5.2–§5.4, §5.6), the MCP server and the selective re-fetch (P2-D:
§3.1, §4, §4.3) and the web UI with Spring Security (P2-C: §4, §4.1–§4.3, §5). Ownership in §6,
the changes in §9. The view `v_property` (§5.6) is the frozen interface between them.

Contents:
1. [Contract types](#1-contract-types) (`cz.propertytracker.source`, `cz.propertytracker.crawl.http`)
2. [PoliteHttpClient behaviour](#2-politehttpclient-behaviour)
3. [Lifecycle rules](#3-lifecycle-rules)
4. [Configuration](#4-configuration) (every key, property and default; per-source yml)
5. [Database schema and frozen view columns](#5-database-schema-and-frozen-view-columns)
6. [Ownership](#6-ownership)
7. [Contract change requests (CCR)](#7-contract-change-requests-ccr)
8. [Test support](#8-test-support)
9. [Changelog](#9-changelog)

---

## 1. Contract types

All contract types are plain Java (records, enums, interfaces, unchecked exceptions). They depend
on the JDK and on each other only: **no Jackson, Spring or JDBC types** (Boot 4 ships Jackson 3,
`tools.jackson`). `ContractArchTest` enforces this. Records validate their invariants in the
canonical constructor and throw `IllegalArgumentException` (or `NullPointerException` for a missing
required value); an adapter counts such a failure as a parse error.

There are **no implementations** in wave 0. Package 0B implements `ListingSink`, `CrawlContext`,
`PoliteHttpClient` and `HttpSession`; the source packages implement `SourceAdapter`.

### 1.1 `cz.propertytracker.source`

```java
public enum OfferType { SALE }
public enum PropertyType { FLAT, HOUSE, LAND, UNKNOWN }  // LAND: building plots (V13), see "Land" below
public enum CrawlMode { FULL, NEWEST, RECONCILE }
public enum ListingState { ACTIVE, RESERVED, SOLD }
public enum SellerKind { AGENCY, PRIVATE, UNKNOWN }
public enum UpsertOutcome { NEW, CHANGED, UNCHANGED, DUPLICATE_IN_RUN }

public record Partition(OfferType offer, PropertyType type, String region) {
  public String key();                          // "SALE/FLAT/MSK"
  public static Partition parse(String key);    // inverse of key()
}

public record Price(Long czk, boolean onRequest, String note) {
  public static Price of(long czk);
  public static Price onRequest(String note);
}

public record GeoPoint(double lat, double lon) {}

public record Locality(String text, String city, String district, String region, String postcode) {}

public record ListingSummary(
    String externalId, String url, PropertyType type, String subtype, String title,
    String disposition, BigDecimal usableAreaM2, BigDecimal landAreaM2, Locality locality,
    GeoPoint location, Price price, ListingState state, String agencyName, String agencyRef,
    SellerKind sellerKind, String sellerGroupHash, Instant sourceCreatedAt, Instant expiresAt) {
  public static final Pattern DISPOSITION_PATTERN;  // [1-9][0-9]?\+(kk|[1-9][0-9]?)|atyp|garsoniera
  public static Builder builder(String externalId, String url, PropertyType type);
  public Builder toBuilder();
  public static final class Builder {
    // one fluent setter per optional component: subtype(..), title(..), disposition(..),
    // usableAreaM2(..), landAreaM2(..), locality(..), location(..), price(..), state(..),
    // agencyName(..), agencyRef(..), sellerKind(..), sellerGroupHash(..), sourceCreatedAt(..),
    // expiresAt(..)
    public ListingSummary build();
  }
}

public record ListingDetail(
    ListingSummary fields, Integer floorNp, Integer floorsTotal, Integer undergroundFloors,
    String descriptionText, String payloadJson, String canonicalUrl,
    BuildingFeatures features) {                       // FEAT; null = none read
  public static final int MAX_PAYLOAD_BYTES = 65536;
  public ListingDetail(ListingSummary fields, Integer floorNp, Integer floorsTotal,
      Integer undergroundFloors, String descriptionText, String payloadJson,
      String canonicalUrl);                           // features = null
  public ListingDetail withFeatures(BuildingFeatures features);
}

public record BuildingFeatures(                       // FEAT
    Set<Heating> heating, String heatingRaw, Evidence heatingEvidence,
    Answer insulation, Evidence insulationEvidence,
    Answer reconstructed, Integer reconstructionYear, Evidence reconstructionEvidence,
    Condition buildingCondition, String buildingConditionRaw, String energyClass,
    Evidence energyClassEvidence) {                   // 12th component: FIX-B
  public enum Heating { GAS, ELECTRIC, HEAT_PUMP, SOLID_FUEL, DISTRICT, SOLAR, CENTRAL, OTHER } // CENTRAL: FIX-C
  public enum Answer { YES, NO, UNKNOWN }
  public enum Evidence { FIELD, TEXT; public String stored(); }   // "field", "text"
  public enum Condition { NEW_BUILD, VERY_GOOD, GOOD, AFTER_RECONSTRUCTION,
      BEFORE_RECONSTRUCTION, NEEDS_WORK, UNDER_CONSTRUCTION, DEMOLITION, OTHER }
  public static final Pattern ENERGY_CLASS;         // [A-G]
  public static final int MAX_RAW_LENGTH = 200;
  public static BuildingFeatures none();
  public static Builder builder();                  // heating(..), insulation(..),
  public Builder toBuilder();                       // reconstructed(..), condition(..),
  public boolean isEmpty();                         // energyClass(value) = FIELD,
                                                    // energyClass(value, evidence), build()
}

public sealed interface DetailResult {
  record Active(ListingDetail detail) implements DetailResult {}
  record Inactive(LocalDate since, String evidence) implements DetailResult {}
  record NotFound(int httpStatus, String evidence) implements DetailResult {}
  record Sold(ListingDetail detail, String evidence) implements DetailResult {}
  record Error(String message, Integer httpStatus) implements DetailResult {}
}

public record CrawlResult(Integer siteTotal, int pagesFetched, int itemsScanned,
    boolean reachedEnd, int parseErrors, String incompleteReason) {}

@FunctionalInterface
public interface ListingSink { UpsertOutcome accept(ListingSummary s); }

public record ListingRef(long listingId, String externalId, String url, PropertyType type) {}

public record UrlMatch(String externalId, String canonicalUrl, PropertyType typeHint) {}

public interface CrawlContext {
  HttpSession http();
  String pseudonymize(String rawId);
  Instant runStartedAt();
  OptionalInt previousSiteTotal(Partition p);
  int maxPages();
}

public interface SourceAdapter {
  String code();
  Set<String> hosts();
  List<Partition> partitions();
  Set<CrawlMode> modes();
  CrawlResult crawl(Partition p, CrawlMode m, CrawlContext ctx, ListingSink sink);
  DetailResult fetchDetail(ListingRef ref, CrawlContext ctx);
  Optional<UrlMatch> recognize(URI url);
  default BuildingFeatures buildingFeatures(String payloadJson, String title,
      String descriptionText) { return null; }      // FEAT; no I/O
}

public final class RemovalEvidence {
  public static final String IDNES_INACTIVE_PAGE = "idnes_inactive_page";
  public static final String HTTP_404 = "http_404";
  public static final String HTTP_410 = "http_410";
  public static final String BAZOS_REDIRECT_GONE = "bazos_redirect_gone";
  public static final String REMAX_SOLD_BADGE = "remax_sold_badge";
  public static final String EXPIRED = "expired";
  public static final String ABSENT_2_RUNS = "absent_2_runs";
  public static final String BEZREALITKY_INACTIVE = "bezrealitky_inactive"; // 200 with active=false / archived
}
```

**Semantics**

| Type | Rules |
|---|---|
| `Partition` | `offer`, `type` non-null, `type != UNKNOWN`; `region` an upper-case code (`MSK`). `key()` is stored in `listing.partition_key` and `crawl_run.partition`. |
| `Price` | `onRequest == (czk == null)`; `czk >= 0`; a blank `note` becomes null. Text prices ("Dohodou", "V textu", "Cena na vyžádání", "Nabídněte") are `Price.onRequest(text)`. **A null `Price` in a summary means "not observed"** and never touches the stored price. Only a price for the whole property is a price: sreality `price_unit_cb` other than 1 ("za m²", "za měsíc") gives `Price.onRequest("<shown text>")` (FIX-B). `PriceParser.amount` takes the first amount of a text; a "mil." amount wins only when it comes first (FIX-B). |
| `GeoPoint` | WGS84, lat in [-90, 90], lon in [-180, 180]; `(0, 0)` is rejected, pass a null point instead. Stored as `ST_MakePoint(lon, lat)::geography`. |
| `Locality` | All parts optional; blanks become null and values are stripped. `district` = okres in Česká pošta spelling; `region` = `MSK` for Moravskoslezský kraj; `postcode` = 5 digits, no space. `text` is the shown address, never a person. |
| `ListingSummary` | `externalId`, `url`, `type` required. **Every null optional component means "unknown / not observed" and never overwrites a stored value.** `state` defaults to ACTIVE. `disposition` must match `DISPOSITION_PATTERN` (`2+kk`, `3+1`, `atyp`, `garsoniera`; lower-case `kk`; no spaces; half rooms such as "1,5+1" are not canonical: pass `atyp` or null). Areas `> 0`. Blank strings become null. `agencyName` only if it looks like a company (s.r.o., a.s., "reality", RE/MAX, …), never a person. `agencyRef`: trimmed, upper case, leading `IDNES-` or `ID ` removed, leading zeros kept. `sellerGroupHash` is `ctx.pseudonymize(raw)`, never the raw ID. `sourceCreatedAt` / `expiresAt` as the source states them. |
| `ListingDetail` | `features` (FEAT) = the building features the page shows, or null (none read; never overwrites). `fields` = the summary fields read on the detail page (same `externalId` as the ref). `floorNp` counts NP (ground floor = 1; idnes "2. patro (3. NP)" gives 3); a range gives its upper floor ("4.-5. NP" gives 5), a floor below ground gives null, and the lifecycle ignores a negative value (FIX-B). `floorsTotal > 0` = above-ground floors; `undergroundFloors >= 0`. `descriptionText` plain text; personal data is redacted centrally by 0B before storage. `payloadJson` = a JSON **object** of selected, sanitised source fields (no personal data), at most 64 KiB UTF-8, or null. `canonicalUrl` if the page names one (slug redirects): the sink updates `listing.url`. |
| `BuildingFeatures` | FEAT. Every component optional; **null = not observed** and never overwrites. `Answer.UNKNOWN` = the page was read but says nothing: it fills a stored null, never a YES or NO. `heating`: categories, multi-label, never empty (empty becomes null); `CENTRAL` (FIX-C, V5) is central heating whose fuel is not known and never stands next to a fuel or source; `heatingEvidence` exactly with `heating`; `heatingRaw` only with `heating`: the source's value(s), or for text evidence the matched phrases as written. `insulationEvidence` / `reconstructionEvidence` exactly when the answer is YES or NO. `reconstructionYear` only with `reconstructed` YES, in 1800–2100. `buildingConditionRaw` only with `buildingCondition`. `energyClass` one letter A–G (upper-cased); `energyClassEvidence` exactly with `energyClass` (FIX-B; the extractor gives TEXT for a class read from the title or description). Raw values are cut at 200 characters and are never personal data (the lifecycle redacts them anyway). Adapters build it with `source.common.BuildingFeatureExtractor` (§3.1, rule 12): field values first, the title and description fill only what the fields leave open. |
| `DetailResult` | `Active`: live. `Inactive`: the source says inactive; `since` = the source's date (Europe/Prague) or null. `NotFound`: gone; `httpStatus` = the proving status (404, 410, 301 for bazos). `Sold`: sold; `detail` may be null. `Error`: undetermined, no state change. `evidence` is a `RemovalEvidence` constant. A 404 is `NotFound` only when the site's own error page proves it (idnes "Chyba 404" / "Stránka bohužel neexistuje", FIX-B; RE/MAX `.error-page__title` with "Stránka nebyla nalezena" / "Kód chyby: 404", FIX-D), else `Error`. A page that turns out not to be a sale is `SaleOffer.notASale(evidence)`: an `Error` whose message starts with `not a sale listing` (FIX-B). |
| `CrawlResult` | `siteTotal`: the total the site shows for what was scanned (bazos: the whole-country category total), null if none. `pagesFetched`: list pages parsed. `itemsScanned`: **distinct** cards scanned on list pages, in scope or not, without in-run repeats (a "Tip regionu"/TOP card repeating a regular one counts once); a card whose ID is readable but whose body fails to parse is scanned and a parse error, and is not sent to the sink (RE/MAX, FIX-B). A bazos card whose location gives neither a PSČ nor an okres is a parse error, not "outside MSK"; more than 1% of them makes the crawl incomplete (`unreadable-locations: N of M cards`, FIX-B). `reachedEnd`: paging stopped at the real end (no "next", 0 cards, offset past the total), not at a cap, an error or `maxPages`. `parseErrors`: cards or pages skipped. `incompleteReason`: why the adapter knows the crawl is incomplete (`"max-pages"`, `"fetch-failed: <uri>"`, …), else null. |
| `ListingSink` | Implemented by 0B. Returns `DUPLICATE_IN_RUN` if the externalId was already accepted in this run (and does nothing else). |
| `ListingRef` | A stored listing: `listing.id`, `external_id`, `url`, `property_type` (may be UNKNOWN for watchlist-only rows). |
| `UrlMatch` | `canonicalUrl` is what gets stored and fetched; `typeHint` UNKNOWN if the URL does not tell. |
| `CrawlContext` | `http()`: the run's session, the only way to fetch. `pseudonymize(raw)`: lower-case hex HMAC-SHA256 keyed with `TRACKER_HASH_SALT`. `runStartedAt()`: reference time for "seen in this run". `previousSiteTotal(p)`: `site_total` of the latest COMPLETE run of this source and partition. `maxPages()`: page limit per partition, `Integer.MAX_VALUE` when unlimited; stopping because of it means `reachedEnd = false`, `incompleteReason = "max-pages"`. |
| `SourceAdapter` | A Spring bean in `cz.propertytracker.source.<code>`, **always registered** (also when disabled). `code()`: lower-case, stored as `listing.source` (`idnes`, `bezrealitky`, `remax`, `bazos`, `sreality`). `hosts()`: lower-case host names it fetches. `modes()` contains FULL. `crawl` streams every in-scope summary to the sink. `fetchDetail` never returns null. `recognize` is pure parsing, no I/O, and **refuses a URL whose leading offer segment names a rental** (idnes `/detail/pronajem/…`, bezrealitky `<id>-nabidka-pronajem-…` / `podnajem`; `SaleOffer.isRentalOffer`, `slugNamesRentalOffer`; FIX-D: a rental word elsewhere in a slug or a locality never counts, and bazos and RE/MAX slugs, which are the seller's free text, never decide); otherwise `fetchDetail` answers `SaleOffer.notASale` for a rental page (FIX-B: sales only). `buildingFeatures` (FEAT) re-derives the features from a stored detail (its own payload after redaction, the listing title, the stored description) without I/O and gives what `fetchDetail` gave for the same page; the default null means "read the text alone". Adapters never touch the database (ArchUnit, 0B), do no network I/O of their own (FIX-A, `CrawlArchitectureTest.adaptersDoNoNetworkIo`: `..source..` must not call `Jsoup.connect`, `Jsoup.parse(URL, int)`, `URL#openConnection/openStream/getContent`, nor use `java.net.http`, `URLConnection`, `Socket`, `org.jsoup.Connection`, Apache HttpClient, Spring HTTP clients or okhttp; only `crawl.http` fetches) and **never catch `SourceBlockedException`**. |
| *bazos URL* | (P2-FIX-C) a bazos listing URL is always stored as `https://reality.bazos.cz/inzerat/<id>/x.php` (the slug is the seller's title and may hold a name; bazos serves the ad under any slug, a 404 that renders the ad is live). `recognize()` still accepts any slug. |
| `RemovalEvidence` | The only values of `listing.removal_evidence`. `EXPIRED` = removed at or after `expires_at` (bazos 60-day expiry), not a probable sale. `ABSENT_2_RUNS` = set by the lifecycle, never by adapters. |

**Exceptions inside adapters.** Adapters may let any `crawl.http` exception propagate. The runner
maps them: `SourceBlockedException` → run FAILED, the source stops for this cycle, reported;
`RequestBudgetExceededException` → run PARTIAL, stop; `FetchFailedException` → crawl PARTIAL,
detail `Error`; `RobotsDisallowedException` / `HostNotAllowedException` → crawl FAILED, detail
`Error`. An adapter may catch `FetchFailedException` only to convert it: in `crawl` it must then
return a non-null `incompleteReason`; in `fetchDetail` it returns `Error`.

### 1.2 `cz.propertytracker.crawl.http`

```java
public interface PoliteHttpClient {
  HttpSession openSession(String source, int requestCap);
}

public interface HttpSession {
  HttpResponse get(URI u);                    // = get(u, FetchOptions.DEFAULT)
  HttpResponse get(URI u, FetchOptions o);
  int requestsMade();
}

public record FetchOptions(boolean followRedirects, Map<String, String> headers) {
  public static final FetchOptions DEFAULT;        // follow redirects, no extra headers
  public static final FetchOptions NO_REDIRECTS;   // return 3xx as is
  public FetchOptions withHeader(String name, String value);
}

public record HttpResponse(int status, URI requestUri, URI finalUri, List<URI> redirects,
    Map<String, List<String>> headers, byte[] body) {
  public String text();                       // body decoded with the Content-Type charset, else UTF-8
  public Optional<String> header(String n);   // first value, case-insensitive
}

// unchecked (extend RuntimeException)
public class SourceBlockedException       { SourceBlockedException(String host, int status, URI uri);
                                            SourceBlockedException(String host, int status, URI uri, Instant blockedUntil); // FIX-A
                                            host(); status(); uri(); blockedUntil(); }   // blockedUntil may be null
public class RobotsDisallowedException    { RobotsDisallowedException(URI uri); uri(); }
public class HostNotAllowedException      { HostNotAllowedException(String host, URI uri); host(); uri(); }
public class RequestBudgetExceededException { RequestBudgetExceededException(String source, int requestCap); source(); requestCap(); }
public class FetchFailedException         { FetchFailedException(URI uri, Integer lastStatus, String message, Throwable cause); uri(); lastStatus(); }
```

**Semantics.** `FetchOptions.headers` are extra request headers (copied, immutable);
`User-Agent` and `Accept-Encoding` belong to the client. `HttpResponse`: `finalUri` defaults to
`requestUri`; `redirects` lists the followed `Location` targets in order (last = `finalUri`);
`headers` is an unmodifiable case-insensitive map; `body` is the decompressed body, never null
(do not mutate it).

---

## 2. PoliteHttpClient behaviour

Implemented by 0B. These rules are part of the contract; adapters rely on them.

| Topic | Rule |
|---|---|
| Sessions | `openSession(source, cap)` per run and source; used by one thread at a time. `requestsMade()` counts every request sent: each try, retry and redirect hop. robots.txt fetches are paced but not counted. |
| Request cap | Before every request: if `requestsMade() == cap` → `RequestBudgetExceededException` (no I/O). Caps per source: `tracker.sources.<code>.request-cap`. |
| Host policy | Checked before any I/O, for the request URI and every redirect hop. If `tracker.http.allowed-hosts` is non-empty, only those hosts are allowed (the test profile allows `localhost` only). Otherwise the host must be in `hosts()` of the session's adapter, and that source must be enabled. Exception: the sreality hosts are allowed when `SOURCES_SREALITY_ENABLED` **or** `WATCHLIST_SREALITY_ENABLED` is true; with both false, sreality gets **zero** requests. Violation → `HostNotAllowedException`. |
| Pacing | Per host name (lower case; scheme and port ignored, so an http → https hop shares the gap; FIX-A), across **all** sessions: at most one request in flight, and the next request starts at least `min-delay` + U(0, `jitter`) after the previous response ended (defaults 2 s + 0–1 s). A larger robots.txt `Crawl-delay` replaces `min-delay` (the largest of the host's cached origins, `RobotsGuard.crawlDelayOfHost`; robots.txt itself is cached per origin). |
| robots.txt | Fetched from `<scheme>://<host>[:port]/robots.txt` on first use, cached `robots-cache-ttl` (24 h), parsed with crawler-commons `SimpleRobotRulesParser` for the agent name = first token of the User-Agent before `/` (`property-tracker`). 2xx → rules; 4xx → allow all; 5xx or IO error → disallow all (0B may cache this negative result for a shorter time). Checked for every request and every redirect hop → `RobotsDisallowedException`. Only sreality, when explicitly enabled, skips robots (its robots.txt disallows everything; enabling it is the owner's decision). |
| Redirects | `followRedirects = true`: the client follows 3xx itself (relative `Location` resolved against the current URI), up to `max-redirects` (5) hops; each hop is host-checked, robots-checked, paced and counted. More hops → `FetchFailedException`. A 3xx without `Location` is returned. `NO_REDIRECTS` returns the 3xx with its `Location` header. |
| Status handling | Returned: 2xx, 3xx (see above), **404, 410**. Thrown at once: **403, 429** → `SourceBlockedException` (no retry). **Cooldown** (FIX-A): after a 403 or 429 (also on robots.txt) the host is left alone until `Retry-After` (seconds or an HTTP date, clamped to 1 min–7 days), else for 6 h (`DEFAULT_BLOCK_COOLDOWN`); every request to it from any session (crawl runs, watchlist refresher, admin calls, the next cron run) throws `SourceBlockedException` with the original status and `blockedUntil` **before any I/O**, not counted against the cap; checked again inside the host's pacing slot right before the I/O, and a 403/429 starts the cooldown before the slot is released, so a session already queued for the host sends nothing more (FIX-D). A `Retry-After` of 13 or more digits is the 7-day maximum (FIX-D). Kept in memory: a restart forgets it. Logged at WARN when it starts and per refused request, at INFO when it ends; `DefaultPoliteHttpClient.blockedUntil(host)`. Retried: IO errors, timeouts and 5xx. Any other 4xx → `FetchFailedException` without retry. |
| Retries | `max-attempts` (3) = total tries including the first. The wait before try *k+1* is `retry-backoff[k-1]` (5 s, 15 s, 45 s; the last value repeats), so the default 3 tries wait 5 s and 15 s. Each try is paced and counted. Exhausted → `FetchFailedException` with the last status (or null). |
| HTTP | GET only. `Accept-Encoding: gzip` (body decompressed), keep-alive, connect timeout `connect-timeout` (10 s), read timeout `read-timeout` (30 s), `User-Agent` = `tracker.http.user-agent`. **No cookie store**: cookies are neither kept nor sent. |
| Logging | One structured line per request at INFO, key=value: `http source= host= method=GET uri= status= ms= bytes= attempt=k/N hop=h`. Never log bodies, tokens or the salt. |

### 2.1 Implementation notes (0B)

`DefaultPoliteHttpClient` (with `HostPolicy`, `RobotsGuard`, `HostPacer`) implements the table above.
Details the table leaves open:

- **robots.txt fetch**: one try, not retried; redirects followed (each hop paced and host-checked).
  403 or 429 on robots.txt → `SourceBlockedException`, like any request. 5xx, IO error, a redirect
  to a host outside the policy, or a chain longer than `max-redirects` → disallow all, cached for
  10 minutes (`RobotsGuard.FAILURE_TTL`).
- **Request order per try**: host policy → cooldown → cap → robots (first try of a hop) → paced
  send. So a capped session never fetches robots.txt. The backoff wait is outside the host slot.
  Inside the slot (FIX-D): cooldown again, then the request is counted and sent; a 403/429 records
  the cooldown before the slot is released.
- **Headers**: extra `User-Agent`, `Accept-Encoding` and `Cookie` headers in `FetchOptions` are
  dropped. The returned headers are the final response's, `Content-Encoding` included (the body is
  already decoded). Bodies over 32 MiB fail as an IO error.
- **Log line**: `http source= run= host= method=GET uri= status= ms= bytes= attempt=k/N hop=h`
  (`robots=true` for robots.txt). `run` is the MDC key `run` (`DefaultPoliteHttpClient.MDC_RUN`),
  which the runner sets to the `crawl_run.id`; `bytes` is the decoded length. Failed tries log at
  WARN with `status=- error="..."`.
- **sreality**: a session of source `sreality`, or any request to a `*.sreality.cz` host, is refused
  before I/O unless `SOURCES_SREALITY_ENABLED` or `WATCHLIST_SREALITY_ENABLED` is true, **also in
  the test profile**. The sreality package's WireMock tests must set
  `tracker.sources.sreality.enabled=true`.
- **Listeners**: `DefaultPoliteHttpClient.addListener(Consumer<RequestEvent>)` sees every request
  (tests, live harness).

---

## 3. Lifecycle rules

Adapters never persist anything (ArchUnit enforces it, 0B). The lifecycle service (0B) applies:

1. **Adapter output and deduplication.** The sink deduplicates per run (`DUPLICATE_IN_RUN`) and
   returns NEW, CHANGED or UNCHANGED. Null means unknown and never overwrites a stored value; a null
   `Price` means "not observed". A new `listing_price` row is written only when
   `(price_czk, price_on_request)` differs from the listing's current pair (and on the first
   observed price). A crawl that sees a listing sets `partition_key` to the run's partition.
   `ListingState` maps to: ACTIVE → status ACTIVE (or unchanged if REMOVED/MISSING, see rule 8),
   RESERVED → `reserved = true`, SOLD → status SOLD_CONFIRMED with `removal_evidence =
   remax_sold_badge`; a SOLD card on a **new** listing also sets `sold_before_tracking = true`
   (V4, FIX-B). Seller kind (FIX-B): UNKNOWN never replaces a known kind; a detail's known kind
   replaces any; a list card's known kind only fills null or UNKNOWN.
2. **Canonical forms.** Disposition `N+kk`, `N+M`, `atyp`, `garsoniera`; district = Česká pošta
   okres name; region `MSK`; points `ST_MakePoint(lon, lat)`; "dates" are Europe/Prague dates
   (`(ts at time zone 'Europe/Prague')::date`); a source date becomes the instant of its local
   midnight.
3. **Personal data.** Adapters never emit personal names, phones or e-mails. `agencyName` only if it
   looks like a company. Free text (`descriptionText`) is redacted centrally before storage.
   `payloadJson` holds selected fields only. Seller IDs only as `pseudonymize(...)`. Since FIX-A
   `PiiRedactor` also redacts personal names (`[jméno]`), stores URLs through `redactUrl` (a path
   segment with a phone or e-mail becomes `x`), redacts only contacts in `locality_text` (street
   names stay) and cuts text at 20,000 characters; `POST /api/admin/redact-stored` re-applies it
   to stored rows (§3.1).
4. **Completeness.** A run is COMPLETE when there were no failed fetches (no exception escaped and
   `incompleteReason` is null), `reachedEnd` is true, `siteTotal` is not null, and
   `|itemsScanned - siteTotal| <= max(ceil(tolerancePct / 100 * siteTotal), 1)` (`tolerancePct` =
   `tracker.sources.<code>.tolerance-pct`, else `CRAWL_COMPLETENESS_TOLERANCE_PCT` = 2.0; INT), and
   at most 1% of the scanned cards failed to parse (`parseErrors * 100 <= itemsScanned`, every
   source; `parse-errors: N of M cards (max 1.0%)`, FIX-D).
   Otherwise PARTIAL (or FAILED for blocked / robots / host-policy errors, and for
   `store-failed`, FIX-A). **Collapse guard** (FIX-B): a FULL or RECONCILE run found COMPLETE is
   still PARTIAL when it stored no listing while the partition has ACTIVE listings
   (`collapse-empty: …`), or when its `seen` fell by more than `collapse-max-drop-pct` (30) and
   by at least 5 compared with the last COMPLETE run of the same source, partition and kind
   (`collapse-drop: …`); either is accepted once the 2 runs right before were refused by the guard
   at the same level (their `seen` and this run's within 10% of the largest, or one listing apart;
   FIX-D: before, an empty partition was never accepted, and 100 → 60 → 60 → 3 was accepted at 3).
5. **Marking missing.** Only a COMPLETE **FULL** run of partition P marks ACTIVE listings of that
   source with `partition_key = P` and `last_seen_at < run.started_at` as MISSING
   (`missing_since = now`), and increments `missing_complete_runs` of every listing it did not see
   (ACTIVE or MISSING). Seeing a listing resets `missing_complete_runs` to 0.
6. **Detail queue order** per source and run: MISSING first (oldest `missing_since`), then the
   never detail-fetched listings that match the interest profile (same type, price at most that
   type's `max_price_czk` or on request; houses before flats, newest first; FEAT), then the other
   never detail-fetched listings (NEW and backfill) round-robin across partitions, newest first
   within a partition (§3.1; changed by FIX-0), then once each the renewed listings (§3.1; INT), up
   to `CRAWL_DETAIL_CAP_PER_RUN` (all tiers together) and the session's request cap.
7. **Detail results.** `last_detail_status` = ACTIVE / INACTIVE / NOT_FOUND / SOLD / ERROR /
   NOT_SALE, and `detail_fetched_at = now` for every result except Error (a `SaleOffer.notASale`
   Error is recorded: NOT_SALE with `detail_fetched_at`, FIX-D).
   - `Active` → status ACTIVE (from MISSING: `missing_since` null), fields merged by rule 1,
     `listing_detail` upserted, building features merged (rule 12), top floor recomputed (rule 11).
     `Sold` with a detail merges it the same way.
   - `Inactive` or `NotFound` → REMOVED; `removed_at` = the source date, else `missing_since`, else
     now, but never before the last sighting `last_seen_at` (FIX-B: `first_seen_at`; FIX-D: the
     later of the source date and `last_seen_at`); `removal_evidence` = the result's evidence, or
     `expired` if `expires_at <= removed_at`. When this is the first observation of a watched URL
     (no crawl, no applied detail; a failed fetch observed nothing) it also gets
     `sold_before_tracking = true` (FIX-D: gone before tracking, like sold before tracking).
   - `Sold`, or a SOLD card in a list → SOLD_CONFIRMED with `removed_at` set the same way. When
     this is the listing's first observation (a new listing's SOLD card, or a `Sold` / sold
     `Active` detail of a watched URL no crawl or detail has seen; an earlier Error does not count,
     FIX-D) it also gets `sold_before_tracking = true`; `removed_at` is then the first sighting
     (FIX-B, V4).
   - A negative `floorNp` is ignored (not observed; FIX-B).
   - `Error` → no change. A listing still MISSING with `missing_complete_runs >= 2` becomes
     REMOVED with `absent_2_runs` (`removed_at = missing_since`).
   - A page that is no sale (`SaleOffer.notASale`, e.g. a rental filed under sales) → like `Error`,
     but recorded: `last_detail_status = NOT_SALE` and `detail_fetched_at = now`, so the detail
     queue does not take it again (rule 6) and `v_interest_listings` leaves it out (FIX-D, V6).
8. **Seen again.** MISSING → ACTIVE (`missing_since` null). REMOVED or SOLD_CONFIRMED seen with
   state ACTIVE/RESERVED → ACTIVE, `relist_count++`, `removed_at` and `removal_evidence` cleared,
   `sold_before_tracking = false` (FIX-B).
9. **RECONCILE** (RE/MAX `?reserved=1` lists, which hide reserved items): after a COMPLETE
   RECONCILE run, ACTIVE listings of the partition that it did not see **but that were seen since
   the latest COMPLETE FULL run of the partition** (`last_seen_at >=` its `started_at`) get
   `reserved = true`; without such a FULL run nothing becomes reserved (FIX-B). Those it saw get
   `reserved = false`. It never marks anything MISSING.
10. **Watchlist-only listings** (`partition_key` null) are never marked MISSING; the watchlist
    refresher keeps them current through `fetchDetail`.
11. **Top floor** (flats only; null for houses) is computed when a detail is applied: both
    `floor_np` and `floors_total` known → `YES` if equal else `NO`, evidence `fields`; else a
    description phrase ("v posledním patře/podlaží", "nejvyšší patro", "podkrovní byt", "střešní
    byt", "penthouse") → `YES`, evidence `text`; else `UNKNOWN`, evidence null.
12. **Building features** (FEAT, V3) are stored when a detail is applied (never by a crawl):
    null never overwrites; `UNKNOWN` fills only a null; **field evidence beats text evidence** (a
    text value never replaces a field value, a field value replaces a text value; with the same
    evidence the newer value wins). The reconstruction year goes with YES: a YES without a year
    keeps the stored year, a text year fills a field YES without one, NO or UNKNOWN clears it.
    `heating` is replaced as a whole set. Raw values are redacted like free text. The energy class
    follows the evidence rules too (`energy_class_evidence`, V4, FIX-B): a text class never
    replaces a field class. **FIX-C:** the extractor reads the title and description as they are
    stored, i.e. through `PiiRedactor.redact` (which changes nothing the second time), so a detail
    read when it is fetched and the same detail reprocessed from the stored text give the same
    features; the redactor in turn never takes a capitalised feature or listing word for a name.

13. **Listing events** (phase 3, V12). Whenever the lifecycle changes a listing's stored `reserved`,
    its status to REMOVED or SOLD_CONFIRMED, or `relist_count` (rule 8), it writes a
    `listing_event` row at the service clock's `now` (kinds RESERVED, UNRESERVED, REMOVED,
    SOLD_CONFIRMED, RELISTED; §5.7). `ListingRepository.update` compares the stored row with the new
    one, and `reconcileReserved` writes its rows in the same statement, so every path is covered. A
    listing's first sighting (new, or a SOLD / RESERVED card on a new listing) writes none. MISSING
    is not an event. Price changes stay in `listing_price`.

### 3.1 Implementation notes (0B)

`ListingLifecycleService` (+ `RunSink`, `ListingRepository`) implements the rules. Where the rules
leave room, it does this:

- **Rule 1, `reserved`**: a RESERVED card sets `reserved = true`. An ACTIVE card sets it to false
  only for sources whose adapter has no RECONCILE mode (their cards show reservations). For
  sources with RECONCILE (RE/MAX) only RECONCILE runs and detail pages change it. A detail `Active`
  sets `reserved = (fields.state == RESERVED)`.
- **Rule 1, other details**: `UNKNOWN` type or seller kind never overwrites a known one; a list
  card's seller kind only fills a stored null or UNKNOWN, and a detail applies its own kind before
  the summary merge (`ListingLifecycleService.sellerKind`, FIX-B). The price
  note is replaced when the price pair changes; otherwise only a non-null note overwrites it. The
  crawl takes `url` from every summary; a detail changes it only through `canonicalUrl`; both are
  stored as `PiiRedactor.redactUrl(url, externalId)` (FIX-A). Areas are
  stored with 2 decimals and instants with microsecond precision, so a re-crawl of the same values
  is UNCHANGED. CHANGED means any stored value changed, ignoring the bookkeeping columns
  (`partition_key`, `last_seen_at`, `missing_complete_runs`, detail fetch time and status).
- **Sink errors**: a summary that cannot be stored (a DB error) is logged and counted. The sink
  returns UNCHANGED, and the run becomes PARTIAL (`sink-errors: N`), so it never marks MISSING.
  **After 5 store failures in a row** (`RunSink.MAX_CONSECUTIVE_STORE_FAILURES`;
  `DataAccessException`, `TransactionException`, `IllegalStateException`) the sink throws
  `RunSink.StoreFailedException`, also for every later summary, without touching the DB (FIX-A).
  The partition ends FAILED with `incomplete_reason = 'store-failed: database unavailable'` and
  `error_message = 'store-failed: 5 consecutive database errors, last: <Exception>'`, even if the
  adapter swallowed the exception; the collapse guard is not asked.
- **Rule 6** (FIX-0, FEAT): MISSING listings first (oldest `missing_since`). Then (FEAT) the never
  detail-fetched ACTIVE listings of the interest set: an `interest_profile` row exists for their
  type and `max_price_czk is null or price_on_request or price_czk <= max_price_czk` (a price never
  observed does not match; districts, areas, dispositions and the floor are not asked). Houses
  before flats, then newest first (`source_created_at` desc nulls last, `first_seen_at` desc). So a
  capped backfill fills the user's interest set first. Then the other NEW (never detail-fetched,
  first seen in this source run) and backfill (never detail-fetched, older) listings as one tier,
  round-robin across partitions: the newest listing of each partition, then the second newest
  of each, and so on (FLAT, HOUSE, FLAT, …; the partitions of a round in `partition_key` order).
  Newest within a partition = `source_created_at` desc, nulls last, then `first_seen_at` desc. The
  detail cap counts all of them. So a capped run fetches every partition alike, whatever order the
  adapter crawls its partitions in. Listings already fetched are not re-fetched by the queue. Only
  crawl-covered listings (`partition_key` set) are queued; watchlist-only ones belong to the
  refresher.
- **Rule 6, renewals** (INT, bazos CCR-1): after those, an ACTIVE listing whose `expires_at <= now`
  but `last_seen_at > expires_at` (a crawl still saw it: bazos renewed it under the same ID) and
  whose `detail_fetched_at <= expires_at` is queued again, oldest `expires_at` first. Its detail
  refreshes `expires_at` (bazos `X-Robots-Tag: unavailable_after`); the fetch after the expiry
  makes it a one-off until the next expiry. Same detail cap. Never a listing whose
  `last_detail_status` is NOT_SALE (FIX-D); a MISSING one is still verified (tier 0) until rule 7
  removes it with `absent_2_runs`.
- **Rule 7**:
  - `Active` also resets `missing_complete_runs`, and revives REMOVED/SOLD_CONFIRMED as in rule 8.
    An `Active` whose `fields.externalId` differs from the ref is applied as `Error`.
  - `Inactive`/`NotFound` never downgrade SOLD_CONFIRMED. On an already REMOVED listing they keep
    its date and evidence, unless the evidence was `absent_2_runs` (a source date and evidence then
    replace it).
  - `absent_2_runs` also becomes `expired` when `expires_at <= removed_at`.
  - `Sold` keeps an earlier `removed_at` of a REMOVED listing.
- **Rule 11**: `TopFloorClassifier` (fields rule; IW appends the description rule with
  `withRule`, or provides a `TopFloorClassifier` bean). `floorNp > floorsTotal` gives
  `UNKNOWN`/`inconsistent`, and since V2 (CCR-4) it is stored that way
  (`TopFloor.storedEvidence()`); other UNKNOWN results have null evidence.
- **Rule 12** (FEAT): `FeatureMerge`. `BuildingFeatureExtractor` (`source.common`) is shared by the
  adapters: table-driven, Czech, case- and diacritics-insensitive, conservative (a phrase after a
  negation, a plan or a possibility in the same clause does not count; "plyn" and "elektřina"
  count only next to "vytápění" / "topení" or a kotel). For insulation and reconstruction any
  positive evidence wins (a partial reconstruction is YES), else any negative, else UNKNOWN.
  Condition values AFTER_RECONSTRUCTION / BEFORE_RECONSTRUCTION also give `reconstructed` YES / NO
  with evidence `field`. Per source: idnes "Topení", "Stav budovy" (else "Stav bytu"),
  "Rekonstrukce", "PENB"; bezrealitky `heating`, `condition`, `reconstruction`, `penb`,
  `lowEnergy` (= insulation YES, field); RE/MAX "Topení" / "Vytápění", "Stav objektu", "Rok
  rekonstrukce", "Energetická náročnost budovy"; bazos text only; sreality `heating_set`,
  `heating_source_set`, `heating_element_set` (only when it names a source), `building_condition`,
  `reconstruction_year`, `energy_class`, `low_energy`. Insulation is text-only except the low-energy
  flags.
- **Reprocessing stored details** (FEAT): `POST /api/admin/reprocess-details?source=<code>|all`
  (token like every `/api/**` path) answers 200 with
  `{source, listings, changed, featuresChanged, topFloorChanged, errors, sources: [per source]}`,
  400 for an unknown source. For every listing of the source(s) with a `listing_detail` row
  (any status), `DetailReprocessor` reads the features again through the adapter's
  `buildingFeatures(payload, title, description)` (else the text alone) and recomputes the top floor
  (rule 11) from the stored floors and description, each listing in its own transaction. **No HTTP
  request and no `crawl_run` row.** It applies rule 12, except that the reading of the same stored
  text is authoritative for values that came from text: a stored text value is replaced by the new
  reading even when that finds nothing, so an improved extractor can drop a false match; field
  values follow rule 12. Running it twice changes nothing the second time. **FIX-B: text values
  are recomputed from scratch** (`FeatureMerge.apply(…, recompute = true)`): before the reading is
  merged, every stored value with text evidence (heating, insulation, reconstruction, energy class)
  is dropped, and so is the reconstruction year (also of a field YES, where it may have come from
  the text); field values the reading does not give stay. It also recomputes the top floor from
  the floors V4 repaired. It writes only `listing` (features, top floor) and never the detail's
  text.
- **Watchlist** (IW): `POST /api/watchlist` stores `PiiRedactor.redactUrl(canonicalUrl,
  externalId)` (FIX-A). **Sales only** (FIX-B): a URL of a supported site whose offer segment names
  a rental (FIX-D: `SaleOffer.pathNamesRentalOffer`, never a word inside a free-text slug), or
  whose fetched page is `SaleOffer.notASale`, answers **422 `not_a_sale_listing`** and stores
  nothing (a bare listing the add created is deleted, else the watch ends;
  `WatchlistFetcher.Report.notASale`). Other unrecognised URLs stay 422 `unrecognized_url`.
- **Redacting stored rows** (FIX-A): `POST /api/admin/redact-stored` (`AdminPrivacyController`,
  `privacy.StoredDataRedactor`) re-applies the current `PiiRedactor` to `listing.title`, `url`
  (`redactUrl` with the external ID), `locality_text` (contacts only), `watchlist.note` (P2-FIX-C), `heating_raw`,
  `building_condition_raw`, `listing_detail.description_text` and every string of
  `listing_detail.payload`. 200 with `{listings, titles, urls, localities, rawValues, details,
  descriptions, payloads, skipped, errors}`, 409 while a pass runs, 401 without the token. Pages by
  id, writes only changed rows with compare-and-set on the values read (`skipped` = changed
  concurrently, left for the next pass); no HTTP request, no `crawl_run` row; a second call
  changes nothing.
- **Redaction and reprocessing together** (FIX merge): after a redactor or extractor update, run
  `redact-stored` first (it also rewrites a bazos `listing.url` to the `x.php` form and answers with `notes`), then `reprocess-details?source=all`, so the reading uses the redacted
  description and payload. Reprocessing writes raw values through `PiiRedactor.redact` (the same
  redactor), so a later `redact-stored` finds nothing to change, and redaction does not change what
  the reading derives; the other order ends in the same state. Running them at the same time is
  safe: reprocessing locks the listing row, and `redact-stored` skips a row that changed under it.
  Test: `RedactAndReprocessIT`.
- **Runner** (`CrawlRunner`): one `HttpSession` per source run (partitions + detail queue).
  `crawl_run.errors` = escaped fetch failures + unstorable summaries. DETAIL runs: `seen` = results
  applied, `items_scanned` = details attempted, `changed` = listings whose values changed. The run
  is COMPLETE without Error results, PARTIAL with Error results or when the cap stops it, FAILED
  when blocked. The detail queue is skipped after a block or when the cap is used up. Partitions
  after a block are FAILED `skipped: source blocked …`; after the cap they are PARTIAL. Runs left
  RUNNING by a previous process are marked FAILED on startup. `CRAWL_ON_STARTUP` runs each enabled
  source in the mode of its first schedule entry.
  - Partitions: rule 4 (`decide`), then the `CollapseGuard` (FIX-B; only COMPLETE FULL and
    RECONCILE runs, threshold §4.2); a sink that aborted gives FAILED `store-failed` instead (FIX-A).
  - **Database outage** (FIX-A): after a `store-failed` partition, the later partitions are FAILED
    `skipped: the database failed earlier in this run` and the detail queue is skipped. The DETAIL
    run stops the same way after 5 failures in a row to apply a detail (FAILED `store-failed`).
    Fewer than 5 in a row stay PARTIAL `sink-errors: N`.
  - **No run stays RUNNING** (FIX-A): the partition and detail runs finish their row in a
    `finally` block as FAILED `aborted: <throwable>` when anything escapes, an `Error` included;
    `execute` catches `Error` too and rethrows it (the run's future completes exceptionally).
    `safeFinish` uses `CrawlRunRepository.finishIfRunning`, which never overwrites a final status.
  - **Property matching after a crawl** (P2-A): after the detail queue, `execute` calls
    `PropertyMatchingService.afterChange("crawl:<code>", tracker.property.match-after-crawl)`
    (a full rebuild when no run is RUNNING, §5.6). It reads and writes the database only; a failure is logged and never
    changes the run's outcome (the listings stay dirty for the next run).
  - **`whileHolding(sources, work)`** (P2-D): runs `work` holding the per-source run lock of every
    named source (all or none, sorted); a crawl of such a source is BUSY meanwhile, and the call
    throws `CrawlRejectedException` BUSY if one already runs.
- **Watchlist add and matching** (P2-A): `WatchlistService.add` ends with
  `afterChange("watchlist", tracker.property.match-after-watchlist-add)`, after the immediate fetch. Fetches caused by adds are budgeted per day (`watchlist_fetch_budget`, V8; §4.1); notes are redacted on every write path (`WatchlistService.cleanNote`).
- **Property matching runs** (P2-A, changed by P2-FIX-M, `cz.propertytracker.property`): matching is **always a full rebuild**: `matchChanged(trigger)` is the same as `rebuild()`, so the grouping is a function of the listings alone, never of the history. `afterChange(trigger, enabled)` rebuilds only when no `crawl_run` row is RUNNING (crawl, detail and watchlist runs have one): the last run to finish rebuilds, the others log "deferred". Callers: `CrawlRunner`, `DetailRefetcher`, `WatchlistService` and `WatchlistRefresher` (after a refresh that fetched; trigger `watchlist-refresh`). A rebuild sets `lock_timeout` after taking the lock and, on a lock timeout, deadlock or serialisation failure, rolls back and retries (§4.2). Each run is one transaction holding
  `pg_advisory_xact_lock(0x50524F50)`, writes only changed rows and deletes properties left without
  listings. `afterChange` never throws. Admin:
  **`POST /api/admin/match-properties?full=true|false`** (`AdminPropertyController`) answers 200
  with `mode` (always `FULL`), `trigger, listings, dirty` (= all listings), assigned, properties, multiListingProperties,
  listingsInMultiListingProperties, listingsMoved, matchesChanged, propertiesCreated,
  propertiesDeleted, relisted, relistsChanged, ambiguous, rules{…}, millis`; no HTTP request, no
  `crawl_run` row. A full rebuild is deterministic: a second one changes 0.
- **Re-fetch errors** (P2-FIX-C): `DetailRefetcher` never fails the whole call for one source: an exception outside the per-listing guard finishes that source's run FAILED `aborted` and gives every unanswered id `ERROR` `failed: source`; result messages are fixed codes (`APPLY_FAILED: db`, `failed: network`, `HTTP <code>`, `robots-disallowed`, `host-not-allowed`, `failed: error`), never exception text.
- **Scheduler BUSY retry** (P2-FIX-C): `CrawlScheduler` retries a crawl rejected as BUSY every 15 minutes, at most 4 times, then gives up for the day; a run that started is never repeated.
- **Selective re-fetch** (P2-D, `crawl.DetailRefetcher`, `api/admin/RefetchController`):
  **`POST /api/admin/refetch-details`** `{"listingIds": [..], "reason": ".."}` (1–50 ids,
  duplicates once; `reason` 1–200 characters, logged). Per source one `HttpSession` of the real
  `PoliteHttpClient` (the source's `request-cap`; robots.txt, pacing, host policy and cooldown as
  for crawls), the adapter's `fetchDetail`, then `ListingLifecycleService.applyDetail` (rules 7, 11,
  12, redaction). All sources are locked with `CrawlRunner.whileHolding` for the whole call (409
  `busy` while a crawl of one runs, nothing fetched). Answer 200 `{reason, requested, requests,
  runs: [{source, runId, status, attempted, applied, changed, errors, requests, incompleteReason}],
  results: [{listingId, source, outcome, result, message, statusBefore, statusAfter,
  lastDetailStatus, changed, descriptionChanged}]}` in request order; `outcome` is `FETCHED`,
  `NOT_SALE`, `ERROR` (failed fetch, robots or host refusal; no state change), `BLOCKED` (403/429 or
  cooldown; the source stops), `NOT_FETCHED` (after a block or the cap), `REFUSED` (disabled source
  or no adapter: zero requests), `UNKNOWN_LISTING` or `APPLY_FAILED`. 400 for no ids, > 50, a null
  id, a missing reason or a bad body. Each source gets one `crawl_run` of kind DETAIL with `mode`
  and `partition` null (`seen` = applied, `items_scanned` = attempted, `requests` without
  robots.txt), COMPLETE, PARTIAL (`detail-errors: N`, `request-cap: N`) or FAILED
  (`source-blocked: HTTP N`). When a listing was applied, the call ends with
  `afterChange("refetch", true)` (P2-INT). **`GET /api/admin/refetch-candidates?reason=redaction-damage`**
  → `{reason, count, listingIds}` (ascending, no text, no request): stored descriptions with
  `[jméno]` followed by a lower-case word on the same line, where the placeholder starts a sentence or line (P2-FIX-C: the text before it ends in `. ! ? : - –`, the previous line does not end in a broker title or contact verb; "si" is a stop word, "je" hides nothing before "možné/možno/nutné/třeba"),
  or `[telefon]` after "INS", "sp. zn.", "č. j." or before "/" and 2–4 digits; 400 for another
  reason.

---

## 4. Configuration

`application.yml` maps every environment variable explicitly as `${ENV:default}`; nothing relies
on relaxed binding. Java code reads settings through `cz.propertytracker.config.TrackerProperties`
(a `@ConfigurationProperties("tracker")` record; `properties.source("idnes")` for one source).
`python -I tools/check_env_keys.py [--env .env]` checks that every `${VAR}` of
`docker-compose.yml` and `application.yml` is documented in `.env.example` and passed to the
scraper container. `python -I tools/check_env_secrets.py [--env .env]` (FIX-A; stdlib) checks the
eleven secrets (`POSTGRES_PASSWORD`, `TRACKER_APP_PASSWORD`, `TRACKER_RO_PASSWORD`,
`METABASE_DB_PASSWORD`, `TRACKER_BACKUP_PASSWORD`, `MB_ADMIN_PASSWORD`, `MB_ENCRYPTION_SECRET_KEY`,
`TRACKER_API_TOKEN`, `TRACKER_HASH_SALT`, `WEB_PASSWORD` since P2-C; `TRACKER_MCP_TOKEN` since P2-FIX-W, the eleventh): missing, blank, placeholder, < 16 characters, `$`,
reused. It never prints a value and fails on `.env.example` by design. Server checklist:
[`DEPLOY.md`](DEPLOY.md).

In compose, the scraper receives each variable only if `.env` sets it (value-less `environment:`
keys); otherwise the `application.yml` default applies. An **empty** value counts as set: it means
"no limit" for the `INTEREST_*` keys, and is invalid for numbers, durations and booleans.

### 4.1 Environment keys

| Key | Property / consumer | Default |
|---|---|---|
| `COMPOSE_PROJECT_NAME` | compose: project name (`name: ${COMPOSE_PROJECT_NAME:-property-tracker}`); optional, commented in `.env.example`; every checkout that is not the live stack sets its own (FIX-A) | `property-tracker` |
| `BIND_ADDRESS` | compose: host interface of the app and Metabase ports | `127.0.0.1` |
| `DB_BIND_ADDRESS` | compose: host interface of the Postgres port, separate on purpose (keep it local; FIX-A) | `127.0.0.1` |
| `DB_HOST_PORT` | compose: db port on the host; also in the host default of `DB_URL` | `25432` |
| `APP_HOST_PORT` | compose: scraper port on the host | `28080` |
| `METABASE_HOST_PORT` | compose: Metabase port on the host | `23000` |
| `POSTGRES_DB` | compose (db, scraper `DB_URL`, backup, provision); host default of `DB_URL` | required in compose; app `tracker` |
| `POSTGRES_USER` | compose db only: the superuser for init and admin work (not the app, Metabase or the backup since FIX-A) | required in compose |
| `POSTGRES_PASSWORD` | compose db only (superuser password) | required in compose |
| `TRACKER_APP_PASSWORD` | `spring.datasource.password` (user `tracker_app`, fixed in `application.yml`); compose db (role init, `migrate-roles.sh`), scraper; startup fails if blank, `change-me` or < 16 characters (`DatabasePasswordCheck`; FIX-A) | required |
| `METABASE_DB_PASSWORD` | compose: db (role `metabase_app`), metabase `MB_DB_PASS` (`MB_DB_USER: metabase_app`; FIX-A) | required |
| `TRACKER_BACKUP_PASSWORD` | compose: db (role `tracker_backup`), backup `PGPASSWORD` (`PGUSER: tracker_backup`; FIX-A) | required |
| `DB_URL` | `spring.datasource.url` | `jdbc:postgresql://127.0.0.1:${DB_HOST_PORT}/${POSTGRES_DB}`; compose sets `jdbc:postgresql://db:5432/${POSTGRES_DB}` |
| `SERVER_PORT` | `server.port` | `28080`; compose sets `8080` inside |
| `TRACKER_API_TOKEN` | `tracker.api.token` | required: startup fails if blank, `change-me` or < 16 characters (FIX-A) |
| `TRACKER_MCP_TOKEN` | `tracker.mcp.token` (P2-FIX-W): the token of `/mcp` and `/mcp/**` only; `/api/**` never takes it, `/mcp` never takes the API token; compose requires it (`:?`); startup fails (`McpTokenCheck`) if blank, `change-me`, shorter than `tracker.secrets.min-length` or equal to `TRACKER_API_TOKEN` | required |
| `WATCHLIST_MAX_FETCHES_PER_DAY` | `tracker.watchlist.max-fetches-per-day` (P2-FIX-W): live fetches caused by watchlist adds per `tracker.crawl.zone` day (table `watchlist_fetch_budget`, V8); past it an add is stored without a fetch (`stored_not_refreshed: daily budget`) | `30` |
| `WATCHLIST_MAX_ACTIVE` | `tracker.watchlist.max-active` (P2-FIX-W): most actively watched listings; at the cap `POST /api/watchlist` answers 409 `watchlist_full`, the web UI and MCP refuse (`watchlist_full`) | `200` |
| `WEB_BASE_URL` | `metabase/provision.py` only (P2-MB; passed to the `metabase-provision` container by compose): the web UI's address as the browser reaches it; the Metabase property links are `<WEB_BASE_URL>/property/<id>`; `http(s)://` without spaces, quotes or braces; optional | `http://127.0.0.1:28080` |
| `TRACKER_HASH_SALT` | `tracker.hash-salt` | required: startup fails if blank, `change-me` or < 16 characters (FIX-A) |
| `WEB_USERNAME` | `tracker.web.username`: the one web UI user (P2-C); compose requires it (`:?`); startup fails if blank or `change-me` (`WebPasswordCheck`) | required |
| `WEB_PASSWORD` | `tracker.web.password` (P2-C; BCrypt in memory); compose requires it; a secret: startup fails if blank, `change-me` or shorter than `tracker.secrets.min-length`; in `check_env_secrets.py` | required (generated) |
| `TRACKER_RO_PASSWORD` | compose: db init (role `tracker_ro`), metabase-provision; also reset by `db/migrate-roles.sh` (FIX-A) | required (generated) |
| `CRAWL_USER_AGENT` | `tracker.http.user-agent` | `property-tracker/0.1 (private, non-commercial)` |
| `CRAWL_MIN_DELAY_MS` | `tracker.http.min-delay` (Duration, plain number = ms) | `2000` |
| `CRAWL_JITTER_MS` | `tracker.http.jitter` (Duration, plain number = ms) | `1000` |
| `CRAWL_MAX_ATTEMPTS` | `tracker.http.max-attempts` | `3` |
| `CRAWL_READ_TIMEOUT` | `tracker.http.read-timeout` | `30s` |
| `CRAWL_ON_STARTUP` | `tracker.crawl.on-startup` | `false` |
| `CRAWL_SCHEDULE_ENABLED` | `tracker.crawl.schedule-enabled` | `true` (the live `.env` too since 2026-12-11; a dev `.env` sets `false`) |
| `CRAWL_ZONE` | `tracker.crawl.zone` (ZoneId) | `Europe/Prague` |
| `CRAWL_CRON` | `tracker.crawl.cron`: the daily FULL crawl of every source | `0 30 4 * * *` (04:30; was `0 15 0/4 * * *`) |
| `CRAWL_DAILY_CRON` | `tracker.crawl.daily-cron`: RE/MAX RECONCILE; keep every cron out of 02:00–02:59 (Europe/Prague DST, `ScheduleDstTest`) | `0 45 5 * * *` (05:45; was `0 30 3 * * *`, before FIX-A `0 30 2 * * *`) |
| `CRAWL_DETAIL_CAP_PER_RUN` | `tracker.crawl.detail-cap-per-run` | `300` |
| `CRAWL_COMPLETENESS_TOLERANCE_PCT` | `tracker.crawl.completeness-tolerance-pct` | `2.0` |
| `SOURCES_IDNES_ENABLED` | `tracker.sources.idnes.enabled` | `true` |
| `SOURCES_BEZREALITKY_ENABLED` | `tracker.sources.bezrealitky.enabled` | `true` |
| `SOURCES_REMAX_ENABLED` | `tracker.sources.remax.enabled` | `true` |
| `SOURCES_BAZOS_ENABLED` | `tracker.sources.bazos.enabled` | `true` |
| `SOURCES_SREALITY_ENABLED` | `tracker.sources.sreality.enabled` | `false` |
| `SOURCES_IDNES_REQUEST_CAP` | `tracker.sources.idnes.request-cap` (FEAT; optional, commented in `.env.example`) | `600` |
| `SOURCES_BEZREALITKY_REQUEST_CAP` | `tracker.sources.bezrealitky.request-cap` | `50` |
| `SOURCES_REMAX_REQUEST_CAP` | `tracker.sources.remax.request-cap` | `100` |
| `SOURCES_BAZOS_REQUEST_CAP` | `tracker.sources.bazos.request-cap` | `1200` (was `600` before the plots) |
| `SOURCES_SREALITY_REQUEST_CAP` | `tracker.sources.sreality.request-cap` | `20` |
| `WATCHLIST_SREALITY_ENABLED` | `tracker.watchlist.sreality-enabled` | `false` |
| `CRAWL_CRON`, `CRAWL_DAILY_CRON`, `WATCHLIST_REFRESH_CRON`, every `schedule[]` cron (P2-FIX-C, `ScheduleGuard`) | startup fails (`IllegalStateException` naming the setting) when a cron is invalid or fires twice within 23 h; empty crons are skipped | n/a |
| `WATCHLIST_REFRESH_CRON` | `tracker.watchlist.refresh-cron` | `0 30 6 * * *` (06:30; was `0 45 0/4 * * *`) |
| `INTEREST_FLAT_MAX_PRICE_CZK` | `tracker.interest.flat.max-price-czk` (Long; empty = none) | empty = no limit |
| `INTEREST_HOUSE_MAX_PRICE_CZK` | `tracker.interest.house.max-price-czk` | empty = no limit |
| `INTEREST_FLAT_MIN_AREA_M2` | `tracker.interest.flat.min-area-m2` (BigDecimal) | empty = none |
| `INTEREST_FLAT_DISPOSITIONS` | `tracker.interest.flat.dispositions` (comma list, trimmed) | empty = any |
| `INTEREST_FLAT_TOP_FLOOR_ONLY` | `tracker.interest.flat.top-floor-only` | `false` |
| `INTEREST_FLAT_INCLUDE_UNKNOWN_FLOOR` | `tracker.interest.flat.include-unknown-floor` | `true` |
| `INTEREST_HOUSE_MIN_LAND_M2` | `tracker.interest.house.min-land-m2` (BigDecimal) | empty = none |
| `INTEREST_LAND_MIN_PRICE_CZK` | `tracker.interest.land.min-price-czk` (Long; plots only) | empty = no minimum; must be positive and at most `INTEREST_LAND_MAX_PRICE_CZK` (startup fails otherwise) |
| `INTEREST_DISTRICTS` | `tracker.interest.districts` (comma list of okresy) | empty = all of MSK |
| `INBOX_REQUIRE_PRICE` | `tracker.inbox.require-price` (New inbox, interest scope: unknown or on-request price excluded) | `true` |
| `INBOX_FLAT_MIN_ROOMS` | `tracker.inbox.flat-min-rooms` (Integer; flats need a known disposition with leading number >= N) | empty = off |
| `INBOX_CITIES` | `tracker.inbox.cities` (comma list of towns as in `listing.city`; city null: whole word in a listing's locality text) | empty = any town |
| `BARGAIN_BELOW_MEDIAN_PCT`, `BARGAIN_MIN_COMPARABLES`, `BARGAIN_PRICE_DROP_PCT`, `BARGAIN_HOUSE_MIN_PRICE_CZK` | `tracker.bargain.below-median-pct` (15), `min-comparables` (5), `price-drop-pct` (5), `house-min-price-czk` (1000000) | bargain thresholds (§5.7); written to `bargain_profile` on startup; a house (cottage too) priced below the last one is no bargain |
| `MB_ADMIN_EMAIL` | compose: metabase-provision | `admin@example.com` |
| `MB_ADMIN_PASSWORD` | compose: metabase-provision | required (generated) |
| `MB_ENCRYPTION_SECRET_KEY` | compose: metabase (`MB_ENCRYPTION_SECRET_KEY`, ≥ 16 chars, never change) | required (generated) |
| `BACKUP_KEEP_DAYS` | compose: backup; a database's dumps older than this are deleted right after a successful dump of that database (FIX-D; before: only after a round that dumped both) | `14` |
| `BACKUP_TIME` | compose: backup (HH:MM, Europe/Prague; default `07:30` since the daily schedule, was `03:00`). Since FIX-A also a catch-up dump at start when no complete round ran since the last `BACKUP_TIME`, and a retry every `BACKUP_RETRY_SECONDS` (3600, `backup.sh` only) of the database whose dump failed (FIX-D: that one alone); healthcheck `backup.sh --check` (a dump < `BACKUP_MAX_AGE_HOURS` = 26 h per database). DST-safe (FIX-D): a time the spring change skips runs an hour later that day, a daily round runs only when due, every wait is at least `BACKUP_MIN_SLEEP_SECONDS` (60, `backup.sh` only); `backup.sh --next` prints the next run | `03:00` |

### 4.2 Settings that live only in yml

| Property | Default | Notes |
|---|---|---|
| `tracker.http.retry-backoff` | `5s,15s,45s` | waits between tries; the last repeats |
| `tracker.http.connect-timeout` | `10s` | |
| `tracker.http.max-redirects` | `5` | hops per request |
| `tracker.http.robots-cache-ttl` | `24h` | |
| `tracker.http.allowed-hosts` | `[]` | non-empty = the only hosts allowed (test profile: `[localhost]`) |
| `tracker.sources.<code>.base-url` | idnes `https://reality.idnes.cz`, bezrealitky `https://www.bezrealitky.cz`, remax `https://www.remax-czech.cz`, bazos `https://reality.bazos.cz`, sreality `https://www.sreality.cz` | adapters build every URL from it, so tests can point it at WireMock |
| `tracker.sources.<code>.request-cap` | idnes 600, bezrealitky 50, remax 100, bazos 1200, sreality 20 | per crawl session (list pages + details); from FEAT also `SOURCES_<CODE>_REQUEST_CAP` (§4.1) |
| `tracker.sources.<code>.tolerance-pct` | null (= global) | completeness tolerance override |
| `tracker.sources.<code>.max-pages` | null (= unlimited) | becomes `CrawlContext.maxPages()` |
| `tracker.sources.<code>.schedule` | list of `{cron, mode}` | idnes, bezrealitky, bazos, sreality: FULL at `cron`; remax: FULL at `cron` + RECONCILE at `daily-cron` (bazos had NEWEST at `cron` + FULL at `daily-cron` until 2026-12-11) |
| `tracker.sources.<code>.collapse-max-drop-pct` | null (= `tracker.crawl.collapse-max-drop-pct`) | collapse guard threshold for one source (rule 4; FIX-B) |
| `tracker.crawl.collapse-max-drop-pct` | null (= 30, `CollapseGuard.DEFAULT_MAX_DROP_PCT`) | largest drop of `seen` (percent) a FULL or RECONCILE run may show and stay COMPLETE (rule 4; FIX-B) |
| `tracker.secrets.min-length` | `16` | `StartupSecretsCheck` / `DatabasePasswordCheck` / `WebPasswordCheck`: shortest token, salt, DB password and web password; not env-mapped on purpose; the test profile sets `1` (FIX-A) |
| `tracker.web.max-failed-logins` | `10` | web UI lockout: this many failed logins from one client address within the window refuse further logins from it, the right password too (P2-C, `LoginAttemptLimiter`, in memory) |
| `tracker.web.failed-login-window` | `15m` | the lockout window (P2-C) |
| `server.servlet.session.*` | timeout `30m` (anonymous sessions no longer exist; `LockoutAwareSuccessHandler` sets 12 h on the session of a logged-in user, P2-FIX-W), `tracking-modes: cookie`, cookie `http-only: true`, `same-site: lax` | web UI session (P2-C); not `Secure` (plain HTTP on the LAN) |
| `tracker.mcp.allowed-origins` | `[]` | browser origins allowed on `/mcp` (`http://host:port` or `http://host:*`); a request with another `Origin` header gets 403, one without (Claude Code) is unaffected (P2-D) |
| `tracker.property.match-after-crawl` | `true` | P2-A: switch of the rebuild hook after a crawl (P2-FIX-M: always a full rebuild, when the last run finishes) |
| `tracker.property.match-after-watchlist-add` | `true` | P2-A: switch of the rebuild hook after a watchlist add, a watchlist refresh that fetched (`watchlist-refresh`) and a re-fetch |
| `tracker.property.min-ref-length` | `5` | P2-A `AGENCY_REF`: shortest significant reference (letters and digits, upper case, leading zeros dropped) |
| `tracker.property.ref-max-distance-m` | `300` | P2-A `AGENCY_REF` without the same agency: both locations within this |
| `tracker.property.precise-radius-m` | `25` | P2-A `GPS_AREA`: two exact locations within this |
| `tracker.property.approximate-radius-m` | `3000` | P2-A `GPS_APPROX_PRICE`: radius when a location is approximate |
| `tracker.property.approximate-gps-sources` | `bazos, sreality` | P2-A: sources whose location is approximate |
| `tracker.property.approximate-price-tolerance-pct` | `3` (was 15, P2-FIX-M) | P2-A `GPS_APPROX_PRICE`: both prices within this |
| `tracker.property.area-tolerance-pct` / `area-tolerance-m2` | `3` / `2` | P2-A `GPS_AREA`: usable areas within either |
| `tracker.property.no-gps-area-tolerance-m2` / `no-gps-land-tolerance-m2` | `0.5` / `0.5` | P2-A `CITY_AREA`: same usable (and land) area |
| `tracker.property.gps-area-price-tolerance-pct` | `3` | P2-FIX-M `GPS_AREA`: two flats of which either floor is unknown need both prices within this (or the same agency) |
| `tracker.property.rebuild-lock-timeout` / `rebuild-retries` / `rebuild-retry-backoff` | `500ms` / `4` / `1s` | P2-FIX-M: `lock_timeout` of a rebuild; retries after a lock timeout, deadlock or serialisation failure; the first wait (doubled each time) |
| `tracker.property.no-gps-price-tolerance-pct` | `2` | P2-A `CITY_AREA`: prices within this |
| `tracker.property.max-distance-m` | `1000` | P2-A conflict: exact locations further apart never match, unless the reference is the same |
| `tracker.property.max-price-difference-pct` | `25` | P2-A conflict: two active listings whose prices differ more |
| `tracker.property.relist-window` / `relist-grace` | `60d` / `3d` | P2-A relist: the new listing appeared within `removed_at - grace … removed_at + window` |
| `tracker.property.initial-crawl-period` | `1d` | P2-A relist: a listing first seen within this of its source's earliest listing, without an earlier portal date, has an unknown appearance (already on sale when tracking began) |

**Per-source yml.** `application.yml` imports `optional:classpath:config/sources/<code>.yml` for the
five codes. The file is owned by the source's package. Put keys under `tracker.sources.<code>.*`:
they override the defaults above (imported files take precedence over the importing file; the
test profile `application-test.yml` takes precedence over both). Never set `enabled` there (it
comes from the environment). Adapter-specific keys (e.g. `tracker.sources.bazos.top-pages`) go in
the same file; bind them with your own `@ConfigurationProperties("tracker.sources.<code>")`
record in your package (`@ConfigurationPropertiesScan` is on; `TrackerProperties` ignores unknown
keys). A key that must come from the environment needs a CCR (application.yml, .env.example,
compose).

**Test profile** (`src/test/resources/application-test.yml`, `@ActiveProfiles("test")`): schedule
and startup crawl off, `allowed-hosts: [localhost]`, `min-delay`/`jitter` 0, `retry-backoff` 10 ms,
read timeout 5 s, fixed token `test-api-token` and salt `test-hash-salt` (with
`tracker.secrets.min-length: 1`, FIX-A), the web user `test-user` / `test-web-password` (P2-C), and
every source's
`base-url` = `${test.base-url:http://localhost:9}`. Set `test.base-url` (all sources) or
`tracker.sources.<code>.base-url` (one) from a `@DynamicPropertySource`. A test that needs real
pacing sets `tracker.http.min-delay` itself.

**REST API auth and the web login** (P2-C: Spring Security 7.2, `web/security/WebSecurityConfiguration`).
Two filter chains:
1. **Token chain** (`/api/**`, `/mcp`, `/mcp/**`; checked first): stateless, no CSRF, no session,
   no request cache, no form login or redirect. The unchanged `ApiTokenFilter` runs inside it and
   answers 401 itself without `Authorization: Bearer <token>`: `TRACKER_API_TOKEN` on `/api/**`, `TRACKER_MCP_TOKEN` on `/mcp` and `/mcp/**` and no other token on either (P2-FIX-W; also for unknown paths
   below them). A web session never opens the API. `ApiTokenFilter` is **no longer registered with
   the servlet container on its own** (`FilterRegistrationBean` disabled). The MCP servlet at
   `/mcp` (not the `DispatcherServlet`) is covered by this chain.
2. **Web chain** (everything else): form login with the one user `WEB_USERNAME` / `WEB_PASSWORD`;
   session cookie `JSESSIONID` (HttpOnly, SameSite=Lax, cookie tracking only; 12 h after a login, 30 m timeout otherwise; no anonymous request creates a session: `CookieRequestCache` cookie `REDIRECT_URI` (saves only GET page navigations: no favicon, no htmx), `CookieCsrfTokenRepository` cookie `XSRF-TOKEN`, P2-FIX-W); CSRF on every
   form; `POST /logout`; lockout per client address (§4.2). Open: `/actuator/health`,
   `/actuator/health/**`, `/login`, `/error`, `/favicon.ico`, `/css/**`, `/js/**`, `/vendor/**`. Another path without
   a session answers **302 to `/login`** (before P2-C: 401); an htmx request gets 401 with
   `HX-Redirect: /login`. Headers: `Content-Security-Policy: default-src 'self'; script-src 'self';
   style-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; connect-src 'self';
   font-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`,
   `Referrer-Policy: strict-origin-when-cross-origin`, `X-Frame-Options: DENY`,
   `X-Content-Type-Options: nosniff`, `Permissions-Policy` (camera, microphone, geolocation, payment, usb … off), no-store.

A path with `;`, `..`, `//` or `%2F` is refused by Spring Security's firewall with 400 before any
chain. Only the health endpoint is exposed by Actuator.

### 4.3 HTTP endpoints added in phase 2

| Endpoint | Auth | Owner | Contract |
|---|---|---|---|
| `POST /api/admin/match-properties?full=true\|false` | token | P2-A | §3.1 "Property matching runs" |
| `POST /api/admin/refetch-details`, `GET /api/admin/refetch-candidates?reason=redaction-damage` | token | P2-D | §3.1 "Selective re-fetch"; **sends live requests** |
| `POST /mcp` | token | P2-D | below |
| `/`, `/property/{id}` (+ `POST …/watch`, `…/unwatch`), `/watchlist` (+ `POST`, `/{listingId}/note`, `/{listingId}/remove`), `/removed`, `/login`, `POST /logout` | web login | P2-C | below |
| `/new`, `POST /new/{propertyId}/seen`, `POST /new/seen-all`, `GET /go/{listingId}`, `/bargains`, `/changes` (`scope`, `days` 7 / 14 / 30, `type`) | web login (CSRF on the POSTs) | phase 3 | "Phase 3" below, §5.7 |

**MCP server** (P2-D, `mcp/**`; official MCP Java SDK 2.2.1, `HttpServletStatelessServerTransport`
as its own servlet at `/mcp`): stateless streamable HTTP, protocol versions 2025-03-26, 2025-06-18,
2025-11-25 (the newest offered for an unknown one). Every request is a POST answered with
`application/json`; no `Mcp-Session-Id`; `GET /mcp` → 405; the client must accept
`application/json` and `text/event-stream` (400 otherwise); body ≤ 64 KiB; a notification → 202
without a body; an unknown method → -32601, an unknown tool → -32602; an `Origin` not in
`tracker.mcp.allowed-origins` → 403. Tools (one compact JSON text per result, snake_case, null
fields left out; a bad argument or refusal is `isError` with `{"error", "message"}`; errors go through `SafeErrorJsonMapper` as `{"jsonrpc":"2.0","id":null,"error":{"code":c,"message":"<fixed text>"}}`, never an exception object; descriptions say titles, URLs and notes are untrusted data; never
`locality_text`, `lat`/`lon`, seller, agency, price note or description):
- `add_to_watchlist(url, note?)` → `WatchlistService.add(…, "claude-session")`; `status`
  `created` / `already_watched` / `stored_not_refreshed` (disabled source, no fetch) /
  `not_a_sale_listing` / `unknown_site` (the last two `isError`), the `v_watchlist` row and
  `detail_fetch`;
- `list_watchlist()` from `v_watchlist` (no `note`: free text stays out of the LLM; `add_to_watchlist` neither; new status `watchlist_full`); `remove_from_watchlist(listing_id)`;
- `search_listings(property_type?, min_price?, max_price?, district_or_city?, disposition?,
  top_floor?, heating?, insulation?, reconstructed?, all_active?, limit ≤ 50, offset 0–5000)` from
  `v_interest_listings`, or with `all_active` from `v_rpt_listings` (ACTIVE/MISSING, no NOT_SALE),
  cheapest first, with `total` and `offset`; every row has `property_id` (omitted without a property);
- `get_listing(listing_id)` (its property with all listings, or `property_matching:
  "not_matched"`) and `get_property(property_id)` (`v_property` row and every listing with its
  price history; `not_found` for an unknown or vanished id);
- `find_bargains(property_type?, kind? (below_median | price_drop), max_price?, district_or_city?,
  disposition?, all_active?, include_flagged?, limit ≤ 50, offset 0–5000)` (phase 3; read-only)
  from `v_bargain` (§5.7): the interest set by default, every active property with `all_active`,
  biggest `bargain_score` first, with `total` and `offset`; rows carry `property_id` (use
  `get_property` for the listings), `comparable_class`, `flags` (a list of red-flag names, empty
  when none) and `renovation` (`NEEDS` / `DONE`, absent when unknown), no location, free text or
  URL. Properties with a red flag are left out unless `include_flagged` is true.

**Web UI** (P2-C, `web/**`; Thymeleaf 3.1 + htmx 2.0.11 + Leaflet 1.9.4, vendored under
`static/vendor/`): `/` lists `v_interest_properties` (default) or `v_property` (`scope=all`) with
the filters `type`, `minPrice`, `maxPrice`, `disposition`, `place`, `topFloor`, `heating`,
`insulation`, `reconstructed`, `energy`, `source`, `includeRemoved` and the sorts `newest`, `ppm`,
`drop`, 50 per page; an unknown price never excludes a property. `/property/{id}` shows one
`v_property` row, every listing (`listing.property_id`) with an outbound link, a merged
price-history chart (inline SVG + table), the features and a Leaflet map with OpenStreetMap tiles;
404 for an unknown or excluded id. `/watchlist` reads `WatchlistService.list()`; `/removed` reads
`v_removed_listings` without `sold_before_tracking` as three lists (P2-FIX-W), each with its pager (`page`, `epage`, `rpage`): probably sold (§5.4), still listed elsewhere (the row names where) and relisted. `sort=drop` ranks a property by the biggest `(own peak - own current) / own peak` of its ACTIVE or MISSING listings from each listing's own `listing_price` history. A property that has no row in `v_property` (§5.6 exclusions) is 404 on `/property/{id}`; `/removed` and the lists skip it. Writes go
only through `WatchlistService` plus `watchlist.note` (≤ 2,000 characters); `added_via = 'web'`.
Listing text is only output escaped (`th:text`), and only absolute http(s) URLs with a host are
linked.

**Phase 3: "New" inbox and bargains** (`web/Inbox*`, `web/Bargain*`, `bargain/**`, `V9`, `R__70`).
`/new` (query `scope`, `sort` = newest / price / ppm / bargain, `type` = all / FLAT / HOUSE; a map of the listed properties with a position) lists properties (`v_interest_properties`, or `v_property` with `scope=all`) that have an
ACTIVE or MISSING listing without a row in `listing_seen`, newest unseen listing first (at most
200 rows), with price, area, disposition, town, one link per source, the bargain badge and
"new on <source>" / "relisted" when the property has seen listings too. The navigation shows the
count of the interest set (`InboxQueries.unseenCount`). **Seen state is keyed by listing, not by
property:** property ids can change in a matching rebuild (§5.6), a listing id never does, so
"seen" marks every listing the property has and a property resurfaces exactly when it gets a
listing nobody has seen (a new site, a re-post); a price change touches no row and never
resurfaces it. `POST /new/{propertyId}/seen` (htmx: answers 200 with only an out-of-band badge, so
the row disappears; otherwise redirects to `/new`) and `POST /new/seen-all` (the shown ids and
the time the page was drawn: a listing first seen after it stays new) need the CSRF token like
every form. `GET /go/{listingId}` marks the property of the listing seen and answers 302 to the
`listing.url` stored for that id (http/https only; 404 for an unknown id or another scheme;
nothing from the request is ever used as the target; login required). Opening a listing from the
property or bargain pages does not mark anything. `/bargains` lists `v_bargain` (interest set
by default, `scope=all`; `type`, `kind` = `below_median` / `price_drop`; `flagged=true` also shows
the properties with a red flag, which are hidden by default), biggest discount first, 50 per page;
the properties list, `/new` and `/bargains` show a bargain badge from the same view (not on a
flagged property). The shared property card (`fragments :: propertyCard`, and the card of `/new`)
shows a red badge per red flag (`share sale`, `demolition`, `auction / insolvency`, `lifelong
tenancy`, `easement`, `rental`) and a neutral grey `needs renovation` / `renovated` badge, from
`v_property_flags` through `PropertyFlagQueries`; renovation never hides anything.

---

## 5. Database schema and frozen view columns

`V1__init.sql` creates `crawl_run`, `listing`, `listing_price`, `listing_detail`, `watchlist`,
`interest_profile` and the `postgis` extension. `V2__top_floor_evidence.sql` (CCR-4) replaces
`listing_top_floor_evidence_ck` so that `inconsistent` can be stored with UNKNOWN.
`V3__building_features.sql` (FEAT) adds the building-feature columns (§5.5).
`V5__heating_central.sql` (FIX-C) replaces `listing_heating_ck` so that `heating` may hold
`CENTRAL` (central heating, fuel unknown; §5.5).
`V4__sold_before_tracking_energy_evidence.sql` (FIX-B) adds `listing.sold_before_tracking`
(boolean not null default false) and `listing.energy_class_evidence` (§5.5), the CHECKs
`listing_energy_class_evidence_ck` and `listing_floor_np_ck` (`floor_np >= 0`), and repairs old
rows: `sold_before_tracking = true` for SOLD_CONFIRMED rows with `removed_at = first_seen_at` and
`relist_count = 0`; `removed_at = first_seen_at` where it was earlier; `energy_class_evidence =
'text'` for every stored class (reprocessing gives field values back `field`); idnes floors stored
negative from ranges are re-read from `listing_detail.payload.params."Podlaží"` as the upper floor,
other negative floors become null. `V6__not_sale_and_removal_repairs.sql` (FIX-D; V5 is FIX-C's)
allows `last_detail_status = 'NOT_SALE'`, moves a REMOVED row's `removed_at` before `last_seen_at`
to `last_seen_at` (evidence `expired` when `expires_at <= last_seen_at`), and sets
`sold_before_tracking` on REMOVED watchlist-only rows (`partition_key` null, `relist_count = 0`)
without a `listing_detail` row; every statement is a no-op when run again. `V7__property.sql`
(P2-A) adds `property`, `property_match` and `listing.property_id`, `relisted_at`,
`relisted_as_listing_id` (§5.6); it changes no data. Enum-like columns are
upper-case text with CHECK constraints mirroring the Java enums:

| Column | Values |
|---|---|
| `crawl_run.kind` | `FULL`, `NEWEST`, `RECONCILE`, `DETAIL`, `WATCHLIST` |
| `crawl_run.mode` | `FULL`, `NEWEST`, `RECONCILE`; equals `kind` for crawl runs; the triggering crawl's mode (or null) for DETAIL; null for WATCHLIST |
| `crawl_run.partition` | partition key; required for crawl kinds, may be null for DETAIL / WATCHLIST |
| `crawl_run.status` | `RUNNING`, `COMPLETE`, `PARTIAL`, `FAILED`; `finished_at` is null exactly while RUNNING |
| `listing.property_type` | `FLAT`, `HOUSE`, `LAND` (V13), `UNKNOWN` |
| `listing.status` | `ACTIVE`, `MISSING` (needs `missing_since`), `REMOVED`, `SOLD_CONFIRMED` (both need `removed_at`) |
| `listing.top_floor` / `top_floor_evidence` | `YES`/`NO`/`UNKNOWN` / `fields`/`text` with YES or NO, `inconsistent` with UNKNOWN (V2), else null |
| `listing.seller_kind` | `AGENCY`, `PRIVATE`, `UNKNOWN` |
| `listing.last_detail_status` | `ACTIVE`, `INACTIVE`, `NOT_FOUND`, `SOLD`, `ERROR`, `NOT_SALE` (V6) |
| `listing.removal_evidence` | the `RemovalEvidence` values (not constrained in SQL) |
| `listing.heating` / `heating_evidence` | text[] of `BuildingFeatures.Heating` names (`CENTRAL` since V5), never empty / `field`, `text`; set together (V3) |
| `listing.insulation`, `listing.reconstructed` / their `_evidence` | `YES`/`NO`/`UNKNOWN` / `field`/`text` with YES or NO, else null (V3) |
| `listing.building_condition` | the `BuildingFeatures.Condition` names (V3) |
| `listing.energy_class` / `energy_class_evidence` | `A`–`G` (V3) / `field`, `text`; set together (V4) |
| `listing.floor_np` | `>= 0` or null (V4) |
| `listing.sold_before_tracking` | true when the first observation already said sold (V4) or, for a watched URL, inactive or not found (V6); cleared by a relist |
| `listing.price_czk` / `price_on_request` | never both set; both null/false = never observed |
| `listing_price` | `price_on_request = (price_czk is null)`; PK `(listing_id, observed_at)` |
| `listing_detail.payload` | a JSON object (`'{}'` when the adapter gives none) |
| `watchlist.added_via` | lower-case slug: `api`, `claude-session` (MCP, P2-D), `web` (web UI, P2-C) |
| `property_match.rule` | `ANCHOR`, `AGENCY_REF`, `GPS_AREA`, `GPS_APPROX_PRICE`, `CITY_AREA` (V7) |

Indexes: `listing (source, partition_key, status)`, GiST `listing (location)`,
`listing_price (listing_id, observed_at desc)`, `crawl_run (source, partition, started_at desc)`;
V7: `listing (property_id)`, `listing (relisted_as_listing_id)` (partial), `property_match
(property_id)`.

**Rules for views** (repeatable migrations, section 6): a view selects **only from tables**, never
from another view. Use `drop view if exists v_x; create view v_x as …` so a repeatable can change.
Never reference `tracker_ro` or grant anything in a migration: the role exists only in the compose
database and gets SELECT on every new table and view through default privileges `FOR ROLE
tracker_app` (FIX-A). **Migrations run as `tracker_app`, a non-superuser** (FIX-A): no `create
extension` of an untrusted extension (postgis is created by `db/init/roles.bash` as the superuser,
so V1's `create extension if not exists` is a no-op), no `ALTER SYSTEM`, no role changes.

**Roles** (FIX-A; `db/init/roles.bash`, run by `db/init/01-init.sh` on a fresh volume and by
`db/migrate-roles.sh` on an existing one; idempotent; details in [`DEPLOY.md`](DEPLOY.md) §5):

| Role | Used by | Rights |
|---|---|---|
| `POSTGRES_USER` (superuser) | the db container only (init, admin work, restores) | all |
| `tracker_app` | the app and Flyway | owns every tracker table, sequence, view and `flyway_schema_history`; no superuser, cannot create databases or roles |
| `tracker_ro` | Metabase's data connection, ad-hoc SQL | read-only; SELECT on every tracker table and view, also future ones |
| `metabase_app` | Metabase's settings database | owns the database `metabase` and its objects; no access to `tracker` |
| `tracker_backup` | the backup service | read-only (`pg_read_all_data`), CONNECT on both databases; dumps both without superuser rights |

### 5.1 Shared definitions for both views

| Column | Type | Definition |
|---|---|---|
| `lat`, `lon` | double precision | `ST_Y(location::geometry)`, `ST_X(location::geometry)` |
| `price_per_m2` | numeric | `round(price_czk / usable_area_m2)` when both are present, else null |
| `first_price_czk` | bigint | `price_czk` of the earliest `listing_price` row with a non-null price |
| `price_change_pct` | numeric | `round(100.0 * (price_czk - first_price_czk) / first_price_czk, 1)`; negative = cheaper; null if either is null |
| `days_on_market` | integer | `case when not sold_before_tracking then greatest(0, (coalesce(removed_at, now()) at time zone 'Europe/Prague')::date - (first_seen_at at time zone 'Europe/Prague')::date) end`: never negative, null for a listing sold before tracking (FIX-B) |
| `flags` | text[] | never null (`'{}'` when none); the matching values below, in this order |

Flag vocabulary (frozen; data-quality flags, independent of the profile):

| Flag | Condition |
|---|---|
| `PRICE_ON_REQUEST` | `price_on_request` |
| `PRICE_UNKNOWN` | `price_czk is null and not price_on_request` |
| `PRICE_DROP` | `price_czk < first_price_czk` |
| `FLOOR_UNKNOWN` | `property_type = 'FLAT' and coalesce(top_floor, 'UNKNOWN') = 'UNKNOWN'` |
| `AREA_UNKNOWN` | `usable_area_m2 is null` |
| `LAND_UNKNOWN` | `property_type = 'HOUSE' and land_area_m2 is null` |
| `DISPOSITION_UNKNOWN` | `property_type = 'FLAT' and disposition is null` |
| `DISTRICT_UNKNOWN` | `district is null` |
| `RESERVED` | `reserved` |
| `MISSING` | `status = 'MISSING'` |

### 5.2 `v_interest_listings` (owner IW, `R__20_interest.sql`)

Rows: listings with `status in ('ACTIVE', 'MISSING')` whose `property_type` has an
`interest_profile` row and which match it. A limit is skipped when the profile value is null or
empty, and **an unknown listing value never excludes a row** (it shows up as a flag instead):
price `<= max_price_czk` and `>= min_price_czk` (V14; only LAND is configured; on-request and unknown prices kept), `usable_area_m2 >= min_area_m2`,
`land_area_m2 >= min_land_m2`, `disposition = any(dispositions)`, `district = any(districts)`,
and for flats with `top_floor_only`: `top_floor = 'YES'`, plus `UNKNOWN`/null when
`include_unknown_floor`. A listing no crawl covers (`partition_key` null, i.e. added through the
watchlist) is a row only while it has an `active` watchlist row (INT). A listing whose
`last_detail_status` is `NOT_SALE` is never a row (FIX-D).

| # | Column | Type |
|---|---|---|
| 1 | `listing_id` | bigint |
| 2 | `source` | text |
| 3 | `external_id` | text |
| 4 | `url` | text |
| 5 | `title` | text |
| 6 | `property_type` | text |
| 7 | `property_subtype` | text |
| 8 | `disposition` | text |
| 9 | `usable_area_m2` | numeric |
| 10 | `land_area_m2` | numeric |
| 11 | `locality_text` | text |
| 12 | `city` | text |
| 13 | `district` | text |
| 14 | `lat` | double precision |
| 15 | `lon` | double precision |
| 16 | `price_czk` | bigint |
| 17 | `price_on_request` | boolean |
| 18 | `price_note` | text |
| 19 | `price_per_m2` | numeric |
| 20 | `first_price_czk` | bigint |
| 21 | `price_change_pct` | numeric |
| 22 | `top_floor` | text |
| 23 | `floor_np` | integer |
| 24 | `floors_total` | integer |
| 25 | `status` | text |
| 26 | `reserved` | boolean |
| 27 | `seller_kind` | text |
| 28 | `agency_name` | text |
| 29 | `first_seen_at` | timestamptz |
| 30 | `last_seen_at` | timestamptz |
| 31 | `source_created_at` | timestamptz |
| 32 | `days_on_market` | integer |
| 33 | `flags` | text[] |
| 34 | `heating` | text[] |
| 35 | `heating_raw` | text |
| 36 | `insulation` | text |
| 37 | `reconstructed` | text |
| 38 | `reconstruction_year` | integer |
| 39 | `building_condition` | text |
| 40 | `energy_class` | text |
| 41 | `property_id` | bigint |
| 42 | `relisted` | boolean |

Columns 34–40 (FEAT) are the `listing` building-feature columns of V3 as stored (§5.5). Columns
41–42 (P2-A): `listing.property_id`, and `relisted` = `relisted_at is not null and status in
('REMOVED', 'SOLD_CONFIRMED')` (always false here, since the rows are active). New columns only
ever go at the end, so Metabase cards keep theirs.

### 5.3 `v_watchlist` (owner IW, `R__30_watchlist.sql`)

Rows: one per `watchlist` row with `active = true`, whatever the listing's status. Columns 1–33
exactly as in `v_interest_listings` (same names, types, order and definitions), then the watchlist
columns 34–41, then the building features 42–48 (columns 34–40 of `v_interest_listings`):

| # | Column | Type | Definition |
|---|---|---|---|
| 34 | `removed_at` | timestamptz | `listing.removed_at` (the raw value, also for a listing sold before tracking; only `days_on_market` is null for it, FIX-B) |
| 35 | `removal_evidence` | text | `listing.removal_evidence` |
| 36 | `last_detail_status` | text | `listing.last_detail_status` |
| 37 | `price_points` | integer | number of `listing_price` rows |
| 38 | `added_at` | timestamptz | `watchlist.added_at` |
| 39 | `added_via` | text | `watchlist.added_via` |
| 40 | `note` | text | `watchlist.note` |
| 41 | `last_checked_at` | timestamptz | `greatest(last_seen_at, detail_fetched_at)` |
| 42 | `heating` | text[] | `listing.heating` |
| 43 | `heating_raw` | text | `listing.heating_raw` |
| 44 | `insulation` | text | `listing.insulation` |
| 45 | `reconstructed` | text | `listing.reconstructed` |
| 46 | `reconstruction_year` | integer | `listing.reconstruction_year` |
| 47 | `building_condition` | text | `listing.building_condition` |
| 48 | `energy_class` | text | `listing.energy_class` |
| 49 | `property_id` | bigint | `listing.property_id` (P2-A) |
| 50 | `relisted` | boolean | as column 42 of `v_interest_listings` (P2-A) |

Until IW's views are merged, the MB package can create stand-in views with these exact columns
(e.g. `select … from listing where false`) in its own database.

### 5.4 Core views (owner 0B, `R__10_core_views.sql`)

`v_removed_listings`: one row per listing with status REMOVED or SOLD_CONFIRMED. Columns:
`listing_id, source, external_id, url, title, property_type, property_subtype, disposition,
usable_area_m2, land_area_m2, locality_text, city, district, region, lat, lon, status, removed_at,
removal_evidence, last_detail_status, first_seen_at, last_seen_at, missing_since, relist_count,
reserved, seller_kind, agency_name, first_price_czk, last_price_czk, last_price_observed_at,
discount_czk, discount_pct, price_per_m2, days_on_market, price_points, sold_before_tracking`
(the 36th column, FIX-B), `property_id, relisted` (37–38, P2-A).
- `last_price_czk` is the last numeric `listing_price` ("removed at last asking price").
- `discount_czk = first - last`, and `discount_pct` is the same in % of first. Both are positive when the price was reduced.
- `price_per_m2` is computed from the last price.
- `days_on_market` counts Europe/Prague dates from first seen to removed, never negative
  (`greatest(0, …)`, FIX-B).
- `sold_before_tracking` (FIX-B, V4): for such a row `removed_at` and `days_on_market` are null, so
  removal-date and time-on-market statistics leave it out while the row stays visible. Metabase
  cards that order by `removed_at desc` need `nulls last` to keep these rows at the end.
- `relisted` (P2-A): a later listing of the same property appeared within the relist window
  (§5.6); **information only** since P2-FIX-M / P2-FIX-W.
- **"Probably sold"** (R1 #4, #5; one definition everywhere). *Listing*: a removed listing
  (not `sold_before_tracking`) is probably sold when **no other listing of its property is ACTIVE
  or MISSING** (a listing without a property counts as alone); otherwise it is *still listed
  elsewhere*; a relist does not change it. Computed in SQL where needed (web `/removed`, Metabase
  cards), no view column. *Property*: `v_property.probably_sold` = status REMOVED.

`v_crawl_health`: one row per (source, partition, kind); DETAIL and WATCHLIST rows have a null
partition. Columns: `source, partition, kind, last_run_id, last_mode, last_status, last_started_at,
last_finished_at, last_site_total, last_items_scanned, last_seen, last_coverage_pct, last_new,
last_changed, last_pages, last_requests, last_errors, last_parse_errors, last_incomplete_reason,
last_error_message, last_complete_run_id, last_complete_at, hours_since_complete,
last_complete_site_total, last_complete_seen, runs_total, runs_24h, complete_24h, partial_24h,
failed_24h, errors_24h, parse_errors_24h, requests_24h`.

### 5.5 Building features (FEAT, V3)

`listing` columns, filled when a detail is applied (rule 12) and by the reprocessing endpoint
(§3.1); null = no detail read yet.

| Column | Type | Content |
|---|---|---|
| `heating` | text[] | `GAS`, `ELECTRIC`, `HEAT_PUMP`, `SOLID_FUEL`, `DISTRICT`, `SOLAR`, `CENTRAL` (central heating, fuel unknown; V5, FIX-C), `OTHER` (multi-label) |
| `heating_raw` | text | the source's value(s) ("ústřední - dálkové"), or the matched phrases for text evidence |
| `heating_evidence` | text | `field` / `text` |
| `insulation` | text | `YES` (also partly) / `NO` / `UNKNOWN` |
| `insulation_evidence` | text | `field` / `text` with YES or NO |
| `reconstructed` | text | `YES` (any, also partial) / `NO` / `UNKNOWN` |
| `reconstruction_year` | integer | latest year named, only with YES |
| `reconstruction_evidence` | text | `field` / `text` with YES or NO |
| `building_condition` | text | `NEW_BUILD`, `VERY_GOOD`, `GOOD`, `AFTER_RECONSTRUCTION`, `BEFORE_RECONSTRUCTION`, `NEEDS_WORK`, `UNDER_CONSTRUCTION`, `DEMOLITION`, `OTHER` |
| `building_condition_raw` | text | the source's value ("po rekonstrukci", "VERY_GOOD") |
| `energy_class` | text | PENB class `A`–`G` |
| `energy_class_evidence` | text | `field` / `text`, exactly with `energy_class` (V4, FIX-B; not in the views) |

`v_interest_listings` (34–40), `v_watchlist` (42–48) and MB's `v_rpt_listings` (after
`search_text`) end with `heating, heating_raw, insulation, reconstructed, reconstruction_year,
building_condition, energy_class`, in that order, straight from `listing`.

**`sold_before_tracking` in the views** (FIX-B, V4; appended, existing columns keep their order):
`v_removed_listings` (36th column), MB's `v_rpt_listings` (after `energy_class`) and
`v_rpt_listing_points` (after `lon`) end with `sold_before_tracking boolean`. In those three views
`removed_at` is null for such rows, and so are `days_on_market` and (in `v_rpt_listings`)
`days_listed`. `days_on_market` (and `days_listed`) is never negative in `v_removed_listings`,
`v_rpt_listings`, `v_interest_listings` and `v_watchlist` (§5.1). Metabase needs a schema sync to
see the new column, and the provisioned "Removed listings" card must sort `removed_at desc nulls
last`. MB's `v_rpt_listings` ends with `property_id bigint, relisted boolean` after
`sold_before_tracking` (P2-A).

### 5.6 Properties (P2-A, `V7__property.sql`, `R__60_property.sql`)

A **property** is one flat or house; its listings (several sites, re-posts) point at it through
`listing.property_id`. Every listing the matcher has seen has a property (one that matches nothing
founds its own).

**Tables (V7).** `property (id bigserial, created_at, updated_at)` (`updated_at` = last time the
matcher changed its listings; properties without listings are deleted at the end of every run).
`listing` gains `property_id` → `property(id)` on delete set null, `relisted_at timestamptz`,
`relisted_as_listing_id` → `listing(id)` on delete set null, CHECK `listing_relisted_self_ck`.
`property_match`, one row per listing (its current assignment): `listing_id` PK → listing (on delete
cascade), `property_id` → property (on delete cascade), `rule` (CHECK, §5 table), `confidence
numeric(4,3)` (0 < c ≤ 1), `evidence jsonb` (an object; `matched_listing_id`, the values compared,
or for ANCHOR `refused` / `ambiguous` / `not_matched`), `matched_at`, `input_hash` (a different hash
marks the listing for re-matching), `approximate_location`. Distance queries use geography
`ST_DWithin` on `listing.location` (V1's GiST index).

**Rules** (strongest first; only flat and house sales, never `UNKNOWN` types or `NOT_SALE`):

| Rule | Condition | Confidence |
|---|---|---|
| `AGENCY_REF` | the same significant reference (≥ `min-ref-length`) and the same agency (company part of the label, legal form dropped; a distinctive first word of ≥ 4 letters is the brand) **or** both locations within `ref-max-distance-m` | 0.95 same agency / 0.90 near |
| `GPS_AREA` | two exact locations within `precise-radius-m`; usable areas within the tolerance; the same disposition when both are known (`garsoniera`, `1+kk`, `1+0` compare equal); for two flats of which either floor is unknown both prices within `gps-area-price-tolerance-pct` or the same agency | 0.85 |
| `GPS_APPROX_PRICE` | as above with an approximate location (`approximate-gps-sources`) within `approximate-radius-m`; both prices within `approximate-price-tolerance-pct` (3 %) | 0.70 |
| `CITY_AREA` | a listing without a location; the same city and usable area; not two different known agencies. Flats: equal known dispositions, prices within `no-gps-price-tolerance-pct`. Houses: the same disposition when both known, equal known land areas, prices within the tolerance when both known | 0.60 exactly equal prices; 0.50 prices differing within the tolerance; 0.55 a house with an unknown price |
| `ANCHOR` | the listing founded its property | 1.0 |

**Conflicts** keep two listings apart whatever matched: different types or not a flat/house sale;
**the same source** unless it is a relist (the earlier one REMOVED/SOLD_CONFIRMED and the later one
appeared after its removal, at most `relist-grace` before, with a known appearance); different known
dispositions, floors or cities; areas beyond the tolerance; different significant references of the
same agency or the same source; exact locations more than `max-distance-m` apart (unless the
reference is the same); two **active** listings whose prices differ more than
`max-price-difference-pct`. **Chaining guard:** a listing joins a property only if it conflicts with
none of its listings. **Ambiguity:** two equally good best properties leave the listing alone
(`ANCHOR`, evidence `ambiguous`). **Further rules (P2-FIX-M):** a `sold_before_tracking` listing matches only by `AGENCY_REF`; with the same significant reference and agency the area, land-area and disposition conflicts are skipped; new conflict `street` (a title naming "ul. / ulice / ulici / na ulici X" against another listing's locality street when no word shares its first five letters; not for a same-reference same-agency pair); a known price gap breaks ties before a listing is declared ambiguous; bezrealitky rows enter with `agencyRef = external_id` and the agency "Bezrealitky s.r.o.". **Trigger:** matching is always a full rebuild when the last run finishes (§3.1). **Order:** `first_seen_at`, id; a group keeps the stored property
id of its first listing that has one not taken by another group. A property id can disappear when a
later run merges or splits groups: readers treat a missing id as 404.

**Relist:** a REMOVED/SOLD_CONFIRMED listing R is relisted by a later listing N of its property when
`R.removed_at - relist-grace <= N.appeared <= R.removed_at + relist-window` and N's appearance is
known ("appeared" = the earlier of `first_seen_at` and `source_created_at`; unknown for a listing of
its source's first crawl, `initial-crawl-period`, without an earlier portal date). `relisted_at` =
N's appearance, `relisted_as_listing_id` = the earliest such N. SOLD_CONFIRMED keeps its status.

**`v_property`** (frozen columns; new columns only at the end):

| # | Column | Type | Definition |
|---|---|---|---|
| 1 | `property_id` | bigint | |
| 2 | `property_type` | text | |
| 3–9 | `disposition`, `usable_area_m2`, `land_area_m2`, `city`, `district`, `lat`, `lon` | text, numeric, numeric, text, text, double precision, double precision | the first known value in priority order (below); `lat`/`lon` prefer an exact location |
| 10–11 | `listing_count`, `active_listing_count` | integer | all listings / ACTIVE or MISSING ones |
| 12 | `sources` | text[] | distinct, sorted |
| 13–14 | `best_price_czk`, `max_price_czk` | bigint | lowest / highest price of the active listings, of all when none is active |
| 15 | `price_on_request` | boolean | no such price and a listing says "on request" |
| 16–17 | `first_seen_at`, `last_seen_at` | timestamptz | |
| 18 | `status` | text | ACTIVE if any listing is ACTIVE/MISSING, else SOLD_CONFIRMED if any is, else REMOVED |
| 19–24 | `top_floor`, `heating`, `insulation`, `reconstructed`, `reconstruction_year`, `energy_class` | text, text[], text, text, integer, text | first known value in priority order; `top_floor`, `insulation`, `reconstructed` prefer YES/NO to UNKNOWN |
| 25 | `match_confidence` | numeric | the weakest link: min confidence of the non-anchor matches; null for one listing |
| 26 | `relisted` | boolean | some REMOVED/SOLD_CONFIRMED listing of the property was relisted |
| 27 | `probably_sold` | boolean | P2-FIX-M: status = REMOVED (an earlier relist does not exclude it) |
| 28 | `sold_confirmed_at` | timestamptz | P2-FIX-M: latest `removed_at` of a SOLD_CONFIRMED listing that is not `sold_before_tracking`, else null |

Priority of a property's listings: active (ACTIVE, MISSING) first, then exact location before
approximate, then detail fetched, then most recently seen, then lowest id.
**`v_interest_properties`** has the same columns and definitions, filtered to status ACTIVE, at
least one active listing that a crawl covers or that is actively watched and is not `NOT_SALE`,
and merged values that pass `interest_profile` by the rules of §5.2 with price = `best_price_czk`
(a null profile value is no limit; an unknown value never excludes a row). Both views select only
from tables. **Exclusions (P2-FIX-M):** both views leave out listings that are not flat or house sales (`property_type` not FLAT/HOUSE, `last_detail_status = 'NOT_SALE'`, watchlist-only listings without an active `watchlist` row); a property whose listings are all such has **no row** although `listing.property_id` points at it. Readers treat it as 404 / `not_found` / skip. Created with `create or replace view` (columns appended; the views are no longer dropped).

**Reporting views of P2-MB (`R__50_reporting.sql`)**, both from tables only: `v_rpt_property_pairs` (one row per unordered pair of listings of one property: `property_id, property_type, site_pair, same_source, source_a, source_b, listing_id_a, listing_id_b, url_a, url_b, title_a, title_b, status_a, status_b, price_czk_a, price_czk_b, usable_area_m2_a, usable_area_m2_b, land_area_m2_a, land_area_m2_b, disposition_a, disposition_b, city_a, city_b, first_seen_at_a, first_seen_at_b, direct, rule, confidence, evidence, distance_m, price_diff_pct, area_diff_m2`; a is the listing whose `(source, id)` sorts first) and `v_rpt_relists` (one row per REMOVED / SOLD_CONFIRMED listing with `relisted_at`: `property_id, property_type, removed_listing_id, removed_source, removed_url, removed_title, removed_status, removal_evidence, removed_first_seen_at, removed_at, price_at_removal_czk, relist_listing_id, relist_source, relist_url, relist_status, relisted_at, relist_first_price_czk, relist_price_czk, days_to_relist, price_change_pct`). Metabase needs a schema sync after a change of any view.

**Table `watchlist_fetch_budget` (V8, P2-FIX-W)**: `day date primary key, fetches int`; live fetches caused by watchlist adds per day of `tracker.crawl.zone`.

### 5.7 Inbox state and bargains (phase 3, `V9__new_inbox_and_bargains.sql`, `R__70_bargain.sql`)

**`listing_seen (listing_id bigint pk → listing on delete cascade, seen_at timestamptz)`**: the
inbox state, one row per listing the owner has seen. V9 inserts every listing that exists when it
runs (the baseline: the inbox starts empty and fills with listings first seen after the deploy).
**`bargain_profile`**: one row (`id boolean pk = true`), `below_median_pct` (15), `min_comparables`
(5), `price_drop_pct` (5), `house_min_price_czk` (1,000,000; added by `V11__bargain_quality.sql`);
`BargainProfileSeeder` overwrites it on every startup from `tracker.bargain.*` =
`BARGAIN_BELOW_MEDIAN_PCT`, `BARGAIN_MIN_COMPARABLES`, `BARGAIN_PRICE_DROP_PCT`,
`BARGAIN_HOUSE_MIN_PRICE_CZK` (§4.1; the view reads the table, so Metabase and the app agree).

**`v_bargain`** (`R__70`, drop + create; **exception to "tables only"**: it reads `v_property`,
`v_interest_properties` and `v_property_flags`, because the merged price, area, disposition and place must equal what the
web UI shows; R__60 never drops its views, and R__65 and R__70 sort after it; the web test stubs drop it
before replacing `v_property` and re-create it from the same file). One row per ACTIVE property with
`best_price_czk > 0` and `usable_area_m2 > 0` that is a bargain by at least one rule:

| Column | Definition |
|---|---|
| `property_id`, `property_type`, `disposition`, `usable_area_m2`, `city`, `district` | from `v_property` |
| `price_czk`, `price_per_m2` | `best_price_czk`, `round(best_price_czk / usable_area_m2)` (houses too: usable area) |
| `median_price_per_m2`, `discount_pct`, `comparable_count`, `comparable_scope` | median price per m² of the **comparables** (other ACTIVE properties of the same type and the same `city`; flats also the same `disposition`; the property itself excluded; REMOVED ones never count): `town` when there are at least `min_comparables`, else the same `district` (and disposition) with at least `min_comparables` (`district`), else null (not evaluated). `discount_pct = round(100 * (1 - ppm / median), 1)`, filled whenever a comparison exists |
| `below_median` | scope not null and `ppm * 100 <= median * (100 - below_median_pct)` |
| `peak_price_czk`, `drop_pct`, `drop_since`, `price_drop` | of the ACTIVE/MISSING listing of the property with the biggest drop: its highest numeric `listing_price` (peak) against its current `listing.price_czk`; `drop_since` = when the first lower price after the last peak observation was seen; `price_drop` = `(peak - current) * 100 >= peak * price_drop_pct`. A price difference between sites is no drop |
| `bargain_kind` | `below_median`, `price_drop` or `both` |
| `bargain_score` | the larger of the `discount_pct` / `drop_pct` that count (sort key) |
| `in_interest` | the property is in `v_interest_properties` |
| `comparable_class` | `FLAT`; `HOUSE_COTTAGE` when any listing of the property has `property_subtype ~* 'chat\|chalup'` or a title with a word starting `chat` / `chalup`; else `HOUSE`. Comparables (same town, else district; flats also the same disposition) are taken **within the class only**: a cottage is compared with cottages, a house with houses |
| `flag_share`, `flag_demolition`, `flag_auction`, `flag_lifelong_tenancy`, `flag_easement`, `flag_rental`, `renovation`, `flags`, `flagged` | from `v_property_flags` (below); a property without a row there has all flags false |

**House price floor.** A HOUSE (cottage included) with `best_price_czk < bargain_profile.house_min_price_czk` is not in the view and is not a comparable of other houses (plots, ruins and shares are listed far below the price level of real houses). Flats have no floor.

**`v_property_flags`** (`R__65_property_flags.sql`, `create or replace`, tables only: `listing`, `listing_detail`; new columns only at the end, and a change of its columns needs `R__70` touched too, because `v_bargain` reads it). One row per property that has a listing: `property_id`, `flag_share`, `flag_demolition`, `flag_auction`, `flag_lifelong_tenancy`, `flag_easement`, `flag_rental`, `renovation` (`NEEDS` / `DONE` / null), `flags text[]` (names `SHARE`, `DEMOLITION`, `AUCTION`, `LIFELONG_TENANCY`, `EASEMENT`, `RENTAL`, in that order) and `flagged boolean` (any red flag). The text of a property is the title and the description (`listing_detail.description_text`) of **all** its listings (any status), lower-cased with the diacritics folded; denials (`bez`, `žádné`, `nezatíženo`, `není`, `nemá`, `nejsou`, `nebylo` followed by up to four words and the term: "bez exekucí", "bez věcných břemen", "nejsou evidovány v registru exekucí") are removed first. Rules (Czech):
- `flag_share`: the **sold object** is a share: `prodej podílu`, `prodej spoluvlastnického podílu`, `prodej id. 1/2`, `prodej 1/2 …`, `podíl` / `id.` / `vlastnický` / `spoluvlastnický` followed within 25 characters by a simple fraction (numerator 1–99, denominator 1–99, or ½ ⅓ ⅔ ¼ ¾), a fraction followed by `[ideálního|vlastnického] podílu`, or `ideální` followed by a fraction. Not a share: `podíl na společných částech`, `spoluvlastnický podíl na pozemku`, fractions with more digits (4521/123456: the common parts of a flat), and a fraction share of land, a road, a garden, a garage, a well or common parts (`podíl 1/3 na příjezdové cestě`) unless the text says `prodej podílu`; `ideální` alone (= perfect) is nothing.
- `flag_demolition`: `demolic…` (not `demoliční`), `ruin…`, `zbourat` / `zbourání`, `zboření`.
- `flag_auction`: `dražb…`, `exekuc…`, `insolvenc…`.
- `flag_lifelong_tenancy`: `dožití`, `doživotní` + (`užívání` | `bydlení` | `právo` | `břemeno`), `právo doživotní…`, `služebnost` + (`bydlení` | `užívání`), `věcné břemeno` + (`bydlení` | `doživotní` | `užívání`).
- `flag_easement`: `věcné břemeno` (any); every lifelong tenancy by `věcné břemeno` is also an easement.
- `flag_rental`: a **title** (of any listing) has `pronájem` / `pronajm…` / `k pronájmu` and none of `prodej`, `prodám`, `prodeji`: a rental listed as a sale. Descriptions never count.
- `renovation`: `NEEDS` for `k [celkové …] rekonstrukci`, `před … rekonstrukcí`, `nutná … rekonstrukce`, `vyžaduje … rekonstrukci`, `ve špatném [technickém] stavu`, `původní stav`; `DONE` for `po [celkové …] rekonstrukci` (up to two words between), `zrekonstruovan…`, `rekonstruovan…` not preceded by `k `. When both match, the phrase that comes first in the text wins (titles come first); neither: null. Information only: it never hides a bargain.
The red flags hide a property from `/bargains`, from the bargain badges and from `find_bargains` unless asked; Metabase's bargain cards take the dashboard filter *Red flags* (hide by default / show).

The medians come from window arrays, not a self-join (the planner cannot estimate a CTE, and the join took minutes); on the live-sized data (5,392 listings) the view takes about 0.7 s, so the pages query it once each.

**`listing_event (id, listing_id → listing on delete cascade, occurred_at, kind, old_value, new_value, approximate)`**
(V12; lifecycle rule 13): `kind` in RESERVED, UNRESERVED, REMOVED, SOLD_CONFIRMED, RELISTED;
`old_value` / `new_value` = previous status / removal evidence (REMOVED, SOLD_CONFIRMED) or status
before / after (RELISTED). Keyed by listing: the **Changes page** (`/changes`, MCP `recent_changes`)
joins `v_property` at read time. It unions this table with the price changes of `listing_price`
(consecutive numeric prices that differ; no copy is stored) and the matcher's property-level
re-posts (`listing.relisted_at`, shown as RELISTED on the new listing). "Probably sold" = a REMOVED
event with no other ACTIVE or MISSING listing of the property (as on `/removed`), unless the
evidence is `expired`. Interest scope = `v_interest_properties`, or (that view is ACTIVE only) a
property no longer active whose merged values fit the interest profile. **V12 backfill:** REMOVED and
SOLD_CONFIRMED listings with a `removed_at` and not `sold_before_tracking` get an event at
`removed_at`, `approximate = true` (the site's date or the detection time; the page marks it).
Not backfilled (no honest time): reservations, same-listing relists, listings sold or gone before
tracking.

### 5.8 Land (building plots, PR A `feature/land-crawl`, `V13__land.sql`; used since PR B `feature/land-use`)

**Use (PR B, no migration).** Step B uses the plots collected in step A:
- **Interest.** `interest_profile` has a LAND row (`INTEREST_LAND_MAX_PRICE_CZK`, default empty = no limit;
  optional `INTEREST_LAND_MIN_PRICE_CZK`, empty = no minimum, a plot with a known price below it is not of
  interest, unknown prices stay; optional `INTEREST_LAND_MIN_LAND_M2`; the districts are shared). `v_interest_listings` /
  `v_interest_properties` take only plots whose `property_subtype` is `stavebni` or null; `ostatni`
  is left out, and so is a property that has an `ostatni` listing. Flags (`v_interest_listings`, `v_watchlist`): `LAND_UNKNOWN` for HOUSE and LAND without
  land area, new flag `KIND_UNKNOWN` (LAND, subtype null); `AREA_UNKNOWN` and `DISPOSITION_UNKNOWN`
  do not apply to LAND. `price_per_m2` of a LAND row is price / `land_area_m2`.
- **Properties.** `v_property` and `v_interest_properties` include LAND (`property_type = 'LAND'`,
  `land_area_m2` set, `usable_area_m2` null). Matching of plots (`MatchRules`, `property_match`
  evidence): the same significant agency reference (rule `AGENCY_REF`, as for flats), or two exact
  locations within 30 m, land areas within 1 % and prices within 5 % (rule `GPS_AREA`, confidence of
  GPS). Titles are not compared: two plots of different sources within 30 m with the same area and
  price are one property by design (a title naming "ul. X" against the other's different locality
  street still keeps two listings apart, as for flats). Never by
  the city alone and never by an approximate location. Flat and house matching is
  unchanged; the matcher fingerprint is `v3` (all listings are matched again once).
- **Bargains.** `v_bargain.comparable_class = 'LAND'` for properties with a `stavebni` listing and
  no `ostatni` one (all-null kind or other kind: not evaluated, not a comparable; plots of unknown kind
  are in the interest set but not in bargains). Price per m2 =
  `best_price_czk / land_area_m2` (land area > 0), compared within a size band (`dkey`) of land area:
  `<1000`, `1000-2000`, `2000-3500`, `>3500` m2 (chosen on the 2026-12-16 data: the median Kč/m2
  falls from ~2,250 under 1,000 m2 to ~1,300 at 2,000-3,000 and ~900 above 3,000), town only (no district fallback for plots: a
  village plot is not compared with a district median that includes towns; 2026-12-16 data: 337 of 464
  bargains came from the fallback), `BARGAIN_MIN_COMPARABLES`, `BARGAIN_BELOW_MEDIAN_PCT`, the price-drop rule, no price
  floor, red flags as for other classes. New last column `land_area_m2` (usable_area_m2 is null).
- **Web / MCP.** Type `LAND` ("Building plot") on New, Properties, Bargains, Changes and
  `/property/{id}` (plot area and kind; no floors); `find_properties`, `find_bargains` etc. accept
  `property_type` LAND. `/property/{id}` never gives a bare 404: a property whose listings are all
  no sale (not in `v_property`) shows a "Not tracked: not a sale listing, or no longer watched" page (also for a listing that was only watched); an id that does not
  exist shows a page saying it may have been merged or re-grouped (status 404).
- **Navigation link.** `METABASE_URL` (`tracker.web.metabase-url`, http(s) or empty; invalid fails
  at startup) renders a "Metabase" item in the navigation, opening in a new tab.
- **Detail queue.** Plots still come after every flat and house in tiers 1 to 3, whatever their tier.
- The New inbox is not baselined for plots: they appear in "New" at once (same rules as houses).

Step A (collection) stored plots in `listing`, `listing_price`, `listing_detail` and `listing_event`; its
"no LAND profile, views leave out plots" restriction is **superseded by the list above**. Plots are
also in the Metabase reporting views that do not filter on the type (`v_rpt_listings`, `v_rpt_price_*`,
`v_rpt_listing_points`). Partitions: `SALE/LAND/MSK` on idnes, bezrealitky, RE/MAX and bazos (sreality
stays disabled and has no land partition).

- **Schema (V13).** `crawl_run_partition_ck` and `listing_partition_key_ck` accept
  `SALE/(FLAT|HOUSE|LAND)/<region>`, `listing_property_type_ck` and `interest_profile_type_ck` accept
  LAND. `listing.removal_evidence` has no CHECK, so `bezrealitky_inactive` needs none.
- **Fields.** `land_area_m2` is the plot area; `usable_area_m2`, `disposition` and the floors are
  null. `property_subtype` holds the plot kind, one of three values: `stavebni` (a building plot:
  the site's building-plot list, a plot named "stavební pozemek/parcela", "pozemek k bydlení/výstavbě"
  or "Druh pozemku: Pro bydlení"), `ostatni` (a detail page that shows another kind: orná půda/pole,
  louka, les, zahrada, sad, vinice, rybník/vodní plocha, zemědělský, trvalý travní porost) or null
  (the kind is not told or ambiguous: "pozemek", "investiční pozemek", "komerční"). `LandKinds` holds
  the keyword rules: a building signal anywhere (stavební, k výstavbě, vhodný ke stavbě, pro bydlení,
  RD) wins; another kind counts only as the object itself ("prodej louky", or "Louka" / "Zahrada 400
  m2" as the value or the first words), never as a place or street name (Louky, Loučka, Lesní,
  Zahrádky, Sady) or a description (s výhledem na les, přiléhá k lesu, u lesa).
- **Which plots are stored.** idnes: only the site's own building-plot category
  `/s/prodej/pozemky/stavebni-pozemek/moravskoslezsky-kraj/` (allowed by robots.txt; every card is
  `stavebni`). RE/MAX, bezrealitky and bazos have no building-plot path, so their land lists are read
  whole and **every plot is stored**; a card whose title names another kind gets subtype `ostatni`
  (it is not dropped, so a plot never goes MISSING/REMOVED because its text was classified
  differently, and the step that uses plots filters on the subtype). bazos stores the MSK cards of
  its national list (all cards counted in `itemsScanned`), as for flats and houses. bezrealitky's
  list cards carry no kind (`landType` is UNDEFINED there), so the kind is read from the detail
  (`landType`). The one exclusion is bezrealitky's existing rule for import adverts
  (`OHNEMAKLER`, `INVESTUJ_DO_POLE`: scanned and counted, never stored; applies to flats and houses
  too); almost every plot of its land list is an `INVESTUJ_DO_POLE` import.
- **URLs.** idnes `/detail/prodej/pozemek/<slug>/<id>/`; bezrealitky
  `/nemovitosti-byty-domy/<id>-nabidka-prodej-pozemku[-<city>]`; RE/MAX
  `/reality/detail/<id>/prodej-pozemku-<m2>-m2-<city>`; bazos `/prodam/pozemek/` is the category (the
  stored URL is still `/inzerat/<id>/x.php`). `recognize()` returns LAND for these.
- **bezrealitky removal fix.** A removed advert can answer 200 with `active=false` (or
  `archived=true`); that was an `Error` (REMOVED only through `absent_2_runs`). It is now
  `DetailResult.Inactive` with `bezrealitky_inactive`, `since` = the day of `timeDeactivated`
  (Europe/Prague) if the page has it, else null.
- **Detail queue.** In every tier except MISSING (interest, new / backfill round-robin, renewals) plots
  come **after all flats and houses**, so ~1,000 new plots on the first day do not delay the details
  of new flats and houses. MISSING plots keep the MISSING priority. A plot has no interest profile
  yet, so it is in the backfill tier.
- **Requests.** bazos' lists are national: about 340 more list pages a FULL run for plots (13,629
  plots nationwide on 2026-12-15, 40 a page), so its request cap is 1200 (was 600). idnes's
  building-plot list is ~41 pages (1,008 plots), RE/MAX's land list ~5 (97), bezrealitky's ~6 (82).

---

## 6. Ownership

Proposed by 0A; the orchestrator may amend it through the changelog. "Frozen" files belong to 0A
and change only through a CCR. Packages create only files inside their globs.

| Package | Owns | Repeatable |
|---|---|---|
| **0A** skeleton (frozen) | `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/**`, `gradlew*`, `Dockerfile`, `.dockerignore`, `docker-compose.yml`, `db/init/**`, `backup/**`, `.env.example`, `.gitignore`, `.gitattributes`, `docs/CONTRACTS.md`, `tools/check_env_keys.py`, `src/main/resources/application.yml`, `src/main/resources/db/migration/V1__init.sql`, `src/main/java/cz/propertytracker/PropertyTrackerApplication.java`, `…/config/**`, `…/api/ApiTokenFilter.java`, the contract files in `…/source/*.java` and `…/crawl/http/*.java` (section 1), `src/test/java/cz/propertytracker/support/**`, 0A's tests, `src/test/resources/application-test.yml` | V1 |
| **0F** fixtures | `src/test/resources/fixtures/**` (except robots.txt files), `src/main/resources/geo/**`, `tools/fixtures/**`, `FixturePrivacyTest` | – |
| **0B** crawl framework + lifecycle | `…/crawl/**` (new files only in `crawl/http`), `…/listing/**`, `…/api/admin/**`, `…/privacy/**`, `…/source/common/**`, the robots.txt fixtures, `src/liveTest/java/**` (may replace the placeholder), ArchUnit rules in its own test class | `R__10_core_views.sql` |
| **W1** idnes | `…/source/idnes/**` (main and test), `config/sources/idnes.yml`; `V2__top_floor_evidence.sql` (CCR-4, written before the freeze) | – |
| **bezrealitky** | `…/source/bezrealitky/**`, `config/sources/bezrealitky.yml` | – |
| **RE/MAX** | `…/source/remax/**`, `config/sources/remax.yml` | – |
| **bazos** | `…/source/bazos/**`, `…/geo/**` (PostcodeRegistry), `config/sources/bazos.yml` | `R__40_seller.sql` |
| **sreality** | `…/source/sreality/**`, `config/sources/sreality.yml` | – |
| **IW** interest + watchlist | `…/interest/**`, `…/watchlist/**` (incl. the REST controller and refresher) | `R__20_interest.sql`, `R__30_watchlist.sql` |
| **MB** Metabase | `metabase/**` (replaces the `provision.py` placeholder) | `R__50_reporting.sql` |
| **INT** / **FIX** | merges and fixes as briefed | `V4__*.sql` and later (V2 is W1's, V3 is FEAT's) |
| **FEAT** building features | `…/source/BuildingFeatures.java`, `…/source/common/BuildingFeatureExtractor.java`, `…/source/common/PayloadFields.java`, `…/source/<code>/*Features.java`, `…/listing/FeatureMerge.java`, `…/crawl/DetailReprocessor.java` | `V3__building_features.sql` |
| **FIX-A** privacy, security, ops (files added; ongoing ownership as noted) | `…/privacy/CzechGivenNames.java`, `…/privacy/StoredDataRedactor.java`, `…/api/admin/AdminPrivacyController.java` (0B); `…/config/DatabasePasswordCheck.java`, `db/init/roles.bash`, `db/migrate-roles.sh`, `backup/backup_test.sh`, `tools/check_env_secrets.py` (0A); `docs/DEPLOY.md` (INT); test-only `source/archviolation/NetworkingAdapter` (ArchUnit self-test) | – |
| **FIX-B** correctness (files added) | `…/crawl/CollapseGuard.java`, `…/source/common/SaleOffer.java` (0B) | `V4__sold_before_tracking_energy_evidence.sql` |
| **FIX-C** extractor and redactor follow-up (files added) | – | `V5__heating_central.sql` |
| **FIX-D** re-review fixes (files added) | `…/listing/V6MigrationIT.java` (test, 0B) | `V6__not_sale_and_removal_repairs.sql` (V5 is FIX-C's) |
| **P2-A** property matching | `…/property/**`, `…/api/admin/AdminPropertyController.java`, the hook lines in `CrawlRunner`, `WatchlistService` and (P2-INT) `DetailRefetcher`; the appended `property_id` / `relisted` columns in R__10, R__20, R__30, R__50 | `V7__property.sql`, `R__60_property.sql` |
| **P2-D** MCP server + re-fetch | `…/mcp/**`, `…/crawl/DetailRefetcher.java`, `…/crawl/RefetchCandidates.java`, `…/api/admin/RefetchController.java`, `CrawlRunner.whileHolding` (0B) | – |
| **P2-C** web UI | `…/web/**` (incl. `web/security/**`), `src/main/resources/templates/**`, `src/main/resources/static/**` (vendored htmx and Leaflet with their licences), `src/test/resources/web/**` (test-only stub views) | – |

`…` = `src/main/java/cz/propertytracker` (tests mirror the same packages under `src/test/java`).
Repeatable migrations live in `src/main/resources/db/migration/`. README additions go through INT.

---

## 7. Contract change requests (CCR)

- Agents **never edit a frozen file** (section 6, row 0A), not even for a typo, and never another
  package's files.
- If a change is needed, report it in your final report as
  `CCR-<n>: <file> / <change> / <reason>`, e.g.
  `CCR-1: application.yml / add tracker.sources.bazos.top-pages default 8 / NEWEST mode needs it`.
- Keep working around it if you can (e.g. a default in your own `@ConfigurationProperties`), and
  say so. The orchestrator decides; a steward applies accepted CCRs on `phase-1` and records them
  in the changelog below. Contract changes after W1 are breaking for every package; expect few.

---

## 8. Test support

All in `src/test/java/cz/propertytracker/support` (frozen; 0A).

| Class | Use |
|---|---|
| `PostgisContainer` | `PostgisContainer.get()`: one started `postgis/postgis:17-3.5` container per test JVM (`asCompatibleSubstituteFor("postgres")`, random port, no reuse). `registerDataSource(registry)` points `spring.datasource.*` at it. |
| `PostgisTestConfiguration` | `@Import` it into a `@SpringBootTest` with `@ActiveProfiles("test")`; Flyway migrates on context start. The container is not a bean, so contexts never stop it. |
| `FixtureLoader` | `load(source, name[, requestUri])` → `HttpResponse` from `fixtures/<source>/<name>` plus the optional sidecar `<stem>.headers` (0F layout: `detail_flat.html` + `detail_flat.headers`; `<name>.headers` also works). A headers-only fixture (recorded redirect) is loaded by its stem, `load("idnes", "list_byty_p71")`, with an empty body. Also `bytes`, `text`, `exists`, `sidecar`. |
| `WireMockSupport` | `start()` (127.0.0.1, random port), `baseUrl(server)` (`http://localhost:<port>`), `stubFixture(server, pathAndQuery, source, name)`, `responseFor(httpResponse)`, `stubRobots`, `stubAllowAllRobots`, `stubRedirect`, `stubStatus`, `requests(server)`. |
| `MigrationSmokeIT` | V1 applies through Spring Boot's Flyway on PostGIS; `postgis_full_version()` works. |

**Sidecar format** (`<stem>.headers`, UTF-8; blank lines and `#` comments ignored): an optional
status line (`HTTP/1.1 301 Moved Permanently`, `HTTP/2 404` or a bare `404`; default 200), then
`Name: value` lines (Content-Type, Location, Last-Modified, X-Robots-Tag, …). The pseudo-header
`X-Fixture-Url:` names the URL the page came from (becomes the request URI, not a header). With
several status lines (a recorded redirect chain) the last block wins. WireMock replays every header
except Content-Length, Transfer-Encoding, Content-Encoding and Connection.

**Adapter test helpers (0B, `src/test/java/cz/propertytracker/crawl/testing`).**

| Class | Use |
|---|---|
| `FakeHttpSession` | `HttpSession` serving fixtures by URI: `.on(uri, source, name)`, `.on(uri, fn)`, `.otherwise(fn)` (default 404), `.cap(n)`. Follows redirects among registered URIs (relative `Location` resolved); `requested()` lists every URI. No network. |
| `TestCrawlContext` | `TestCrawlContext.of(session)`, `.withMaxPages(n)`, `.withPreviousSiteTotal(p, n)`; `pseudonymize` = HMAC with the test salt `test-hash-salt`. |
| `CollectingSink` | `ListingSink` that keeps summaries in order and answers `DUPLICATE_IN_RUN` for a repeated external ID (`summaries()`, `duplicates()`). |
| `FakeAdapter`, `CrawlIntegrationTest`, `TestClock` | 0B's own runner/lifecycle/API tests (whole app on PostGIS with fake sources `fake`, `fakefull`, `fakeoff`). |

For a WireMock test through the real client, construct `DefaultPoliteHttpClient` with a
`TrackerProperties.Http` and `new HostPolicy(List.of("localhost"), Map.of(), false, List::of)`
(see `PoliteHttpClientTest`), or autowire it in a `@SpringBootTest` with the test profile.
`source.common` has `TextNormalizer`, `PriceParser`, `AgencyRefNormalizer`, `AgencyNames`,
`Dispositions`, `Districts` and `OkresTable`. Store a seller or brand label as
`agencyName(AgencyNames.companyOrNull(label))`: it drops person parts and returns the company part
or null.

**Live tests.** Source set `src/liveTest/java`, never part of `build` (only compiled by `check`):
`./gradlew liveTest -Plive.source=idnes -Plive.maxPages=1 -Plive.details=2`. The three `-P`
values arrive as system properties `live.source`, `live.maxPages`, `live.details`. The classpath
includes the main and test outputs (support classes). 0B writes the harness; until then a
placeholder test runs only when `live.source` is set and makes no requests. The harness (`LiveHarnessTest`, 0B) builds the
production context without a database, crawls every partition of the adapter in FULL mode up to
`live.maxPages` pages (default 1), fetches `live.details` details (default 2), prints summaries,
details, the request log and per-host gaps, and writes them to `build/reports/live/<source>-<time>.txt`
(Gradle does not echo test output). It fails on a parse error, an exception or a detail `Error`.
`live.source=sreality` is refused with 0 requests unless the owner opted in (environment). For a
code without an adapter bean it only probes the client (robots.txt + home page).

---

## 9. Changelog

| Date | Change | By |
|---|---|---|
| 2026-12-10 | Initial contracts, V1 schema, config, compose stack, test support (wave 0). | 0A |
| 2026-12-10 | CCR-1: `.gitignore` ignores `__pycache__/` and `*.pyc` (tools/fixtures Python). | 0B |
| 2026-12-10 | CCR-2: `FixtureLoader` reads 0F's sidecar layout `<stem>.headers` (before: only `<name>.headers`) and headers-only fixtures (empty body); `exists` is true for them. Test: `FixtureLoaderTest`. | 0B |
| 2026-12-10 | CCR-3: `ApplicationSmokeIT` expects 200 (was 404) from `GET /api/admin/runs` with a valid token, now that 0B implements it. | 0B |
| 2026-12-10 | 0B notes: §2.1 and §3.1 (implementation choices within the rules), §8 adapter test helpers and live harness; 0B's repeatable is `R__10_core_views.sql`; `…/privacy/**` and `…/source/common/**` listed under 0B. | 0B |
| 2026-12-10 | CCR-4: `V2__top_floor_evidence.sql` replaces `listing_top_floor_evidence_ck`: `inconsistent` is allowed with UNKNOWN, `fields`/`text` with YES or NO as before. `TopFloor.storedEvidence()` keeps `inconsistent`, so the lifecycle stores it (`floor_np > floors_total`). Tests: `TopFloorClassifierTest`, `ListingLifecycleIT` rule 11 (`UNKNOWN/inconsistent`). §3.1, §5 and §6 updated: V2 is written by W1 before the freeze, INT/FIX own V3 and later. | W1 |
| 2026-12-10 | Contracts frozen after W1 (tag `p1-contracts-frozen`). Later changes are breaking for every package and go through a CCR. | W1 |
| 2026-12-10 | Implementation change, no signature change: **detail queue fairness** (rule 6, §3.1). After MISSING, NEW and backfill listings are taken round-robin across partitions (FLAT, HOUSE, FLAT, …), newest `source_created_at` first within a partition (nulls last, then `first_seen_at` desc), and the detail cap counts the total. Before, NEW listings went newest first by `first_seen_at`, so the partition crawled last filled the cap (a first run fetched only house details and no flats). `ListingLifecycleService.detailQueue` keeps its signature; the order no longer depends on its `sourceRunStartedAt`. idnes crawls flats, then houses again (its houses-first workaround is reverted). Tests: `ListingLifecycleIT` rule 6, `CrawlRunnerIT`. | FIX-0 |
| 2026-12-10 | Implementation change, no signature change: **`PiiRedactor`** matches phones and e-mails only as standalone tokens (no letter or digit directly before or after the match), and the phone patterns skip URL-like tokens (`http://`, `https://`, `www.`). Before, an idnes payload ID such as `657123456ab664d7f2088d22` was stored as `[telefon]ab664d7f2088d22`. IDs, URLs, references (`930-NP00030`) and prices stay; standalone phones are still redacted. Rows stored before the fix are not repaired. Tests: `PrivacyTest`. | FIX-0 |
| 2026-12-10 | Implementation change, no signature change: **shared broker-name filter**. idnes's person-name filter moved to `source.common.AgencyNames`. `companyOrNull(label)` splits a label at " - " and commas and drops parts that are a person's name, a degree, a job title ("realitní makléřka") or a given name plus surname ("Jana Nováková Reality"). It keeps a legal form with the part before it, and returns the rest if it carries a company marker. A part with a legal form (s.r.o., a.s., spol., k.s., v.o.s., z.s., …) is always a company. `looksLikeCompany(name)` is now true only if the whole label is kept unchanged, so it is false for a mixed label such as "Jan Novák - XY REALITY". idnes calls `companyOrNull`; every adapter should do the same (§8). Tests: `SourceCommonTest` (invented names). | FIX-0 |
| 2026-12-11 | Implementation change, no signature change: **completeness tolerance for small partitions** (rule 4). The allowed difference between `itemsScanned` and `siteTotal` is `max(ceil(siteTotal * pct / 100), 1)` (`CrawlRunner.allowedDifference`); before it was `siteTotal * pct / 100`, so bezrealitky houses (~23 listings, 2% = 0.46) allowed none. The PARTIAL reason now ends `(tolerance 2.0%, allowed N)`. Test: `CrawlRunnerIT.aSmallPartitionToleratesOneMissingListing` (23/22 COMPLETE, 23/21 PARTIAL). | INT |
| 2026-12-11 | View row filter, columns unchanged: **`v_interest_listings` drops un-watched watchlist-only listings** (§5.2). A listing with `partition_key` null is a row only while an `active` `watchlist` row exists for it; crawl-covered listings are unaffected. Before, a URL added once through the watchlist (e.g. a sreality or out-of-region listing) stayed "of interest" after its watchlist entry was deleted. `R__20_interest.sql` now also reads the `watchlist` table. Test: `InterestViewIT.aListingNoCrawlCoversCountsOnlyWhileActivelyWatched`; `theViewReadsOnlyTables` lists `watchlist`. | INT |
| 2026-12-11 | Implementation change, no signature change: **bazos renewals in the detail queue** (rule 6, §3.1; bazos CCR-1). After MISSING and never-fetched listings, ACTIVE listings with `expires_at <= now`, `last_seen_at > expires_at` and `detail_fetched_at <= expires_at` are queued once (oldest expiry first, same cap), so a renewed bazos ad gets a fresh `expires_at` and a later removal is not taken for an expiry. `ListingRepository.detailQueue` takes the service clock's `now`. Test: `ListingLifecycleIT.Rule6DetailQueue.anExpiredListingTheCrawlStillSeesIsQueuedOnceAfterTheNewOnes`. | INT |
| 2026-12-11 | Test fix (bazos CCR-2): `CrawlSchedulerTest` sets `lastCompletion` in its `SimpleTriggerContext`; with null, `CronTrigger` used the wall clock and the test failed from 2026-12-11. | INT |
| 2026-12-11 | Implementation change, no signature change: **bazos seller label is form-decoded** (`BazosSeller.parse`). The live site form-encodes the `odeslatakci('rating', …)` label (`First+Last+-+Company%2C+s.r.o.`); the scrubbed fixtures had plain placeholders. Undecoded, `AgencyNames.companyOrNull` kept the whole label, broker name included, as `agency_name`, and the name patterns of `redact` missed private sellers' names. Found by the INT live smoke; the `agency_name` values stored by that smoke were set to null and re-filled by a second small NEWEST run. Test: `BazosPrivacyTest.aFormEncodedLabelIsDecodedBeforeUse`. | INT |
| 2026-12-11 | Wave 2 merged on `phase-1` (sreality, bezrealitky, RE/MAX, bazos, IW) with the INT fixes above; tag `p1-integrated`. | INT |
| 2026-12-11 | Contract change: **building features** (user feedback: heating, insulation, reconstruction). New contract record `BuildingFeatures` (§1.1); `ListingDetail` gets an 8th component `features` (nullable; the 7-argument constructor stays and gives null; `withFeatures`); `SourceAdapter.buildingFeatures(payloadJson, title, descriptionText)` default method (null = text only). Every adapter fills the features from its fields, then the title and description, through `source.common.BuildingFeatureExtractor`. Tests: `BuildingFeatureExtractorTest`, `<Source>FeaturesTest` per adapter (fixture values, and the reprocessed payload gives the same), `ContractArchTest` lists the record. | FEAT |
| 2026-12-11 | Schema and lifecycle: **`V3__building_features.sql`** adds `heating` (text[]), `heating_raw`, `heating_evidence`, `insulation`, `insulation_evidence`, `reconstructed`, `reconstruction_year`, `reconstruction_evidence`, `building_condition`, `building_condition_raw`, `energy_class` with CHECK constraints (§5, §5.5). New lifecycle **rule 12** (§3, §3.1): stored when a detail (`Active`, or `Sold` with a detail) is applied; null never overwrites, UNKNOWN fills only a null, field evidence beats text evidence. Tests: `ListingLifecycleIT.Rule12BuildingFeatures`. | FEAT |
| 2026-12-11 | API: **`POST /api/admin/reprocess-details?source=<code>`** (or `source=all`; §3.1) re-reads the building features and the top floor of every listing with a stored detail from `listing_detail.payload` and `description_text`, without HTTP; 200 with counts, 400 for an unknown source. Test: `ReprocessDetailsIT`. | FEAT |
| 2026-12-11 | Implementation change, no signature change: **detail queue, interest set first** (rule 6, §3.1). After MISSING, never-fetched ACTIVE listings whose type has an `interest_profile` row and whose price is at most its maximum or on request come first, houses before flats, newest first; then the rest round-robin as before, then renewals; the cap counts all. Tests: `ListingLifecycleIT.Rule6DetailQueue` (interest tests; the round-robin tests seed the configured profile), `CrawlRunnerIT.theDetailQueueTakesTheInterestSetFirstHousesFirst` (the round-robin runner tests now use prices above the profile). | FEAT |
| 2026-12-11 | View columns: `v_interest_listings` 34–40, `v_watchlist` 42–48 and `v_rpt_listings` (at the end) add `heating, heating_raw, insulation, reconstructed, reconstruction_year, building_condition, energy_class` (§5.2, §5.3, §5.5); existing columns keep their order. Tests: `InterestViewIT`, `WatchlistViewIT` (`FrozenViewColumns` reads the new rows), `BuildingFeatureViewsIT` (all three views, values, tables only). | FEAT |
| 2026-12-11 | Configuration: optional **`SOURCES_<CODE>_REQUEST_CAP`** keys for the five sources (§4.1) map to `tracker.sources.<code>.request-cap` (defaults unchanged), are passed to the scraper container and are commented in `.env.example`, so a one-off backfill can raise one cap without code changes. Test: `TrackerPropertiesBindingTest`. | FEAT |
| 2026-12-11 | Implementation change, no signature change: **collapse guard** (rule 4, §3.1 runner). A FULL or RECONCILE run that rule 4 finds COMPLETE is refused (PARTIAL) when it stored no listing while the partition still has ACTIVE listings (`collapse-empty: …`), or when its `seen` fell by more than `max-drop-pct` and by at least 5 listings compared with the last COMPLETE run of the same source, partition and kind (`collapse-drop: …`). A drop is accepted once the 2 runs right before were refused for it (the new level held for 3 runs). Threshold: `tracker.sources.<code>.collapse-max-drop-pct`, else `tracker.crawl.collapse-max-drop-pct`, else 30 (§4.2; optional yml keys, no environment variable). Before, a site answering "0 inzerátů" with no next page was COMPLETE and marked the whole partition MISSING. `CollapseGuard` (new), `CrawlRunRepository.lastCompleteSeen` / `previousReasons`, `ListingLifecycleService.activeCount`. Tests: `CrawlRunnerIT.aCollapsedSiteTotalDoesNotMarkThePartitionMissing`, `aLargeDropIsRefusedUntilItHoldsForThreeRuns`, `aDropWithinTheThresholdIsComplete`, `aReconcileRunThatSeesNothingReservesNothing`, `theCollapseRuleIsPure`, `theDropThresholdComesFromTheSourceElseTheCrawlKeyElse30`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **bazos unreadable locations** (§1.1 `CrawlResult`, §3.1). A card whose location cell gives neither a PSČ nor an okres label is a parse error, not "outside MSK"; when such cards are more than 1% of the scanned cards the crawl reports `incompleteReason = "unreadable-locations: N of M cards"`. A PSČ that is not on its own line ("Ostrava 702 00", "PSČ 702 00") is still read. Before, a markup change that hid the PSČ gave a COMPLETE FULL run with 0 MSK cards, i.e. every bazos listing MISSING. The collapse guard (above) also covers a large drop of the MSK count. Tests: `BazosCrawlTest.unreadableLocationsAreParseErrorsAndMakeTheCrawlIncomplete`, `aPostcodeOutsideItsOwnLineIsStillRead`, `aFewUnreadableLocationsAreParseErrorsBelowOnePercent`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **seller kind from list cards** (rule 1, §3.1). A list card's seller kind only fills a stored null or UNKNOWN; a detail's known kind replaces any; UNKNOWN never replaces a known one (as before). Before, the kind bazos guesses from the card snippet overwrote the one the detail page gave on every crawl. Test: `ListingLifecycleIT.Rule1AdapterOutputAndDeduplication.aListCardSellerKindOnlyFillsAnUnknownOneADetailOverwrites`. | FIX-B |
| 2026-12-11 | Schema: **`V4__sold_before_tracking_energy_evidence.sql`** (§5, §5.5). New `listing` columns `sold_before_tracking boolean not null default false` and `energy_class_evidence text` (`field`/`text`, set exactly with `energy_class`, CHECK `listing_energy_class_evidence_ck`); CHECK `listing_floor_np_ck` (`floor_np >= 0`). Backfill and repairs: `sold_before_tracking = true` for SOLD_CONFIRMED rows with `removed_at = first_seen_at` and `relist_count = 0` (sold when first seen; the RE/MAX rows that also have no price row); `removed_at = first_seen_at` where it was earlier; `energy_class_evidence = 'text'` for every stored class (reprocessing gives field values back `field`); idnes floors stored negative from ranges ("2.-3. patro" → -2, "4.-5. NP" → -5) are re-read from `listing_detail.payload.params."Podlaží"` as the upper floor (4, 5), other negative floors become null. Test: `V4MigrationIT` (Flyway V1–V3, old rows, then V4). | FIX-B |
| 2026-12-11 | Lifecycle (rules 1, 7, 8): **sold before tracking**. A listing whose first observation is sold (a SOLD list card on a new listing, or a `Sold` / sold `Active` detail of a watched URL no crawl or detail has seen) gets `sold_before_tracking = true`; a relist (rule 8) clears it. Its `removed_at` stays the first sighting (the CHECK needs one). Tests: `ListingLifecycleIT.Rule7DetailResults.aListingFirstSeenSoldIsFlaggedAndLeftOutOfRemovalStatistics`, `aListingSoldAfterWeSawItIsNotFlagged`, `aWatchedUrlWhoseFirstDetailIsSoldIsFlagged`. | FIX-B |
| 2026-12-11 | View columns (§5.1, §5.4, MB's R__50; columns appended at the end, existing ones keep their order): `v_removed_listings` (36th column), `v_rpt_listings` (after `energy_class`) and `v_rpt_listing_points` (after `lon`) end with **`sold_before_tracking boolean`**. For such rows `removed_at`, `days_on_market` (and `days_listed` in `v_rpt_listings`) are null, so removal-date and time-on-market statistics leave them out while the rows stay visible. `days_on_market` is never negative (`greatest(0, …)`) in `v_removed_listings`, `v_rpt_listings`, `v_interest_listings` and `v_watchlist`, and null for sold-before-tracking rows there too (same definition in both frozen views; `v_watchlist.removed_at` stays the raw value). Note for MB: the "Removed listings" card orders by `removed_at desc`, which puts these rows first (nulls first); `nulls last` would keep them at the end. Tests: `CoreViewsIT.daysOnMarketIsNeverNegative`, `aListingSoldBeforeTrackingKeepsItsRowWithoutRemovalDateAndDays`, `soldBeforeTrackingIsTheLastColumnOfTheRemovedAndReportingViews`; `BuildingFeatureViewsIT` (the features now end `v_rpt_listings` before the flag). | FIX-B |
| 2026-12-11 | Lifecycle (rule 7): **removal never before the first sighting**. `removed_at` = the later of the source date and `first_seen_at` (an idnes "inactive since" older than our first visit gave negative days on market). Tests: `ListingLifecycleIT.Rule7DetailResults.anInactiveDateBeforeTheFirstSightingRemovesAtTheFirstSighting` (and the source-date tests now start before the source date). | FIX-B |
| 2026-12-11 | Lifecycle (rule 9): **RECONCILE reserves only listings seen since the latest COMPLETE FULL run** of the partition (`last_seen_at >=` its `started_at`); without such a run it reserves nothing. Before, an ACTIVE listing the full list no longer showed (withdrawn, not yet MISSING, or revived by a detail) became reserved. Tests: `ListingLifecycleIT.Rule9Reconcile.onlyListingsSeenInTheLatestCompleteFullRunBecomeReserved`, `withoutACompleteFullRunNothingBecomesReserved`; `RemaxLifecycleIT` records the COMPLETE FULL run. | FIX-B |
| 2026-12-11 | Contract change (§1.1 `BuildingFeatures`): a 12th component **`Evidence energyClassEvidence`**, required exactly with `energyClass`; `Builder.energyClass(value)` means FIELD, `energyClass(value, evidence)` names it. `BuildingFeatureExtractor` gives TEXT for a class read from the title or description. Rule 12 (§3, §3.1): the energy class follows the evidence rules (a text class never replaces a field class). Tests: `FeatureMergeTest.aTextEnergyClassNeverReplacesAFieldOneAFieldOneReplacesText`, `anEnergyClassNeedsItsEvidence`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **reprocessing recomputes text values from scratch** (§3.1 "Reprocessing stored details", rule 12). Before the reading is merged, every stored value with text evidence (heating, insulation, reconstruction, energy class) is dropped, and so is the reconstruction year (also on a field YES, where it may have come from the text); field values the reading does not give stay. Before, a text year on a field YES ("pozemek 2000 m2") and a text energy class survived any reprocessing. Tests: `FeatureMergeTest` (`reprocessingDropsATextYearOnAFieldYes`, `reprocessingDropsATextEnergyClass`, `reprocessingRecomputesEveryTextValueFromScratch`, `reprocessingKeepsFieldValuesTheReadingDoesNotGive`, `reprocessingKeepsAYearTheReadingGivesAgain`), `ReprocessDetailsIT.reprocessingDropsATextYearOnAFieldYesAndATextEnergyClass`; `ReprocessDetailsIT.aTextValueIsReReadButAFieldValueStays` now expects the unconfirmed year to go. | FIX-B |
| 2026-12-11 | Lifecycle (rule 7): a **negative `floorNp`** from any adapter is ignored (not observed). Test: `ListingLifecycleIT.Rule7DetailResults.aNegativeFloorIsNeverStored`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **building-feature extractor false positives** (§3.1 rule 12, `BuildingFeatureExtractor`). Reconstruction: a negation or need inside the phrase gives NO ("Rekonstrukce nebyla provedena", "… musí být provedena"), a plan or future inside it gives nothing ("Rekonstrukce bude provedena v roce 2027"); "bez" negates only right before a phrase ("Prodám byt bez RK po rekonstrukci" is YES; also for insulation and heating); "Ideální byt po rekonstrukci" is YES ("ideální" no longer cancels a phrase before it); the words after a phrase are read up to a conjunction ("Byt je po rekonstrukci a můžete se nastěhovat" is YES). Reconstruction years: never a number followed by m2/m²/Kč/more digits ("pozemek 2000 m2", "1990 000 Kč"); after or before the phrase only when introduced by "v roce"/"roku"/"r."/"v letech" or (after) right next to it, so "(1975) po rekonstrukci" gives none; of a range the last year ("2015–2018" → 2018); "r." no longer ends a sentence. Insulation: the rest of the clause is read for negation, need, plan and future words ("Zateplení nebylo provedeno" NO, "Zateplení je v plánu" / "… proběhne v příštím roce" nothing). Heating: only adjectives may stand between the words of a gas/electric/district phrase ("plynový sporák a kotel na tuhá paliva" is SOLID_FUEL only), "dálkové ovládání/řízení" is no district heating, "topení na elektřinu" is ELECTRIC. Tests: `BuildingFeatureExtractorTest.r1ReconstructionNegationsPlansAndBez`, `r1ReconstructionYears`, `r1AFieldYesTakesNoYearFromALandArea`, `r1InsulationNegationsAndPlansLaterInTheClause`, `r1HeatingCookersAndRemoteControls`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **idnes floor ranges** (§1.1 `ListingDetail.floorNp`). "2.-3. patro" was read as -2 and "4.-5. NP" as -5; a range now gives its upper floor (a maisonette: 4 and 5 NP), and a floor below 0 ("2. PP") gives null. V4 repairs the stored values from the stored payload. Tests: `IdnesDetailTest.floorAsNp` (new rows). | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **idnes 404** (§1.1 `DetailResult`). A 404 is `NotFound` only with idnes's own error page ("Chyba 404", "Stránka bohužel neexistuje"), else `Error` (like bezrealitky and sreality). Test: `IdnesDetailTest.a404WithoutTheSiteErrorPageIsAnError`. | FIX-B |
| 2026-12-11 | Behaviour change (§1.1 `recognize`, §3.1, PLAN §7a watchlist): **sales only**. `recognize` refuses a URL that names a rental: idnes `/detail/pronajem/…`, bezrealitky `…-nabidka-pronajem-…` / `podnajem`, RE/MAX and bazos slugs with `pronajem` / `pronajmu`. Where the URL does not tell (RE/MAX and bazos without a slug, bezrealitky's bare ID, an idnes ID redirecting to `/detail/pronajem/…`) the detail parse answers `Error("not a sale listing: …")` (`source.common.SaleOffer`): RE/MAX title "Pronájem …" or breadcrumb `/pronajem/`, bazos breadcrumb outside `/prodam/` or title "Pronajmu …", bezrealitky `offerType` other than PRODEJ, idnes final URL. `POST /api/watchlist` answers **422 `not_a_sale_listing`** for both and stores nothing (a bare listing the add created is deleted, else the watch ends); `WatchlistFetcher.Report.notASale`. Tests: `IdnesRecognizeTest.notAnIdnesListing` (rental rows), `IdnesDetailTest.aPageThatTurnsOutToBeARentalIsNotASale`, `BezrealitkyRecognizeTest.notABezrealitkyAdvert` (rental rows; the old row expecting a rental to be recognised is replaced), `BezrealitkyDetailTest.aRentalAdvertIsNotASale`, `RemaxRecognizeTest.otherUrlsAreNotRecognised`, `RemaxDetailTest.aRentalPageIsNotASale`, `BazosRecognizeTest.otherUrlsAreNotRecognised`, `BazosDetailTest.aRentalAdIsNotASale`, `WatchlistControllerIT.aRentalUrlIs422AndNothingIsStored`, `aPageThatIsNoSaleIs422AndNothingIsStored`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **bezrealitky list guard** checks the list query's `offerType` (PRODEJ) and `regionId` (497 = MSK) besides the estate type; a mismatch stops the crawl incomplete (`unexpected-list [BYT] [PRONAJEM] region 497: …`) with a parse error. Test: `BezrealitkyCrawlTest.aRentalOrAnotherRegionsListIsRejected`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **one bad RE/MAX card** (§1.1 `CrawlResult.itemsScanned`). A card whose detail URL gives its ID but whose body fails to parse is counted as scanned (its parse error was already counted), so the unique-count check no longer keeps the partition PARTIAL for good; it is not sent to the sink (a COMPLETE run may mark it MISSING, and the MISSING-first detail queue checks it). Test: `RemaxCrawlTest.aCardThatFailsToParseIsScannedAndCountedAsAParseError`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **RE/MAX own badges** are read only from `div.pd-base-info div.tags.mb-4`; the fallback to the first `div.tags.mb-4` of the page (possibly a related listing's card with "Prodáno") is gone. Fixture tests unchanged and green. Test: `RemaxDetailTest.withoutItsOwnBadgeBlockARelatedSoldCardDoesNotCount`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **sreality price units**. Only a price with `price_unit_cb` 1 ("za nemovitost") or without a unit is a price; another unit ("za m²", "za měsíc") gives no price but `Price.onRequest("65 000 Kč za m²")` (the note says what was shown). Test: `SrealityFieldsTest.onlyAPriceForTheWholePropertyIsAPrice`. | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **`PriceParser.amount`** takes the first amount of the text; a "mil." amount wins only when it comes first ("3 010 000 Kč (sleva 0,5 mil.)" is 2,990,000, not 500,000). Test: `SourceCommonTest.PriceParserTest.numbersAreReadAsDigits` (new rows). | FIX-B |
| 2026-12-11 | Implementation change, no signature change: **`PiiRedactor` redacts personal names** (R2 item 1). After a contact cue (makléř/ka, "Váš makléř", kontaktujte, (za)volejte, "Jmenuji se", "kontaktní osoba", prodávající, majitel/ka, (v) zastoupení, "S pozdravem", "S úctou", "obraťte se na", "informace podá", pan/paní, slečna), one to three capitalised words with optional titles (Ing., Mgr., Bc., JUDr., MUDr., PhDr., RNDr., Ph.D., DiS., …) become `[jméno]`; the cue stays. Also a given name (new shared list `privacy.CzechGivenNames`, male/female) followed by a capitalised surname; a female given name only before a surname ending in "á" (genitive street names such as "Jana Palacha", "Petra Bezruče", "Marie Majerové" stay), and not after ulice/ul./náměstí/nám./třída/nábřeží/sv./… or before a house number. Applied wherever `redact` was (title, description, payload strings, feature raw values). Tests: `PiiRedactorTest.Names` (invented names; positive and street/place negatives). | FIX-A |
| 2026-12-11 | Implementation change: **`PiiRedactor` blind spots and limits** (R2 item 3). Phones: +420/+421/00420/(+420) in any grouping ("+420 603 12 34 56"), en/em dash and minus separators, 3-4-2 ("603 1234 56"), a number right after "tel."/"mobil:" ("tel.777123456"). E-mails: "(at)", "[at]", "{at}", "(zavináč)", " zavináč ", "(dot)", "[dot]", " tečka ". E-mails are found in linear time (anchor on the @, bounded local part and domain); the old regex took ~15 s on 32k "a.a.a…". **Text is cut to 20,000 characters** (ending "…") by `redact`/`redactContacts`; redacting twice changes nothing. New `redactContacts(text)` (phones and e-mails only) is used for `locality_text`, so street names survive. New `redactUrl(url[, id])`: a path segment with a phone or e-mail becomes `x` (extension and a leading ID kept: `/inzerat/<id>/x.php`, `<id>-x`); ID segments (digits, long hex) stay; a query with an e-mail is dropped. The lifecycle stores `redactUrl(url, externalId)` for crawl and detail URLs; the watchlist stores `redactUrl(canonicalUrl, externalId)`. All old `PrivacyTest` cases unchanged and green. Tests: `PiiRedactorTest.PhonesAndEmails`, `.LinearTimeAndCap`, `.Urls`. | FIX-A |
| 2026-12-11 | API: **`POST /api/admin/redact-stored`** (`AdminPrivacyController`, service `privacy.StoredDataRedactor`) re-applies the redactor to stored `listing.title`, `url`, `locality_text` (contacts only), `heating_raw`, `building_condition_raw`, `listing_detail.description_text` and every string of `listing_detail.payload`. 200 with `{listings, titles, urls, localities, rawValues, details, descriptions, payloads, skipped, errors}`, 409 while a pass runs, 401 without the token. Pages by id, writes only changed rows with compare-and-set on the values read (`skipped` = changed concurrently), no HTTP request, no `crawl_run` row; a second call changes nothing (R2 item 2). Test: `RedactStoredIT`. | FIX-A |
| 2026-12-11 | Contract change, compatible (§1.2, §2): **403/429 cooldown** (R2 item 8). After a 403 or 429 (also on robots.txt) `DefaultPoliteHttpClient` leaves the host alone until `Retry-After` (seconds or HTTP date, clamped to 1 min–7 days), else for 6 h (`DEFAULT_BLOCK_COOLDOWN`). Any request to it from any session (crawl runs, watchlist refresher, admin calls, the next cron run) throws `SourceBlockedException` with the original status **before any I/O** (not counted against the cap). In memory: a restart forgets it. Logged at WARN when it starts and per refused request, at INFO when it ends. New: `SourceBlockedException(host, status, uri, blockedUntil)` + `blockedUntil()` (the 3-argument constructor stays), `DefaultPoliteHttpClient.blockedUntil(host)`, constructor `(settings, policy, robots, Clock)`; `HttpClientConfiguration` passes the Clock bean. Tests: `HostCooldownTest`; `PoliteHttpClientTest.a429Or403ThrowsSourceBlockedAtOnce` adapted. | FIX-A |
| 2026-12-11 | Implementation change (§2 "Pacing"): **pacing keyed by the lower-case host name** instead of `scheme://host:port` (R2 item 10), so an http → https hop (or another port) of the same host gets the gap. The robots `Crawl-delay` used is the largest of the host's cached origins (`RobotsGuard.crawlDelayOfHost`). robots.txt itself is still cached per origin. Tests: `HostCooldownTest.thePaceKeyIsTheLowerCaseHostName`, `.twoOriginsOfOneHostShareTheGap`. | FIX-A |
| 2026-12-11 | Implementation change (§3.1 "Sink errors", "Runner"): **a database outage ends the run** (R2 item 9). `RunSink` aborts after 5 store failures in a row (`MAX_CONSECUTIVE_STORE_FAILURES`; DataAccessException, TransactionException, IllegalStateException): it throws `RunSink.StoreFailedException`, also for every later summary, without touching the DB. The partition ends FAILED with `incomplete_reason = 'store-failed: database unavailable'` and `error_message = 'store-failed: 5 consecutive database errors, last: <Exception>'`, even if the adapter swallows the exception; later partitions are FAILED "skipped: the database failed earlier in this run" and the detail queue is skipped. The detail run stops the same way after 5 failures to apply a detail in a row. Fewer than 5 in a row stays PARTIAL `sink-errors: N` as before. `decide()` unchanged. Tests: `CrawlRunnerStoreFailureIT` (outage simulated with a trigger). | FIX-A |
| 2026-12-11 | Implementation change (§3.1 "Runner"): **no `crawl_run` stays RUNNING** when an `Error` escapes an adapter (R2 item 9). The partition and detail runs finish their row in a `finally` block as FAILED `aborted: <throwable>`; `execute` catches `Error` too; `safeFinish` uses the new `CrawlRunRepository.finishIfRunning` (never overwrites a final status). The Error is rethrown (the run's future completes exceptionally). Tests: `CrawlRunnerStoreFailureIT.anErrorInACrawlLeavesNoRunRunning`, `.anErrorInTheDetailQueueLeavesNoRunRunning`. | FIX-A |
| 2026-12-11 | ArchUnit (§1.1 "SourceAdapter"): **only `crawl.http` does network I/O** (R2 item 11). `CrawlArchitectureTest.adaptersDoNoNetworkIo`: `..source..` must not call `Jsoup.connect`, `Jsoup.parse(URL, int)`, `URL#openConnection/openStream/getContent`, nor depend on `java.net.http`, `URLConnection`/`HttpURLConnection`, `Socket`, `org.jsoup.Connection`, Apache HttpClient, Spring HTTP clients, okhttp. Self-test with `source/archviolation/NetworkingAdapter` (test sources). | FIX-A |
| 2026-12-11 | Configuration (§4.1, §4.2): **secrets** (R2 item 5). `StartupSecretsCheck` rejects blank, `change-me` and values under 16 characters for `TRACKER_API_TOKEN` and `TRACKER_HASH_SALT`; new `DatabasePasswordCheck` does the same for the DB password (`TRACKER_APP_PASSWORD`) when the JDBC connection details are created. `tracker.secrets.min-length` (default 16, not env-mapped) is lowered to 1 only in `application-test.yml`. New `tools/check_env_secrets.py [--env .env]` (stdlib, `python -I`) checks all nine secrets (also `TRACKER_BACKUP_PASSWORD`): missing, blank, placeholder, < 16 characters, `$`, reused; never prints a value; fails on `.env.example`. Tests: `StartupSecretsCheckTest`. | FIX-A |
| 2026-12-11 | Configuration + compose (§4.1, §5 "Rules for views", §6): **non-superuser roles** (R2 item 4). `db/init/roles.bash` (run by `db/init/01-init.sh` on a fresh volume and by `db/migrate-roles.sh` on an existing one; idempotent) creates `tracker_app` (owns all tracker objects incl. `flyway_schema_history`; app + Flyway), `tracker_ro` (read-only; default privileges now `FOR ROLE tracker_app`), `metabase_app` (owns database `metabase` and its objects), `tracker_backup` (read-only, `pg_read_all_data`; the backup dumps both DBs without superuser rights), and creates the postgis extension as the superuser (Flyway V1's `create extension if not exists` is then a no-op). `application.yml`: `spring.datasource.username: tracker_app`, `password: ${TRACKER_APP_PASSWORD:}` (POSTGRES_USER/POSTGRES_PASSWORD no longer read by the app). Compose: scraper gets `TRACKER_APP_PASSWORD`, Metabase `MB_DB_USER: metabase_app` / `METABASE_DB_PASSWORD`, backup `PGUSER: tracker_backup` / `TRACKER_BACKUP_PASSWORD`; db gets the four role passwords and mounts `./db` at `/tracker-db`. New keys: `TRACKER_APP_PASSWORD`, `METABASE_DB_PASSWORD`, `TRACKER_BACKUP_PASSWORD`. Tests: `DbRolesIT` (fresh volume; existing superuser install moved with an open session; later migration as tracker_app; tracker_ro reads new views; metabase_app writes; tracker_backup dumps). Also verified end to end on a throwaway compose project with real Metabase (provisioning as metabase_app/tracker_ro). | FIX-A |
| 2026-12-11 | Compose (§4.1): **`DB_BIND_ADDRESS`** (default 127.0.0.1) binds the Postgres port separately from `BIND_ADDRESS` (R2 item 6). **`COMPOSE_PROJECT_NAME`** (optional, commented in `.env.example`) overrides the project name (`name: ${COMPOSE_PROJECT_NAME:-property-tracker}`) so another checkout cannot take over the live stack (R2 item 13). | FIX-A |
| 2026-12-11 | Ops: **backup** (R2 item 7). `backup.sh` dumps at once when a round is due (no complete dump since the last `BACKUP_TIME`, or none), retries a failed round every `BACKUP_RETRY_SECONDS` (3600) until it succeeds, and has `--check` (every DB has a dump < `BACKUP_MAX_AGE_HOURS` = 26 h) and `--due`; `BACKUP_DIR` overridable; umask 077 and retention-only-after-a-full-round kept. Compose healthcheck `backup.sh --check` (5 min interval, 15 min start period). The scraper `depends_on: backup` so `up -d scraper` starts it. Tests: `backup/backup_test.sh` (fake pg_dump) via `BackupScriptIT`; real dumps as tracker_backup in `DbRolesIT`. | FIX-A |
| 2026-12-11 | Configuration (§4.1): **`CRAWL_DAILY_CRON` default `0 30 3 * * *`** (was `0 30 2 * * *`, R2 item 12): in Europe/Prague 02:30 did not fire on 2027-03-28 and fired twice on 2027-10-31. Tests: `ScheduleDstTest` (once on both days; the four-hourly crons six times; the old value 0 and 2 times), `TrackerPropertiesBindingTest`. | FIX-A |
| 2026-12-11 | Docs: new `docs/DEPLOY.md` (server checklist: bind addresses, Metabase provisioning right after the first start, role migration, backups and health, Postgres minor-version bump, secrets, cron/time zone, traffic policy). `gradle-wrapper.properties` has **no** `distributionSha256Sum`: the cached 9.9.3 distribution zip was already deleted after unpacking, and no network was allowed to fetch the published checksum (R2 item 13, open). | FIX-A |
| 2026-12-11 | Merge (`p1/fixes`): FIX-B, then FIX-A merged onto `phase-1` 0093939; the rows above are their changelogs (`docs/changelog-fix-b.md`, `docs/changelog-fix-a.md`, now removed), and the sections they named are updated in place (§1.1, §1.2, §2, §3, §3.1, §4.1, §4.2, §5, §5.1, §5.3–§5.5, §6). One conflict, `CrawlRunner` (partition decision): a sink that aborted gives FAILED `store-failed` (FIX-A) and the collapse guard, which reads the database, is not asked; otherwise rule 4 and then `CollapseGuard` (FIX-B). `ListingLifecycleService` and `WatchlistService` merged cleanly: crawl, detail and watchlist URLs go through `redactUrl` (FIX-A) next to the seller-kind, `removed_at`, sold-before-tracking, negative-floor and 422 `not_a_sale_listing` changes (FIX-B). §3.1 "Redaction and reprocessing together": run `redact-stored`, then `reprocess-details?source=all`. Test: `RedactAndReprocessIT` (both endpoints on one seeded listing, in both orders; idempotent; no HTTP, no `crawl_run`). | FIX |
| 2026-12-11 | Metabase: the "Removed: removed listings" card sorts `removed_at desc nulls last` (FIX-B's note), so listings sold before tracking (null `removed_at`) come last; the dashboard note says why they have no removal date. Takes effect on re-provisioning. | FIX |
| 2026-12-11 | Schema and contract change (§1.1 `BuildingFeatures.Heating`, §5, §5.5): **`CENTRAL`**, central heating whose fuel is not known. **`V5__heating_central.sql`** replaces `listing_heating_ck` with one that allows `CENTRAL` (runs as `tracker_app`). bezrealitky `heating=CENTRAL` (stored as OTHER before) and text such as "ústřední topení" / "centrální vytápění" / "Vytápění je ústřední" without a fuel give CENTRAL; with a fuel or source named it is that ("ústřední plynové" GAS, "ústřední - elektrické" ELECTRIC, "ústřední dálkové" DISTRICT), and CENTRAL never stands next to one. A field that says only CENTRAL takes the categories the description names, evidence `field`, raw value "CENTRAL, <phrases>" (bezrealitky "CENTRAL" + "dálkové vytápění" → DISTRICT). "ústřední - jiné" stays OTHER. Metabase: the Explore heating filter offers CENTRAL, `verify.py` runs it. Tests: `BuildingFeatureExtractorTest.fixCCentralHeatingInText`, `fixCCentralHeatingInAField`, `fixCAFieldThatSaysOnlyCentralTakesTheSourceTheTextNames`, `r1HeatingCookersAndRemoteControls` ("Plynový sporák, ústřední topení" is now CENTRAL), `FeatureMergeTest.reprocessingReplacesAFieldOtherByCentralOrItsSource`, `ReprocessDetailsIT.bezrealitkyCentralHeatingIsCentralOrTheSourceTheTextNames`. | FIX-C |
| 2026-12-11 | Implementation change, no signature change: **extractor misfires seen in live data** (rule 12, `BuildingFeatureExtractor`). (1) A phrase about **another object** counts for nothing: its head after it ("zateplená hospodářská budova", "zrekonstruovaný aquapark", "rekonstrukce náměstí"; outbuildings, public places, the area, the neighbours' houses), its subject before it in the nominative and not after a preposition ("lokalita prochází rozsáhlou rekonstrukcí", "garáž je zateplená"; "dům v klidné lokalitě po rekonstrukci", "dům s garáží po rekonstrukci" and "dům i garáž …" still count), or a **financing** context in its clause ("úvěr", "hypotéka", "půjčka", "financování", "náklady na"). An **ongoing** reconstruction ("prochází kompletní rekonstrukcí", "rekonstrukce probíhá") and a possibility ("jak by mohl vypadat po rekonstrukci") count for nothing; "čeká" before a participle is no need ("na vás čeká zrekonstruovaný byt" is YES). (2) A **construction year** is never the reconstruction year: a year governed by postaven/postavený/vystavěn/výstavba/kolaudace/zkolaudován/"z roku"/"rok výstavby" (before it in its clause, or "v roce 1930 postavený") is skipped, unless the phrase says it happened then ("zkolaudován v roce 2015, kdy prošel rekonstrukcí"); "prošel několika rekonstrukcemi" stays YES without a year. (3) **A "no" about the whole property beats a limited "yes"**: a "no" whose subject is the property ("Dům není zateplený", "Byt nebyl rekonstruován", "Byt je v původním stavu", "Stav objektu: před rekonstrukcí", "nezateplená fasáda") against a "yes" limited by pouze/jen/částečně/drobná or about a part (místnost, strop, půda, koupelna, střecha, balkony, …) gives **NO**; against an unlimited "yes" the text contradicts itself and gives **UNKNOWN** (choice: a property described as not insulated/original should not show YES, and an outright contradiction is not resolved either way). A "no" about a part or the rest ("zbytek bytu v původním stavu", "chodby domu …", "střecha domu není zateplená") still loses to any "yes", as before. Tests: `BuildingFeatureExtractorTest.fixCInsulationOfAnotherObjectDoesNotCount`, `fixCReconstructionOfAnotherObjectDoesNotCount`, `fixCAConstructionYearIsNoReconstructionYear`, `fixCAWholeNoBeatsALimitedYesForInsulation`, `fixCAWholeNoBeatsALimitedYesForReconstruction`; `FeatureMergeTest.reprocessingDropsARejectedTextYesAndAConstructionYear`, `reprocessingDropsAYesAboutAnotherObjectAndAPartialYes`. | FIX-C |
| 2026-12-11 | Implementation change, no signature change: **reconstruction years in more forms** (re-review MAJOR 1, MINOR 16). FIX-B accepted a year only after "v roce"/"roku"/"r."/"v letech", and the reprocessing dropped the years it no longer read . A year is now also introduced by a month ("v říjnu 2026", "V březnu 2026 prošel …", "dokončenou v listopadu 2026"), a season ("v létě 2023"), "MM/YYYY" ("10/2025"), "rok 2019", "mezi lety", "na přelomu let", "dokončen/á/é … 2026"; a range with "až", "a" or "do" ("V letech 2012 až 2015", "Mezi lety 2022 a 2025", "2 000 - 2004") gives its last year. The window around a phrase is 45 characters (was 30); after a comma only a short tail or a relative clause ("…, která proběhla v roce 2020") counts, not another clause ("…, horní patro bylo upraveno v roce 2016"). Areas and prices stay rejected. "dálkový rozvod / zdroj / dodávka tepla" is DISTRICT again. Tests: `BuildingFeatureExtractorTest.fixCReconstructionYearsInMoreForms`, `fixCCentralHeatingInText` ("Dálkový rozvod tepla"). | FIX-C |
| 2026-12-11 | Implementation change, no signature change: **`PiiRedactor` names** (task item 5; re-review MAJOR 3, MAJOR 5). (a) The name after a cue must be on the cue's line: only spaces (also thin and non-breaking), ":", "," or a dash in between, never a line break or a full stop; after a strong cue a name may stand on the next line when it is all that line holds (a signature "Vaše makléřka\nIng. … …"). (b) **Weak cues** ("kontakt", "majitel…", "prodávající…", "zastoupení") need a title, a known given name or two capitalised words ending in an "-ová" surname. (c) **Never a name:** sentence starts and listing words (Rádi, Ráda, Rád, Vám, Těšíme, Děkujeme, Prosím, Nabízíme, Prodej, Cena, Tato, Počet, Evidenční, Neplatíte, numerals, … checked with diacritics, so a surname "Rada" stays a name), feature and listing vocabulary by word start (Rekonstrukce, Zateplený, Elektrické, Plynové, Vytápění, Makléře, Majitel, …), and towns of the region that are no surnames (Hlučín, Bílovec, Vítkov, Petřvald, …); also the given name of a given-name pair. (d) **Surnames survive no longer:** up to five name words, an initial between them ("Petr St. …"), a given name that is also vocabulary between two names ("Tomáš Max …"), 4+ spaces or a thin space between them; name words right after a placeholder on its line ("[jméno] …", left by an earlier redaction) are redacted too; given-name pairs stay on one line. (e) **Handles** ("@jana.ukazkova.reality") become `[jméno]`. Feature words survive redaction, and the extractor reads redacted text (rule 12), so fetch and reprocessing read the same. Stored text that was over-redacted cannot be restored from the database (re-fetch needed). Tests: `PiiRedactorTest.FixC` (`ordinaryWordsAfterACueStay`, `namesAreRedacted`, `thinAndNonBreakingSpacesAreSpacesInANameButALineBreakIsNot`), `BuildingFeatureExtractorTest.fixCRedactionLeavesFeatureWords`, `fixCTheFetchedAndTheStoredTextReadTheSame`; all earlier name tests unchanged and green. | FIX-C |
| 2026-12-11 | Implementation change, no signature change: **`PiiRedactor` phones and linear time** (re-review MAJOR 4, MINOR 11, MINOR 12). A national number followed by more digits is a phone after a phone cue in the 32 characters before it (tel, telefon, mobil, gsm, (za)volejte, kontakt, číslo, …: "Volejte 603 123 456 7 dní v týdnu", "Mobil 603 123 456 24 hodin denně") or when the digits form another complete number ("603 123 456 777 654 321", "603 123 456 - 777 654 321", "603123456 777654321"; both are redacted, in up to three passes); else it stays part of a longer number or an amount. A number after "tel."/"mobil" and a +420 number no longer need to end there. The 3-2-2-2 grouping needs every gap ("INS 23456/2023", a file number, stays). The spelled-out "zavináč"/"tečka" after a run of whitespace is matched once per run (20,000 spaces took about 3 s per field). Tests: `PiiRedactorTest.FixC.aPhoneFollowedByMoreDigitsIsRedacted`, `fileNumbersAndAmountsStay`, `aLongWhitespaceRunIsLinear`. | FIX-C |
| 2026-12-11 | Deploy (FIX-C): `p1/fix-c` merged into `phase-1`; Flyway applied V5 as `tracker_app`; `redact-stored` and `reprocess-details?source=all` run, second runs changed 0; Metabase re-provisioned, `verify.py` completed. | FIX-C |
| 2026-12-11 | Behaviour change (§1.1 `recognize`, §3.1 watchlist): **only a leading offer segment marks a rental in a URL** (re-review item 1). `namesRental` looked at the whole slug, so bazos sales titled "Prodej bytu …" under a `pronajem-bytu-…` slug and slugs such as `…-vhodny-k-pronajmu`, `…-moznost-pronajmu` or a locality `…-rent` were refused with 422. Now idnes refuses only `/detail/pronajem|podnajem/…` (the segment after `/detail/`, also for the final URL of a redirect; `IdnesFields.offerSegment`), bezrealitky only a slug starting `nabidka-pronajem` / `nabidka-podnajem` (`SaleOffer.slugNamesRentalOffer`); bazos and RE/MAX never decide from the slug, their detail page does (breadcrumb, title; RE/MAX breadcrumbs through `SaleOffer.pathNamesRentalOffer`, so the listing's own slug in a breadcrumb does not count). The watchlist's 422 `not_a_sale_listing` for an unrecognised URL of a known host uses `pathNamesRentalOffer` too. `namesRental` stays for the first word of a title only. Tests: `SourceCommonTest.SaleOfferTest`, `BazosRecognizeTest.theSlugNeverDecidesTheOffer`, `RemaxRecognizeTest.theSlugNeverDecidesTheOffer`, `IdnesRecognizeTest.aRentalWordOutsideTheOfferSegmentIsASale`, `BezrealitkyRecognizeTest.aRentalWordAfterASaleOfferIsASale`, `BazosDetailTest.aSaleUnderARentalSlugIsActive`, `RemaxDetailTest.aSaleUnderARentalSlugIsActive`, `WatchlistControllerIT.aBazosSaleUnderARentalSlugIsWatchedTheRentalPageIsRefused` (the rental rows of the recognize tests for bazos and RE/MAX moved there). | FIX-D |
| 2026-12-11 | Implementation change, no signature change: **RE/MAX 404** (§1.1 `DetailResult`, re-review item 8). A 404 is `NotFound` only with RE/MAX's own not-found page (`.error-page__title` and "Stránka nebyla nalezena" / "Kód chyby: 404", fixture `detail-gap-900109`), else `Error` (like idnes and bezrealitky). A stored URL whose slug the redactor replaced (`redactUrl` slug `x`) is fetched without a slug (`/reality/detail/<id>/`, which the site redirects to the listing), so a 404 for the made-up slug cannot remove a listing. Tests: `RemaxDetailTest.anUnknownIdIsNotFound404`, `a404WithoutTheRemaxNotFoundPageIsAnError`, `aRedactedSlugIsFetchedWithoutASlug`; `anUnexpectedPageIsAnError` uses another slug. | FIX-D |
| 2026-12-11 | Implementation change, no signature change (§2 "Status handling", §2.1): **the cooldown no longer leaks a request** (re-review item 4). It was checked before the pacing queue, and a 403/429 was recorded after the host's slot was released, so a session already waiting for the slot sent one more request after another session's 403/429. Now `DefaultPoliteHttpClient` checks the cooldown again inside the slot right before the I/O, counts the request only there (a refused one is not counted against the cap), and records a 403/429 before the slot is released (robots.txt too). A `Retry-After` of 13 or more digits gives the 7-day maximum instead of the 6-hour default. Tests: `HostCooldownTest.aSessionWaitingForTheSlotSendsNothingAfterAnotherSessionsBlock`, `theCooldownIsClamped` (new rows); both fail on the old code. | FIX-D |
| 2026-12-11 | Implementation change, no signature change: **collapse guard confirmations and parse errors** (rule 4, §3.1 runner; re-review item 3). (1) An empty partition (`collapse-empty`) is accepted like a drop, once the 2 runs right before were refused for it: a partition that really emptied is no longer PARTIAL for good. (2) The confirming runs must be at the same level: the `seen` of the 2 refused runs and of this run within 10% of the largest (`CollapseGuard.CONFIRM_TOLERANCE_PCT`), or at most 1 listing apart; 100 → 60 → 60 → 3 is refused at 3 and needs 3 → 3 → 3. `CrawlRunRepository.previousRuns` (was `previousReasons`) returns `incomplete_reason` and `seen`. (3) A run with more than 1% parse errors of the scanned cards is PARTIAL `parse-errors: N of M cards (max 1.0%)` for every source (`CrawlRunner.MAX_PARSE_ERROR_PCT`; bazos already refused unreadable locations), because RE/MAX counts a card whose body failed as scanned (FIX-B) and a COMPLETE run would mark it MISSING. Tests: `CrawlRunnerIT.onlyRunsAtTheSameLevelConfirmACollapse`, `anEmptyPartitionIsAcceptedOnceItHeldForThreeRuns`, `anEmptyPartitionRefusedThreeTimesInARowMarksItsListingsMissing`, `aDropIsNotConfirmedByRunsAtAnotherLevel`, `moreThanOnePercentParseErrorsIsPartial`, `aFullRunWithTooManyParseErrorsMarksNothingMissing`; `theCollapseRuleIsPure` reads `PreviousRun`s; `completeRunWritesEveryCounter` now has 2 parse errors of 249 cards. | FIX-D |
| 2026-12-11 | Lifecycle (rule 7) and schema: **removal never before the last sighting** (re-review item 5). `removed_at` = the later of the source date and `last_seen_at` (was `first_seen_at`): an idnes "inactive since" older than the last crawl that still listed the listing gave a removal before a sighting (live: 15 REMOVED rows). `missing_since` and now are always later. **`V6__not_sale_and_removal_repairs.sql`** repairs REMOVED rows with `removed_at < last_seen_at` (`removed_at = last_seen_at`, `expired` when `expires_at <= last_seen_at`); SOLD_CONFIRMED rows keep their date (a sold card is seen after the sale). Idempotent. Tests: `ListingLifecycleIT.Rule7DetailResults.aSourceDateBeforeTheLastSightingRemovesAtTheLastSighting`, `V6MigrationIT` (`aRemovalBeforeTheLastSightingMovesToTheLastSighting`, `theEvidenceBecomesExpiredWhenItExpiredByTheNewDate`, `otherRemovalDatesStay`, `runningTheScriptAgainChangesNothing`). | FIX-D |
| 2026-12-11 | Lifecycle (rule 7), Metabase: **gone before tracking** (re-review item 6). `sold_before_tracking` now also flags a watched URL whose first observation is `Inactive` or `NotFound` (REMOVED, never on the market while tracked), and a failed first fetch (`Error`) no longer counts as an observation (`neverObserved` = no `partition_key` and no `detail_fetched_at`), so the first real answer still flags it. V6 flags existing REMOVED watchlist-only rows without a `listing_detail` row (an `Active` detail always stores one). The column keeps its name; its comment says "sold, inactive or not found". Metabase (takes effect on re-provisioning): "Removed: by district and type" and "Market: new listings per day" leave flagged rows out (they counted the 55 RE/MAX rows sold before tracking); the Removed note says so. Tests: `ListingLifecycleIT.Rule7DetailResults.aWatchedUrlWhoseFirstDetailIsGoneIsFlagged`, `aWatchedUrlWhoseFirstFetchFailedIsFlaggedByItsFirstAnswer`, `aWatchedUrlGoneAfterAnActiveDetailIsNotFlagged`, `V6MigrationIT.aWatchedUrlGoneAtItsFirstObservationIsFlagged`. | FIX-D |
| 2026-12-11 | Lifecycle (rules 6, 7), schema, view row filter (§5.2): **a page that is no sale is recorded** (re-review item 7). A `SaleOffer.notASale` result was an `Error`, so a crawled rental never got `detail_fetched_at` and was fetched again on every detail run (live: bazos 4995). Now it sets `detail_fetched_at` and `last_detail_status = 'NOT_SALE'` (V6 extends `listing_last_detail_status_ck`); otherwise it is like an `Error` (no state change; `absent_2_runs` for a listing MISSING after 2 complete runs). The renewal tier of the detail queue skips NOT_SALE, `v_interest_listings` leaves it out (columns unchanged), a DETAIL run does not count it as an error, and the watchlist still deletes a bare watchlist-only listing whose page is no sale (`deleteUnobservedWatchOnly` accepts NOT_SALE). Tests: `ListingLifecycleIT.Rule6DetailQueue.aListingWhosePageIsNoSaleIsNotQueuedAgain`, `Rule7DetailResults.aPageThatIsNoSaleIsRecordedAsNotSale`, `V6MigrationIT.notSaleIsADetailStatusNow`, `WatchlistControllerIT.aPageThatIsNoSaleIs422AndNothingIsStored` (unchanged, green). | FIX-D |
| 2026-12-11 | Ops: **backup retries, DST, leftovers and large objects** (re-review item 2). `backup.sh`: (1) a database whose dump failed is retried alone every `BACKUP_RETRY_SECONDS` (the others are not dumped again) until it succeeds or the next daily round, and retention runs per database right after its own successful dump, so one database failing for good no longer blocks the other's retention; (2) DST-safe schedule: `BACKUP_TIME` on a day where the clock change skips it (02:30 on 2027-03-28 in Prague; GNU date refuses it, and the old loop then dumped without pause and could fill the disk) runs one hour later that day, a daily round runs only when one is due, and every wait is at least `BACKUP_MIN_SLEEP_SECONDS` (60); new `--next`; (3) `.partial` files of interrupted dumps are deleted (all at start, else when untouched for an hour), and a TERM during a dump ends pg_dump at once and deletes its `.partial` (pg_dump runs in the background and is waited for). `db/init/roles.bash`: `alter role tracker_backup set lo_compat_privileges = on` — `pg_read_all_data` does not cover large objects and PostgreSQL 17 has no default privileges for them, so a dump of a database with a large object owned by `metabase_app` (or `tracker_app`) failed; the setting is superuser-only, applies to the backup role's sessions only, and covers large objects only. Existing installs: run `db/migrate-roles.sh` once (DEPLOY.md §5). DEPLOY.md §5 also says how a future migration that needs an extension is done (the superuser creates it before the deploy; `tracker_app` cannot). Tests: `backup/backup_test.sh` via `BackupScriptIT` (48 checks: retry only the failed database, per-database retention, leftover partials, TERM during a dump, DST next runs with a fake clock for 2027-03-27/28 and 2027-10-31, the re-review's loop case, no second round after an early wake-up, minimum wait), `DbRolesIT` (both ways now dump a large object of `metabase_app` and of `tracker_app` as `tracker_backup`; fails without the role setting). | FIX-D |
| 2026-12-11 | Schema and views (P2-A): **properties**. `V7__property.sql` (§5, §5.6) adds `property`, `property_match` and `listing.property_id` / `relisted_at` / `relisted_as_listing_id` with three indexes; it changes no data. `R__60_property.sql` creates `v_property` (the frozen columns, §5.6) and `v_interest_properties` (§5.6). Appended columns `property_id bigint, relisted boolean` (existing columns keep their order): `v_interest_listings` 41–42 (§5.2), `v_watchlist` 49–50 (§5.3), `v_removed_listings` 37–38 (§5.4), MB's `v_rpt_listings` after `sold_before_tracking` (§5.5). Metabase needs a schema sync. Tests: `PropertyViewsIT`; `InterestViewIT`, `WatchlistViewIT`, `CoreViewsIT`, `BuildingFeatureViewsIT` (`FrozenViewColumns.PROPERTY`, `withProperty`, `withoutProperty`). | P2-A |
| 2026-12-11 | Matching and relists (P2-A; §3.1, §4.2, §5.6): package `cz.propertytracker.property`. Rules `AGENCY_REF`, `GPS_AREA`, `GPS_APPROX_PRICE`, `CITY_AREA` (+ `ANCHOR`) with evidence and confidence; conflicts, chaining guard, ambiguity, stable property ids; relist window 60 d / grace 3 d, a source's first crawl counts as pre-existing. Settings `tracker.property.*` (defaults in `PropertyMatchingProperties`; nothing in `application.yml` or `.env`). Runs: after every crawl (`CrawlRunner.execute`, `ObjectProvider` injection), after a watchlist add (`WatchlistService.add`) and `POST /api/admin/match-properties[?full=true]` (`AdminPropertyController`); one transaction under an advisory lock, only changed rows written, never throws from a hook. Tests: `AgencyKeysTest`, `MatchRulesTest`, `PropertyGrouperTest`, `RelistDetectorTest`, `PropertyMatchingIT`, `WatchlistPropertyHookIT`, `PropertyPerformanceIT`. | P2-A |
| 2026-12-11 | MCP server (P2-D; §4.2, §4.3): dependency `io.modelcontextprotocol.sdk:mcp:2.2.1` (`mcp-core` + `mcp-json-jackson3`; brings `reactor-core` 3.9.0 and `json-schema-validator` 3.0.8) in `build.gradle.kts`. `/mcp`: the SDK's stateless streamable-HTTP servlet transport, outside the `DispatcherServlet`, with the tools `add_to_watchlist` (`added_via = 'claude-session'`), `list_watchlist`, `remove_from_watchlist`, `search_listings`, `get_listing`, `get_property`; the tools check their arguments themselves (the SDK's schema validation is off); Origin guard `tracker.mcp.allowed-origins`. Tests: `McpProtocolIT`, `McpWatchlistToolsIT`, `McpListingToolsIT`. | P2-D |
| 2026-12-11 | Selective re-fetch (P2-D; §3.1): `POST /api/admin/refetch-details` (≤ 50 explicit ids, through the polite client and the lifecycle) and `GET /api/admin/refetch-candidates?reason=redaction-damage`; new `CrawlRunner.whileHolding(sources, work)` (per-source lock, 409 both ways); one `crawl_run` of kind DETAIL with `mode` null per source; no migration. Tests: `RefetchDetailsIT` (own context, real pacing), `RefetchCandidatesTest`. | P2-D |
| 2026-12-11 | Web UI (P2-C; §4.3): `/`, `/property/{id}` (+ `/watch`, `/unwatch`), `/watchlist` (+ add, `/{id}/note`, `/{id}/remove`), `/removed`, `/login`, `/logout`; Thymeleaf + htmx 2.0.11 + Leaflet 1.9.4 (vendored with their licences, sha512 checked against the npm registry; `leaflet.css` and `LICENSE` LF-normalised). Reads `v_property`, `v_interest_properties`, `listing.property_id`, `v_removed_listings.property_id` / `relisted`; writes only through `WatchlistService` plus `watchlist.note`; `added_via = 'web'`. Dependencies `spring-boot-starter-thymeleaf` (+ `-test`). Tests: `PropertiesPageIT`, `WatchlistPageIT`, `RemovedPageIT`, `PriceChartTest`, `PropertyFilterTest` on test-only stub views (`src/test/resources/web/stub-property-views.sql`) in their own database `web_ui`. | P2-C |
| 2026-12-11 | Security (P2-C; §4 "REST API auth and the web login", §4.1, §4.2): Spring Security 7.2 (`spring-boot-starter-security` + `-test`) with two chains. `/api/**`, `/mcp`, `/mcp/**`: stateless, `ApiTokenFilter` unchanged inside the chain (no longer registered with the container on its own), 401 as before. Everything else: form login, session cookie HttpOnly + SameSite=Lax, CSRF, `POST /logout`, lockout 10 failures / 15 min per address, CSP; health, login and static assets open. Unknown non-API paths: 302 to `/login` (was 401); a path with `;`, `..`, `//` or `%2F` gets 400 from the firewall (`ApplicationSmokeIT` accepts 400 or 401). New env keys `WEB_USERNAME`, `WEB_PASSWORD` (required by compose; startup check `WebPasswordCheck`; `WEB_PASSWORD` is the tenth secret of `check_env_secrets.py`); yml only: `tracker.web.max-failed-logins`, `tracker.web.failed-login-window`, `server.servlet.session.*`; test profile user `test-user`. Files touched as CCR-P2C-1…7: `build.gradle.kts`, `application.yml`, `application-test.yml`, `docker-compose.yml`, `.env.example`, `tools/check_env_secrets.py`, `README.md`. Tests: `WebSecurityIT`, `LoginAttemptLimiterTest`, `WebPasswordCheckTest`. | P2-C |
| 2026-12-11 | Merge (P2-INT): `p2/a`, `p2/d`, `p2/c` merged `--no-ff` into `phase-1` in that order, each with a green build; git merged all three without a conflict (P2-D adds a method to `CrawlRunner`, not a constructor argument, and P2-C's and P2-D's dependency lines are not adjacent). Integration: `DetailRefetcher` calls `PropertyMatchingService.afterChange("refetch", true)` after a re-fetch that applied a listing (`RefetchDetailsIT` checks the property); `McpListingToolsIT` seeds a property the P2-A way on the real `v_property` (`PropertyViewStub` removed; its two skipped tests run again); new `WebPagesOnRealViewsIT` renders `/`, `/?scope=all`, `/?sort=drop`, `/property/{id}`, `/watchlist` and `/removed` on the real views with matcher-made properties. The changelogs `docs/changelog-p2-a.md`, `-p2-d.md` and `-p2-c.md` are folded into this file (rows above, §3.1, §4, §5, §6) and removed. `./gradlew build spotlessCheck`: 1,912 tests. | P2-INT |
| 2026-12-11 | Deploy (P2-INT, tag `p2-integrated`): `WEB_USERNAME` / `WEB_PASSWORD` added to `.env`; Flyway applied V7 and the repeatables as `tracker_app`; `match-properties?full=true` run once, a second run changed 0; Metabase re-provisioned and synced; damaged descriptions re-fetched. | P2-INT |
| 2026-12-11 | Configuration (§4.1, §4.2; everything once a day): **daily schedule**. Defaults `CRAWL_CRON` `0 30 4 * * *` (FULL of every source; was 4-hourly `0 15 0/4 * * *`), `CRAWL_DAILY_CRON` `0 45 5 * * *` (RE/MAX RECONCILE; was 03:30), `WATCHLIST_REFRESH_CRON` `0 30 6 * * *` (was `0 45 0/4 * * *`), `BACKUP_TIME` `07:30` (compose, `backup.sh`; was 03:00); bazos's schedule is one FULL at `cron` (its NEWEST entry is gone); `.env.example` the same. `CrawlScheduler` and `WatchlistRefresher` log each registration's next fire time. `metabase/provision.py` sets the "Tracker" connection's schema sync and field-value scan to daily 08:00 (`let-user-control-scheduling`; was hourly sync). The backup's hourly retry after a failed dump stays (a retry, not a schedule). Live: `CRAWL_SCHEDULE_ENABLED=true` since 2026-12-11. Tests: `ScheduleDstTest` (every default cron fires exactly once on every day of 2027 at 04:30 / 05:45 / 06:30, never in 02:00–02:59; no `@Scheduled`, `@EnableScheduling`, fixed-rate or fixed-delay job), `TrackerPropertiesBindingTest`, `CrawlSchedulerTest` (next fire), `WatchlistRefresherScheduleTest`, `backup_test.sh` (07:30 on both clock-change days). | P2-INT |
| 2026-12-11 | **Matching is always a full rebuild** (§5.6). `PropertyMatchingService.matchChanged` is now the same rebuild as `rebuild()` (the incremental run, `PropertyGrouper.affected` and the "fixed groups" are gone), so the grouping is a function of the listings alone, never of the history; `?full=true` on `POST /api/admin/match-properties` is kept and both forms rebuild. Report: `mode` is always `FULL`, `dirty` = all listings. A property id can still change when groups merge or split; readers treat a missing id as 404. | P2-FIX-M |
| 2026-12-11 | **Trigger and concurrency** (§5.6). `afterChange(trigger, enabled)` rebuilds only when no `crawl_run` row is RUNNING (crawl, detail/re-fetch and watchlist runs all have one): the last run to finish rebuilds, the others log "deferred". Callers: `CrawlRunner` (after each source), `DetailRefetcher` (after a re-fetch that applied a listing), `WatchlistService` (after an add) and, new, `WatchlistRefresher` (after a refresh that fetched; trigger `watchlist-refresh`, switch `match-after-watchlist-add`). A rebuild is one transaction with the advisory lock, writes in listing-id order, and sets `lock_timeout` after taking the lock: on a lock timeout, deadlock or serialisation failure it rolls back, waits (`rebuild-retry-backoff`, doubled each time) and runs again up to `rebuild-retries` times, so a crawl's own writes never lose a conflict to it. The hook never throws. | P2-FIX-M |
| 2026-12-11 | **Rule changes** (§5.6 table and conflicts). `CITY_AREA` confidence 0.60 only for exactly equal prices, 0.50 for prices that differ within `no-gps-price-tolerance-pct` (2 %), 0.55 for a house with an unknown price; a known price gap breaks ties before a listing is declared ambiguous (equal confidence and no known different gaps stay ambiguous). `GPS_APPROX_PRICE` tolerance 3 % (was 15 %). `GPS_AREA` for two flats of which either floor is unknown needs both prices within `gps-area-price-tolerance-pct` (3 %) or the same agency. A `sold_before_tracking` listing matches only by `AGENCY_REF`. With the same significant reference and the same agency the area, land-area and disposition conflicts are skipped. `garsoniera`, `1+kk` and `1+0` compare equal. New conflict `street`: a title naming "ul. / ulice / ulici / na ulici X" against another listing's locality street (first comma part of an idnes-style locality, no dash, not the city) when no word shares its first five letters; not applied to a same-reference same-agency pair. bezrealitky rows enter the matcher with `agencyRef = external_id` and the agency "Bezrealitky s.r.o." (idnes relays those ads with that name and reference), so relays match by `AGENCY_REF`. `property_match.input_hash` now also covers the sold-before-tracking flag, the title street and the locality street. | P2-FIX-M |
| 2026-12-11 | **Config keys** (§4.2, `tracker.property.*`, all optional): new `gps-area-price-tolerance-pct` (3), `rebuild-lock-timeout` (500ms), `rebuild-retries` (4), `rebuild-retry-backoff` (1s); changed default `approximate-price-tolerance-pct` 15 to 3; `match-after-crawl` / `match-after-watchlist-add` now switch the rebuild hook. | P2-FIX-M |
| 2026-12-11 | **`v_property` and `v_interest_properties`** (§5.6, `R__60_property.sql`): columns appended at the end with `create or replace view` (the views are no longer dropped): **27 `probably_sold boolean`** = status is REMOVED (all sale listings gone, none sold-confirmed; an earlier relist does not exclude it, `relisted` is information only); **28 `sold_confirmed_at timestamptz`** = the latest `removed_at` of a SOLD_CONFIRMED listing that is not `sold_before_tracking`, else null. The status rule is unchanged (any active listing wins). Both views now leave out listings that are not flat or house sales: `property_type` not FLAT/HOUSE, `last_detail_status = 'NOT_SALE'`, and watchlist-only listings (`partition_key` null) without an active `watchlist` row; such listings keep their (anchor) property row but it has no row in the views. Metabase needs a schema sync. | P2-FIX-M |
| 2026-12-11 | **§5.4 "probably sold"** is redefined: per property, `v_property.probably_sold` (= status REMOVED), no longer "REMOVED and not relisted". Per listing (`v_removed_listings`) nothing changes: `relisted` and `sold_before_tracking` still exclude a row; a REMOVED listing of a property that is ACTIVE elsewhere is not a sale. | P2-FIX-M |
| 2026-12-11 | Tests: `MatchRulesTest.FixM`, `PropertyGrouperTest` (stored properties never change the grouping, price-gap tie-break), `AgencyKeysTest` (streets, dispositions; synthetic agency name instead of a real one), `PropertyMatchingIT` (hook trigger rule, rebuild gives way to a row lock, randomized history ends where a fresh rebuild does), `PropertyViewsIT` (new columns, exclusions). | P2-FIX-M |
| 2026-12-11 | Contract change (§1.1 bazos, §3.1 lifecycle): **a bazos listing URL is always stored as `https://reality.bazos.cz/inzerat/<id>/x.php`** (R2 #6). The slug is the seller's title and can hold a name; bazos serves the ad under any slug (HTTP 404 with the full page, no redirect, confirmed by the wrong-slug fixture and one live probe), which the adapter already treats as live. `BazosFields.publicUrl` (list cards, detail canonical link, `recognize()`) and `PiiRedactor.redactUrl` (also http, host `*.bazos.cz`, query kept unless it holds an e-mail) write this form; `recognize()` still accepts any slug (the type hint still reads it). The detail fetch uses the stored URL as it is. A re-fetch of a bazos ad is now always a 404 that renders the ad. | P2-FIX-C |
| 2026-12-11 | API (§6 `redact-stored`): `POST /api/admin/redact-stored` also redacts **`watchlist.note`** with `PiiRedactor.redactContacts` (R2 #5); the answer has a new field `notes` (rows changed), and bazos `listing.url` rows are rewritten to the `x.php` form (counted in `urls`). Idempotent. The write paths of the note are FIX-W's. | P2-FIX-C |
| 2026-12-11 | Implementation change (§3.1 "Scheduler"): **`CrawlScheduler` retries a crawl that was rejected as BUSY** (R1 #11) every 15 minutes (`BUSY_RETRY_DELAY`), at most 4 times (`BUSY_RETRIES`), then logs and gives up for the day. Only BUSY is retried: a run that started is never repeated, so each job starts successfully at most once a day. No new config key. | P2-FIX-C |
| 2026-12-11 | Configuration (§4.1): **`ScheduleGuard` refuses to start** (`IllegalStateException`, message names the setting) when a configured cron fires twice within 23 h (the 24 h limit, 1 h of slack for a DST day) or is invalid (R1 #17): `CRAWL_CRON`, `CRAWL_DAILY_CRON`, `WATCHLIST_REFRESH_CRON` and every `tracker.sources.<code>.schedule[]` entry, after `.env` overrides. Empty crons are skipped. | P2-FIX-C |
| 2026-12-11 | Implementation change (§3.1 "Re-fetch"): **`DetailRefetcher` never fails the whole call for one source** (R1 #14). An exception outside the per-listing guard finishes that source's `crawl_run` as FAILED `aborted` (class name only), gives every unanswered id `ERROR` `failed: source`, and the other sources and the property matching still run. Result messages are fixed codes (R2 #7): `APPLY_FAILED: db`, `failed: network`, `HTTP <code>`, `robots-disallowed`, `host-not-allowed`, `failed: error`; no exception text. | P2-FIX-C |
| 2026-12-11 | Implementation change: **`RefetchCandidates` `redaction-damage`** (R1 #9). `[jméno] <lower-case word>` counts only when the word is on the same line, the placeholder starts a sentence or line (text before it on the line is empty or ends in `. ! ? : - –`), and the previous line does not end in a broker title or "contact" verb (makléř/ka, kontaktujte, volejte, certifikovaný, realitní, specialista, …). "si" joins the stop words; "je" no longer hides damage when it is followed by "možné/možno/nutné/třeba" ("Financování a kontakt - [jméno] je možné financovat"). | P2-FIX-C |
| 2026-12-11 | Test tooling: `tools/fixtures/check_pii.py` has a documented allowlist of **synthetic phone numbers and e-mail addresses for `*.java` test sources** (not fixtures); `check_pii.py src/test` reports 0 findings. Docs: the LAN IP and the web user name in `docs/DEPLOY.md` and `README.md` are placeholders (`<LAN-IP>`, `<WEB_USERNAME>`) (R2 #10). | P2-FIX-C |
| 2026-12-11 | Sessions (§4 "REST API auth and the web login"): no anonymous request creates an HTTP session. `WebSecurityConfiguration` uses `CookieRequestCache` (cookie `REDIRECT_URI`) and `CookieCsrfTokenRepository` (cookie `XSRF-TOKEN`, HttpOnly, SameSite=Lax); the login failure handler no longer stores the exception in a session. `server.servlet.session.timeout` is 30 m (was 12 h); `LockoutAwareSuccessHandler` sets 12 h on the session of a logged-in user. New header `Permissions-Policy` (camera, microphone, geolocation, payment, usb, ... off). htmx config `allowScriptTags: false`. `docker-compose.yml`: scraper `mem_limit: 1280m`. Tests: `WebSessionIT`, `WebSecurityIT`. | P2-FIX-W |
| 2026-12-11 | MCP token (§4, §4.2): new required env `TRACKER_MCP_TOKEN` -> `tracker.mcp.token`, valid only on `/mcp` and `/mcp/**`; `/api/**` accepts only `TRACKER_API_TOKEN`. `ApiTokenFilter(TrackerProperties, McpProperties)` picks the token by path and refuses odd paths. Startup check `McpTokenCheck` (blank, `change-me`, shorter than `tracker.secrets.min-length`, or equal to the API token: startup fails). `TRACKER_MCP_TOKEN` is the eleventh secret of `tools/check_env_secrets.py`; compose requires it; `.env.example`. Test profile: `tracker.mcp.token: test-mcp-token`. Tests: `ApiTokenFilterTest`, `McpTokenCheckTest`, `McpProtocolIT`, `WebSecurityIT`, `WatchlistControllerIT`. | P2-FIX-W |
| 2026-12-11 | MCP errors and tools (§4.3): the transport serializes errors through `SafeErrorJsonMapper`: `{"jsonrpc":"2.0","id":null,"error":{"code":c,"message":"<fixed text>"}}`, never the exception object. Tool descriptions and the server instructions say that titles, URLs and notes are untrusted data. `list_watchlist` and `add_to_watchlist` no longer return `note` (free text stays out of the LLM). `search_listings`: new argument `offset` (0-5000, default 0), answer has `offset`, every row has `property_id` (omitted when the listing has no property). New add status `watchlist_full`. Tests: `McpProtocolIT`, `McpListingToolsIT`, `McpWatchlistToolsIT`, `SafeErrorJsonMapperTest`. | P2-FIX-W |
| 2026-12-11 | Watchlist limits (§5.3 neighbourhood, V8): migration `V8__watchlist_fetch_budget.sql`, table `watchlist_fetch_budget(day date primary key, fetches int)`: live fetches caused by watchlist adds per `tracker.crawl.zone` day. New env keys `WATCHLIST_MAX_FETCHES_PER_DAY` (30) -> `tracker.watchlist.max-fetches-per-day` and `WATCHLIST_MAX_ACTIVE` (200) -> `tracker.watchlist.max-active`; `TrackerProperties.Watchlist` has two new components. Past the budget an add is stored without a fetch and `detailFetch` is `stored_not_refreshed: daily budget` (web flash, REST `detailFetch`, MCP `status` `stored_not_refreshed`); at the cap `POST /api/watchlist` answers 409 `watchlist_full` and nothing is stored. A failed immediate fetch is reported as `failed: network`, `failed: HTTP <code>` or `failed: internal error`, never as exception text. Tests: `WatchlistControllerIT`, `WatchlistPageIT`, `McpWatchlistToolsIT`, `WatchlistServiceTest`. | P2-FIX-W |
| 2026-12-11 | Notes (§5.3): `WatchlistService.cleanNote` runs `PiiRedactor.redact` (e-mail, phone, names) on every write path (web add and edit, REST, MCP); a hint under both note fields. Notes stored earlier are not changed (the `redact-stored` endpoint belongs to FIX-C). | P2-FIX-W |
| 2026-12-11 | Web UI (§5.x views): `/removed` has three lists: probably sold (no other listing of the property is ACTIVE or MISSING; no property counts as alone; `relisted` is information only), still listed elsewhere (another listing of the property is ACTIVE or MISSING; the row names where) and relisted; each has its own pager (`page`, `epage`, `rpage`). `sort=drop` ranks a property by the biggest `(own peak - own current) / own peak` of its ACTIVE or MISSING listings, from each listing's own `listing_price` history (the price difference between sites and removed listings are no drop); `peak_price_czk` is that listing's peak. The Metabase removed cards still need the same split (P2-MB). Test: `RemovedPageIT`, `PropertiesPageIT`. | P2-FIX-W |
| 2026-12-11 | Misc: `WebPasswordCheck` refuses a `WEB_PASSWORD` longer than 72 UTF-8 bytes. `.gitattributes`: `src/main/resources/static/vendor/** -text`; `leaflet.css` restored to its CRLF upstream bytes (sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=); `VendoredFilesTest` pins the SHA-256 of leaflet.js, leaflet.css and htmx (htmx not yet compared with upstream). | P2-FIX-W |
| 2026-12-11 | Metabase (P2-MB; §5.6, §4.1): new views `v_rpt_property_pairs` and `v_rpt_relists` (`R__50_reporting.sql`; columns in §5.6); four new dashboards (Properties (deduplicated), Cross-site duplicates, Relists, Sold calibration) and property counterparts on Interest, Market and Removed; text cards updated (daily watchlist refresh). `provision.py` deletes the Sample Database and its collection, writes only what differs (the summary ends `changes: N`; a second run gives `changes: 0`); `docker-compose.yml`: `MB_LOAD_SAMPLE_CONTENT: "false"` on `metabase` (CCR-MB-1: v0.65 re-creates the Sample Database, with an hourly sync, at every start otherwise) and `WEB_BASE_URL: ${WEB_BASE_URL:-}` on `metabase-provision` (CCR-MB-2). New optional key `WEB_BASE_URL`; `check_env_keys.py` also reads `metabase/mbapi.py`; `verify.py` compares cards with each other, never with fixed counts. Probably sold on the cards follows §5.4 (listing: no other listing of its property ACTIVE or MISSING; property: status REMOVED; a relist is information). Test: `ReportingViewsIT`. | P2-MB |
| 2026-12-12 | Phase 3 (§4.3, §5.7, `V9__new_inbox_and_bargains.sql`, `R__70_bargain.sql`): **"New" inbox** (`/new`, `POST /new/{id}/seen`, `POST /new/seen-all`, `GET /go/{listingId}`; nav badge) over the new table `listing_seen`, keyed by listing so a rebuild of the property ids cannot lose it (a property resurfaces when it gets an unseen listing, not on a price change; V9 marks all existing listings seen); **bargains**: table `bargain_profile` (thresholds from `BARGAIN_*`, seeded on startup), view `v_bargain` (below the median price per m² of at least 5 comparables in the town, else the district, or a price cut from the listing's peak price; reads `v_property` and `v_interest_properties`, a documented exception to "views read only tables"), page `/bargains`, bargain badges, MCP tool `find_bargains`, Metabase cards "Bargains: properties" and "Bargains: properties below the median or cut" on Properties (deduplicated) with `verify.py` checks. Tests: `NewInboxIT`, `V9MigrationIT`, `BargainViewIT`, `BargainPagesIT`, `McpBargainsToolIT`. | phase 3 |
| 2026-12-12 | Bargain quality (§4.1, §4.3, §5.7, `V11__bargain_quality.sql`, `R__65_property_flags.sql`, `R__70_bargain.sql`): **cottages are compared only with cottages** (`v_bargain.comparable_class` FLAT / HOUSE / HOUSE_COTTAGE, used in the median grouping); **houses below `BARGAIN_HOUSE_MIN_PRICE_CZK` (default 1,000,000; column `bargain_profile.house_min_price_czk`, V11; V10 left to another branch) are no bargains and no comparables**; new view `v_property_flags` (red flags share / demolition / auction / lifelong tenancy / easement / rental and the renovation state NEEDS / DONE, detected in the listing texts; rules in §5.7) named R__65 because `v_bargain` reads it (an exception to "views read only tables" like R__70 itself: it only reads tables). `v_bargain` gains `comparable_class`, the flag columns, `renovation`, `flags`, `flagged`. `/bargains` hides flagged properties unless `flagged=true` ("Show flagged"); bargain badges skip flagged properties; the property card (`/`, `/new`, `/bargains`) shows red flag badges and a neutral renovation badge (`PropertyFlagQueries`, bean used by `new.html`). MCP `find_bargains`: `include_flagged` (default false) and `comparable_class`, `flags`, `renovation` in rows. Metabase: bargain cards hide flagged by default (dashboard filter *Red flags*), table columns *Compared as*, *Red flags*, *Renovation*; `verify.py` `bargain_checks` extended. Tests: `PropertyFlagsIT` (every pattern with negatives), `BargainViewIT`, `BargainPagesIT`, `McpBargainsToolIT`. | phase 3 |
| 2026-12-12 | Phase 3 (§3 rule 13, §4.3, §5.7, `V12__listing_event.sql`): **/new** gets a Leaflet map (`/js/new-map.js`, markers from the cards' `data-*` attributes, no inline script), sort (`sort=newest|price|ppm|bargain`) and type filter (`type=all|FLAT|HOUSE`), kept by Seen / Mark all seen; **Changes** page `/changes` (`scope`, `days` 7/14/30, `type`) and MCP tool `recent_changes(days, kind, interest_only, property_type)` over the new table `listing_event` (written by `ListingRepository.update` / `reconcileReserved`; backfilled approximate from `removed_at`) plus `listing_price`. `TrackerTools` takes `ChangesQueries`; `ListingRepository.update` takes `now`. Tests: `ListingEventIT`, `ChangesPageIT`, `V10MigrationIT`, `McpRecentChangesToolIT`, `NewInboxIT`. | phase 3 |
| 2026-12-12 | Metabase (MB; no view or migration change): **map on "Explore listings"**. New card "Explore: map" (pin map, native SQL on `v_rpt_listings` with the dashboard's own template tags and WHERE, so all 11 filters drive it): one pin per property (`coalesce(property_id, -listing_id)`) among the matching listings with `lat`/`lon`, placed and described by its cheapest listing per m²; columns `lat`, `lon` (Metabase infers type/Latitude and type/Longitude from the names) and tooltip text; the card's `click_behavior` opens `<WEB_BASE_URL>/property/{{Property}}`. A dashboard card returns at most 2,000 rows, so the pins are ordered cheapest per m² first; "Explore: matching listings by type" gets a last column *Map pins* (properties with GPS among the matching listings). `verify.py`: the Explore filter check runs the map through the same filters (all filters wired, lat/lon typed, no pin without lat/lon, pins = *Map pins* or 2,000) plus a new disposition / min price / price on request / place combination. | MB |
| 2026-12-15 | New inbox (§4.3, `InboxProperties`, `InboxQueries`; no migration, views unchanged): **three extra rules on `/new` in the interest scope only**, unknown = excluded: known price (`INBOX_REQUIRE_PRICE`, default true), flats' minimum rooms (`INBOX_FLAT_MIN_ROOMS`) and towns (`INBOX_CITIES`), both empty = off. They also apply to the nav badge and the page count; the page names the active rules. The interest views, Changes, Bargains, MCP and Metabase are unaffected; `scope=all` is unfiltered. Tests: `NewInboxRulesIT`. | INT |
| 2026-12-16 | Land, use (§5.8, PR B `feature/land-use`; no migration, R__20/30/60/70 changed): LAND interest profile (`INTEREST_LAND_MAX_PRICE_CZK`, `INTEREST_LAND_MIN_LAND_M2`), plots in `v_property` / `v_interest_*` (kind `ostatni` excluded from interest), flags `KIND_UNKNOWN` and `LAND_UNKNOWN` for LAND, plot matching (agency ref, or GPS 30 m + area 1 % + price 5 %; matcher fingerprint `v3`), `v_bargain.comparable_class = 'LAND'` with land-area bands (town comparables only, no district fallback) and the new last column `land_area_m2`, `price_per_m2` of land rows by land area, LAND in the web filters, `/property/{id}` for plots and for properties outside `v_property` (+ friendly not-found page), MCP `property_type` LAND, `METABASE_URL` navigation link (`WebProperties.metabaseUrl`), detail queue: plots after all flats and houses in every tier. Tests: `LandUseIT`, `MetabaseLinkIT`, `PropertyMatchingIT` (plots), `InterestProfile*`. | land |
| 2026-12-15 | Land, collect only (§1.1, §5.8, `V13__land.sql`, `LandKinds`): `PropertyType.LAND`; partition `SALE/LAND/MSK` on idnes (building-plot category path), bezrealitky, RE/MAX and bazos (national `/prodam/pozemek/` filtered to MSK); `listing.property_subtype` = `stavebni` / `ostatni` / null; plot area in `land_area_m2`; V13 widens `crawl_run_partition_ck`, `listing_partition_key_ck`, `listing_property_type_ck`, `interest_profile_type_ck` (no LAND profile, no view change: plots stay out of the property, interest and inbox views). **bezrealitky**: an advert that answers 200 with `active=false` / `archived=true` is now `DetailResult.Inactive` with the new `RemovalEvidence.BEZREALITKY_INACTIVE` (was an `Error`). `tracker.sources.bazos.request-cap` 600 → 1200. sreality: enum cases only. Detail queue: plots after all flats and houses in every tier except MISSING. Plots with another kind in the text are stored with subtype `ostatni`, not dropped. Tests: `*LandTest` per adapter, `LandKindsTest`, `LandLifecycleIT`, `V13MigrationIT`, `BezrealitkyLandTest` (inactive), `PropertyMatchingIT` (plots are not matched), the detail-queue order in `LandLifecycleIT`. | land |
| 2026-12-17 | Land minimum price (§5.2, `V14__interest_min_price.sql`): `interest_profile.min_price_czk` (nullable, CHECK positive and `<= max_price_czk`), `INTEREST_LAND_MIN_PRICE_CZK` (`tracker.interest.land.min-price-czk`); `InterestProfile` gets `minPriceCzk` (before `maxPriceCzk`); `v_interest_listings`, `v_interest_properties`, the detail-queue tier and the Changes interest filter skip a known price below it. Tests: `LandUseIT`, `InterestProfileSeederIT`, `TrackerPropertiesBindingTest`, `InterestProfileTest`. | land |
| 2026-12-16 | Metabase (MB; no view or migration change): **plots (LAND) on the dashboards**. `metabase/spec.py` `PROPERTY_TYPES = ("FLAT", "HOUSE", "LAND")` is the value list of all 9 *Property type* filters (and the in-lists of "Market: active listings vs properties by type" and "Sold calibration: removals and confirmed sales by site"). Plot helpers: `m2_price()` = CZK per m² of usable area for flats and houses, of `land_area_m2` for plots (`v_rpt_listings.price_per_m2` is null for plots), used for every CZK/m² column; medians stay per type (the *All* rows of the count cards use usable area only); `m2_order()` lists flats and houses before plots; `kind()` = building plot / unknown / other from `property_subtype` (`stavebni` / null / `ostatni`); `building_plot()` / `no_other_plots()` keep building plots and plots of unknown kind (`is distinct from 'ostatni'`). **Market overview**: new cards "Market: active building plots", "Market: building plots, median CZK/m² by district" and "Market: building plots by district"; *Plots* columns by city; LAND rows by source; `ostatni` plots left out of every Market card. **My interest**: new card "My interest: building plots" (LAND rows of `v_interest_listings`, `ostatni` dropped by the card too; empty until the interest views include plots). **Explore listings**: column *Kind*, CZK/m² of plot area for plots, a plot's map tooltip names its kind. **Properties**: *Active plots* by district, CZK/m² (best) of plot area for plots, bargains table *Land m²* (from `v_property`). Duplicates: *Plots* per rule. 77 cards. `verify.py`: LAND checks (type filters offer every type; active building plots = plots per district = LAND rows by source > 0; plots with GPS on the Map; Explore with type LAND lists plots only with a kind; the interest plot card may be empty, else building plots within the LAND profile's max price). | MB |
