# Property Tracker — Plan

Collect property listings from Czech portals every 4 hours, keep their price history, and treat a listing that disappears as **"removed at last asking price"** (a proxy for "sold"). Everything runs in a single `docker compose` stack.

_Last updated: 2026-12-09_

## 1. Scope (decided)

| Dimension | Decision |
|---|---|
| Offer type | Sale only |
| Property types | Flats (byty), houses (domy) |
| Region | Moravskoslezský kraj (MSK) only |
| Cadence | Every 4 h; some sources also get a daily full sweep |
| Phase-1 sources | reality.idnes.cz, bezrealitky.cz, RE/MAX (sold badges), reality.bazos.cz |
| sreality.cz | Adapter built but **disabled by default**: its robots.txt disallows all crawlers, including `/api/`. Enabling it is an explicit owner decision (`SOURCES_SREALITY_ENABLED=true`). |
| Interest filter | Configurable per flats/houses: max price, plus optional min area, min land, dispositions and okresy. It drives the "my interest" view, dashboards and alerts. The crawl still stores the whole region (see 7a). |
| Watchlist | Listings added through the tracker's API, either by hand or from an interactive Claude + Chrome session. They can come from any supported site, including sites we don't crawl (sreality). The server refreshes them every 4 h (see 7a). |
| Deployment | Runs unattended under `docker compose` on a home server or VPS. Reachable only on the LAN or a VPN. |

Explicitly out of scope for phase 1:
- realitymix: probably duplicates the portals; revisit after measuring overlap.
- M&M Reality, NEXT Reality: their listings already appear on idnes with the agency reference.
- realingo: only aggregates other sites, with a 48 h delay.
- ulovdomov: tiny and focused on rentals.
- Century 21: blocked by a Vercel JS challenge.

## 2. Source access recipes

Summary for the MSK scope (sale, flats + houses), verified 2026-12-09. Section 10 has the full recipe for each source.

| Source | MSK flats / houses | Access | robots.txt | Removal / sold signal | Requests per 4 h |
|---|---|---|---|---|---|
| idnes | 1,697 / 1,377 | HTML lists (24 per page); detail `dataLayer` JSON with GPS | ✅ plain `?page=N` | Inactive page with the **removal date** (200); 404 once purged | ~129 |
| bezrealitky | 54 / 22 | `__NEXT_DATA__` on `/vypis/…/moravskoslezsky-kraj` (15 per page) | ✅ `/vypis/` (GraphQL API ❌, not used) | 404 | 6 |
| RE/MAX | 144 / 100 (incl. 54 sold) | HTML lists (21 per page), sold items included | ✅ | **"Prodáno" badge**, then 410 | 12 |
| bazos | ~1,200 / ~700 (estimate) | HTML, whole country, filtered by PSČ; free text | ✅ plain category paths | 410 / 301; ads expire after 60 days | ~18, plus a daily 435 |
| sreality | 2,015 / 1,502 | JSON API, 1 request per category | ❌ `Disallow: /` and terms forbid scraping | JSON 404 (no date) | 2, **off by default** |

## 3. Architecture

```
 you, or a Claude session with Chrome       your browser
   │  POST /api/watchlist {url}                │  Metabase dashboards
   ▼                                           ▼
┌──────────────────── docker compose (server) ───────────────────┐
│                                                                │
│  scraper (Spring Boot, Java 25)          metabase              │
│   ├─ REST API :8080 (token): watchlist     ├─ dashboards       │
│   ├─ scheduler (cron, every 4 h + daily)   └─ ad-hoc SQL, maps │
│   ├─ source adapters                             │             │
│   │   idnes · bezrealitky · remax ·              │             │
│   │   bazos · sreality (off)                     │             │
│   ├─ watchlist refresher                         │             │
│   ├─ polite HTTP client + robots guard           │             │
│   └─ lifecycle service (missing → removed)       │             │
│              │                                   │             │
│              ▼                                   ▼             │
│        postgres + postgis  (db: tracker, db: metabase)         │
│              volume: pgdata · nightly pg_dump → backups        │
└────────────────────────────────────────────────────────────────┘
```

### Services (`docker-compose.yml`)
- **`db`**: `postgis/postgis` (version pinned at implementation).
  - Data lives on volume `pgdata`.
  - An init script also creates the `metabase` database.
  - Healthcheck: `pg_isready`.
  - The port is bound to `127.0.0.1` only, for IDE access.
- **`scraper`**: built from the repo `Dockerfile`.
  - Multi-stage: Gradle + JDK 25 build, then an `eclipse-temurin:25-jre` runtime.
  - Starts after `db` is healthy; `restart: unless-stopped`.
  - Actuator is exposed on `127.0.0.1:8080`.
- **`metabase`**: `metabase/metabase`, storing its settings in Postgres (`MB_DB_TYPE=postgres`), on `127.0.0.1:3000`.
- **`backup`**: nightly `pg_dump` into a `./backups` volume, kept for 14 days.
- Configuration comes from `.env`; a committed `.env.example` documents it.
- **Server deployment:**
  - The stack runs unattended on any Linux box with Docker (`docker compose up -d`).
  - Published ports bind to `BIND_ADDRESS`, which defaults to `127.0.0.1`. On the server, set it to the LAN or VPN (e.g. Tailscale) address. Never expose these ports to the public internet.
  - The REST API requires `Authorization: Bearer $TRACKER_API_TOKEN`.

## 4. Tech stack

| Concern | Choice |
|---|---|
| Language / framework | Java 25, Spring Boot 4.x, Gradle (Kotlin DSL), google-java-format |
| HTTP | Spring `RestClient` over Apache HttpClient 5 (gzip, keep-alive), behind our `PoliteHttpClient` |
| robots.txt | `crawler-commons` `SimpleRobotRulesParser`. It is checked on every request; only an explicitly enabled sreality skips it. |
| Parsing | Jsoup (HTML), Jackson (JSON, `__NEXT_DATA__`, `dataLayer`) |
| Persistence | PostgreSQL + PostGIS, Flyway migrations, Spring `JdbcClient` (plain SQL, no ORM) |
| Scheduling | Spring `@Scheduled` cron; virtual threads; one worker per source (different hosts run in parallel, each host strictly sequential) |
| Analysis | Metabase |
| Tests | JUnit 5 + AssertJ, parser tests on saved HTML/JSON fixtures, WireMock for adapters, Testcontainers (postgis) for lifecycle logic |
| Observability | `crawl_run` table + Metabase "crawl health" dashboard, Actuator health, structured logs |

## 5. Code layout

```
property-tracker/
├─ docker-compose.yml, .env.example, Dockerfile
├─ build.gradle.kts, settings.gradle.kts
├─ db/init/01-metabase-db.sql
├─ docs/PLAN.md
└─ src/
   ├─ main/java/cz/propertytracker/
   │  ├─ crawl/      CrawlScheduler, CrawlRunner, PoliteHttpClient, RobotsGuard
   │  ├─ source/     SourceAdapter + idnes/, bezrealitky/, remax/, bazos/, sreality/
   │  ├─ listing/    ListingRepository, ListingLifecycleService, PriceHistory
   │  └─ geo/        PostcodeRegistry (PSČ → kraj, for bazos)
   ├─ main/resources/db/migration/V1__init.sql
   └─ test/resources/fixtures/<source>/…   (saved pages, scrubbed of personal data)
```

```java
interface SourceAdapter {
  String code();                                   // "idnes", "bezrealitky", …
  List<Partition> partitions();                    // e.g. SALE/FLAT/MSK, SALE/HOUSE/MSK
  CrawlResult crawl(Partition p, ListingSink sink);  // streams summaries; returns site total + completeness
  DetailResult fetchDetail(ListingRef ref);        // ACTIVE(detail) | INACTIVE(date?) | NOT_FOUND | SOLD | ERROR
}
```

## 6. Data model (sketch of `V1__init.sql`)

```sql
create table crawl_run (
  id            bigserial primary key,
  source        text not null,
  partition     text not null,              -- 'SALE/FLAT/MSK'
  kind          text not null,              -- FULL | NEWEST | DETAIL | RECONCILE
  started_at    timestamptz not null,
  finished_at   timestamptz,
  status        text not null,              -- RUNNING | COMPLETE | PARTIAL | FAILED
  site_total    int,                        -- total reported by the site
  seen int, new int, changed int, requests int, errors int
);

create table listing (
  id               bigserial primary key,
  source           text not null,
  external_id      text not null,
  url              text not null,
  offer_type       text not null,           -- SALE
  property_type    text not null,           -- FLAT | HOUSE
  property_subtype text,                    -- 'Rodinný dům', 'Chata nebo chalupa', 'Řadový', …
  disposition      text,                    -- '2+kk', '3+1', …
  floor_np         int,                     -- flats: floor as "NP" (ground floor = 1. NP)
  floors_total     int,                     -- above-ground floors of the building
  top_floor        text,                    -- flats: YES | NO | UNKNOWN (see 7a)
  top_floor_evidence text,                  -- 'fields' | 'text' | null
  usable_area_m2   numeric,
  land_area_m2     numeric,
  locality_text    text, city text, district text, region text, postcode text,
  location         geography(Point, 4326),
  agency_name      text,
  agency_ref       text,                    -- normalised "číslo zakázky", for cross-source matching
  seller_kind      text,                    -- AGENCY | PRIVATE | UNKNOWN
  price_czk        bigint,                  -- null when "price on request"
  price_on_request boolean not null default false,
  price_note       text,                    -- 'Dohodou', 'V textu', 'Cena na vyžádání', …
  status           text not null,           -- ACTIVE | MISSING | REMOVED | SOLD_CONFIRMED
  first_seen_at    timestamptz not null,
  last_seen_at     timestamptz not null,
  missing_since    timestamptz,
  removed_at       timestamptz,
  removal_evidence text,                    -- 'idnes_inactive_page', 'http_404', 'remax_sold_badge', 'absent_2_runs', …
  source_created_at timestamptz,            -- idnes ObjectId time, sreality 'since', bezrealitky datePosted
  detail_fetched_at timestamptz,
  relist_count     int not null default 0,
  unique (source, external_id)
);

create table listing_price (                -- one row per observed price change
  listing_id  bigint references listing,
  observed_at timestamptz not null,
  price_czk   bigint,
  price_on_request boolean not null,
  primary key (listing_id, observed_at)
);

create table listing_detail (               -- raw payload for later re-parsing
  listing_id bigint primary key references listing,
  fetched_at timestamptz not null,
  payload    jsonb not null
);

create table watchlist (                    -- listings you picked; refreshed every 4 h
  listing_id  bigint primary key references listing,
  added_at    timestamptz not null default now(),
  added_via   text not null,                -- 'api', 'claude-session'
  note        text,
  active      boolean not null default true
);

create table interest_profile (             -- seeded from .env on startup
  property_type  text primary key,          -- FLAT | HOUSE
  min_price_czk  bigint,                   -- V14, null = no minimum
  max_price_czk  bigint,
  min_area_m2    numeric,
  min_land_m2    numeric,
  dispositions   text[],                    -- empty = any
  districts      text[],                    -- empty = whole MSK
  top_floor_only boolean not null default false,   -- flats only
  include_unknown_floor boolean not null default true
);
-- view v_interest_listings: active listings matching interest_profile;
-- price-on-request and floor-unknown listings are included and flagged
```

**No personal data is stored.** We never store broker names, phone numbers or e-mails, or private sellers' names. Agency names (legal entities) are kept. Bazos seller IDs are stored only as a salted hash, used to count how many ads each seller has when classifying the seller type.

## 7. Crawl pipeline and listing lifecycle

1. **Crawl** each partition. Every summary goes to an upsert:
   - A new listing is inserted as `ACTIVE`, gets its first `listing_price` row, and is queued for a detail fetch.
   - A known listing gets `last_seen_at = now`. If its price changed, a new `listing_price` row is added. If it was `MISSING` or `REMOVED`, it goes back to `ACTIVE`, and `relist_count++` if it had been removed.
2. **Completeness gate.** A run is `COMPLETE` only if there were no errors, paging reached the end, and `seen` is within ±2% of the site's reported total. **Listings are only ever marked missing after a COMPLETE run.** So a site outage or a broken parser cannot mark thousands of listings as sold.
3. **Missing.** After a COMPLETE run of partition P, every `ACTIVE` listing in P with `last_seen_at < run.started_at` becomes `MISSING` (`missing_since = now`).
4. **Verify.** For each `MISSING` listing, fetch its detail page:
   - Inactive, 404, 410 or `null`: set `REMOVED`.
     - `removed_at` is the source's own date where available (idnes "ode dne …"), otherwise `missing_since`.
     - `removal_evidence` records how we knew.
   - Still active (it was moved, or our crawl missed it): back to `ACTIVE`.
   - Error: stay `MISSING` and retry. After 2 consecutive COMPLETE runs without it, set `REMOVED` with evidence `absent_2_runs`.
5. **Sold confirmed.** A RE/MAX "Prodáno" badge sets `SOLD_CONFIRMED`. These rows also calibrate the "removed ⇒ sold" assumption.
6. **"Sold price"** is the last `listing_price` before removal. The view `v_removed_listings` exposes:
   - first price and last price
   - discount, in % and CZK
   - days on market
   - price per m²
   - evidence

### Schedule (UTC+1, adjustable in config)

| When | What | Requests |
|---|---|---|
| Every 4 h (00:15, 04:15, …) | idnes full MSK pass | ~129 |
| | bezrealitky full MSK pass | 6 |
| | RE/MAX full MSK pass, including sold | 12 |
| | bazos TOP block + newest pages | ~18 |
| | sreality (only if enabled) | 2 |
| | Then the detail queue: new listings + MISSING verification | ~10–30 |
| Daily 02:30 | bazos full sweep, needed for its removals and price changes | 435 |
| | RE/MAX `?reserved=1` lists, to find reserved IDs | 12 |
| Every 4 h, after the crawls | Watchlist refresher, for watched listings no crawl covers | 1 per such listing |
| Monthly | Refresh the Česká pošta PSČ table | 1 |

- In total that is about **1,500 requests a day spread across 4 hosts**, under 1,000 per host per day.
- The first runs also backfill detail pages for existing listings, at most ~300 per source per run, until everything has been fetched once.
- Each host is crawled sequentially and different hosts in parallel, so a 4-hourly run finishes in about 10 minutes.

### Politeness
- Requests to a host go strictly one at a time, with at least 2 s between them plus 0–1 s of random jitter.
- Each run has a per-source request cap.
- Errors are retried with exponential backoff. A 429 or 403 aborts that source's run as `FAILED`, which means no missing-marking.
- The User-Agent is configurable. It defaults to an honest client name with no personal data.
- robots.txt is enforced for every source except an explicitly enabled sreality.

## 7a. Watchlist and interest filter

### Interest filter
Configured in `.env`:
```
INTEREST_FLAT_MAX_PRICE_CZK=              # empty = no limit (default)
INTEREST_HOUSE_MAX_PRICE_CZK=             # empty = no limit (default)
INTEREST_FLAT_MIN_AREA_M2=
INTEREST_FLAT_DISPOSITIONS=              # e.g. 2+kk,2+1,3+kk; empty = any
INTEREST_FLAT_TOP_FLOOR_ONLY=false
INTEREST_FLAT_INCLUDE_UNKNOWN_FLOOR=true # keep flats whose floor can't be determined (flagged)
INTEREST_HOUSE_MIN_LAND_M2=
INTEREST_LAND_MIN_PRICE_CZK=             # building plots (LAND): empty = no minimum; at most the max below
INTEREST_LAND_MAX_PRICE_CZK=             # empty = no limit (default)
INTEREST_DISTRICTS=                      # e.g. <okres>,<okres>; empty = all of MSK
```
- The values are written to `interest_profile` on startup, so views and dashboards can join on them.
- They drive the `v_interest_listings` view, the "my interest" dashboards and the phase-3 alerts.
- **The crawl still stores every flat and house in the region**, for three reasons:
  1. It costs the same number of requests, because we page through the whole region either way.
  2. Comparables and "removed at last asking price" statistics need the whole market.
  3. A listing that later drops below your limit already has its price history.

### Top floor (flats)
Floor data is **only on detail pages**, so `top_floor` is filled in after the detail fetch. That is a few minutes after a new listing appears; for existing listings it happens during the initial backfill.

| Source | Floor | Building floors | Seen in samples |
|---|---|---|---|
| idnes | "Podlaží: 2. patro (3. NP)": use the NP number | "Počet podlaží budovy: 3 podlaží" | Total missing on 1 of 4 |
| sreality | `floor_number` | `floors` (`underground_floors` separate) | `floors` null on 1 of 2 |
| RE/MAX | "Číslo podlaží: 4" | "Počet podlaží v objektu: 8" | Total missing on 2 of 3 |
| bezrealitky | `etage` | `totalFloors` | Fields present; coverage not measured yet |
| bazos | — | — | Free text only |

**How `top_floor` is decided:**
1. **From the fields**, when both numbers are known: `YES` if `floor_np == floors_total`, otherwise `NO`.
2. **From the description**, if a number is missing. Phrases like "v posledním patře/podlaží", "nejvyšší patro", "podkrovní byt", "střešní byt", "penthouse" give `YES`. The evidence is recorded as `text`.
3. Otherwise `UNKNOWN`.

**Caveats:**
- An attic flat above the last counted floor, or a technical floor on top, can make the fields say `NO` for what is really the top flat. Phase 2 can let the description overrule the fields when they conflict.
- Floor numbering differs between sites. idnes gives both "patro" (counting from 0) and NP (counting from 1), so we normalise to NP. Before relying on the other sites, parser tests must confirm which convention sreality and RE/MAX use.

**Filter:** `INTEREST_FLAT_TOP_FLOOR_ONLY=true` (default `false`) keeps flats with `YES`. With `INCLUDE_UNKNOWN_FLOOR=true` it also keeps `UNKNOWN` flats, flagged, so a top-floor flat whose listing doesn't state the floor count isn't silently dropped.

### Watchlist
For properties you pick yourself, including ones from sites the tracker doesn't crawl.

**API** (header `Authorization: Bearer $TRACKER_API_TOKEN`):
```
POST   /api/watchlist   {"url": "...", "note": "..."}
                        → 201 with the listing; 409 if already watched; 422 if the URL isn't recognised
GET    /api/watchlist   → watched listings with current price, status and price history
DELETE /api/watchlist/{listingId}
```

**URLs recognised** (each maps to `source` + `external_id`):

| Site | URL pattern |
|---|---|
| sreality | `/detail/…/{hash_id}` |
| idnes | `/detail/…/{24-hex}/` |
| bezrealitky | `/nemovitosti-byty-domy/{id}-…` |
| RE/MAX | `/reality/detail/{id}/…` |
| bazos | `/inzerat/{id}/…` |

Other sites return 422 for now; a generic page watcher is a phase-2 option.

**Adding a URL:**
1. The server upserts the `listing`.
2. It fetches the detail right away through that source's adapter, to fill in the fields and the first price.
3. It inserts a `watchlist` row.

**Refreshing:**
- Every 4 h the refresher calls `fetchDetail` for watched listings that no regular crawl covers. That means sreality, plus listings outside the region or scope.
- The results feed the same lifecycle: price history, `REMOVED`, `SOLD_CONFIRMED`.

**sreality watcher** (`WATCHLIST_SREALITY_ENABLED`, default `false`):
- One `GET /api/v1/estates/{hash_id}` per watched listing per refresh. A 200 updates the price and fields; a 404 marks the listing removed.
- Load is 6 × the number of watched listings per day, e.g. 100 listings = 600 requests a day.
- It is off by default because these automated checks still go against sreality's robots.txt and terms. While it's off, sreality URLs are stored but not refreshed.

**Interactive discovery** (Claude Code on your machine, with Chrome connected):
1. Ask the agent to browse a site, e.g. sreality, MSK, flats up to your price limit, and open the candidates.
2. For the ones you pick, it calls `POST /api/watchlist` with curl, using the server URL and token from your `.env`.
3. The server tracks them from then on, without you or the agent.

In phase 2, the same operations will be exposed as an MCP server on the tracker, so any Claude session gets `add_to_watchlist` as a native tool.

## 8. Analysis (Metabase, phase 1)

1. **Market overview:**
   - active count
   - median asking price and price per m² by okres × disposition
   - weekly trend
2. **Removed / probably sold:**
   - last price, days on market, discount from first price
   - per okres and type
3. **Price drops:** listings with the biggest drops in % and CZK.
4. **Map** of active and removed listings (PostGIS points).
5. **Crawl health:**
   - runs per source
   - seen vs site total
   - error and parse-failure rates
   - time since the last COMPLETE run

## 9. Phases

**Phase 1 (MVP)**
1. Skeleton:
   - compose (db, scraper, metabase, backup)
   - Gradle build and Dockerfile
   - Flyway `V1`
   - health endpoint
   - API token
2. Crawl framework:
   - `PoliteHttpClient`
   - `RobotsGuard`
   - `crawl_run`
   - lifecycle service, with Testcontainers tests
3. idnes adapter: list, detail, inactive detection.
4. bezrealitky adapter.
5. RE/MAX adapter, including sold badges.
6. bazos adapter: PSČ filter, free-text parsing, daily sweep.
7. sreality adapter, disabled by default.
8. Interest filter (`interest_profile`, `v_interest_listings`).
9. Watchlist API and refresher, with the sreality watcher off by default.
10. Metabase dashboards, provisioned or documented, including "my interest" and "watchlist".

**Phase 2**
- MCP server on the tracker (`add_to_watchlist`, `list_watchlist`, `remove_from_watchlist`).
- A generic page watcher for watchlist URLs from other sites.
- Cross-source deduplication into a `property` table: agency reference first, then a GPS ±25 m + area ±3% + disposition match.
- Re-post detection: a removed listing reappearing under a new ID within 60 days is a re-post, not a sale.
- Measure realitymix's overlap with the other sources.
- Calibrate "removed ⇒ sold" against RE/MAX `SOLD_CONFIRMED`.

**Phase 3**
- Bargain detection: listings priced below the median price per m² for their okres, type and disposition, or with large drops.
- Alerts for new listings that match the interest filter, and for price drops or removals on watched listings.
- Alerts by Telegram or e-mail.

### Risks
- **Sites change their markup.** Mitigation: fixture-based parser tests; alert when the parse-failure rate or the gap between `seen` and the site total jumps.
- **Removed ≠ sold.** Listings also get withdrawn, expire, or are re-posted to look fresh. Bazos ads expire automatically after 60 days. Mitigation: `removal_evidence`, re-post detection, and RE/MAX calibration. Always label the figure "last asking price", not the transaction price.
- **Sold listings hide their price.** RE/MAX sold pages and idnes inactive pages show no price. The last asking price exists only if we saw the listing while it was active, which is another reason for the 4 h cadence.
- **Duplicates across sources inflate statistics.** Until phase 2 deduplication, analyse per source.
- **Legal / terms.** We respect robots.txt (sreality only by explicit opt-in), keep request rates low, store no personal data, and do not republish the data.

## 10. Verified access recipes for the MSK scope

_Filled in from the 2026-12-09 verification probes. Counts are as of that day._

**General rules that apply to every source:**
- **Paging past the end redirects to the last page; it does not 404.** Stop on the missing "next" link, or on ceil(total / page size).
- Items move between pages during a crawl, and featured cards repeat regular ones. Dedupe by ID.
- Send `Accept-Encoding: gzip`; pages are 175–390 KB raw and 20–30 KB gzipped.
- Normalise U+200D and NBSP before matching any text, and parse prices as digits only.
- Use a 30 s timeout and retry with backoff. Occasional idnes detail pages take 9–11 s, or the connection resets.

### 10.1 reality.idnes.cz

**Lists**
- `https://reality.idnes.cz/s/prodej/{byty|domy}/moravskoslezsky-kraj/?page=N`. Page 0 takes no parameter. The path maps to `s-l=VUSC-132`.
- MSK today: flats 1,697 (pages 0–70); houses 1,377 (pages 0–57).
- 25 cards per page: one "Tip regionu" card at position 0, which repeats a regular listing, then 24 regular cards.
- Stop when `a.paging__item.next` is missing. A page past the end returns a **302 to the last page**.
- The header total is off by one against the actual card count, so allow a tolerance.
- Foreign listings are excluded: all sampled cards had `listing_localityState="CZ"` and the region MSK.
- robots.txt forbids paging combined with `sort=` and multi-value filters, so we never use them.

**Card fields** (`div.c-products__item`)
- **ID:** the 24-hex segment of `a.c-products__link[href]`. `int(id[:8], 16)` is the creation Unix time, stored as `source_created_at`.
- **Title** (`h2.c-products__title`), e.g. "prodej bytu 2+1 43 m²" or "prodej domu 104 m² s pozemkem 611 m²".
  - Disposition matches `\d\+(kk|\d)` or "atypického".
  - Land area matches `s pozemkem ([\d ]+) m²`.
  - Thousands are separated by a space, and an NBSP sits before "m²".
- **Price** (`p.c-products__price strong`): digits only when the text contains "Kč". Otherwise (e.g. "Cena na vyžádání") it is null and `price_on_request` is set.
- **Badges:** `span.badges` is one of Zlevněno, Nové, Rezervováno. `span.badges-tip__item` is "Tip regionu".
- **Agency:** `data-brand` holds the brand name; for independent brokers it is a person's name, so don't store it as an agency. The stable advertiser ID is `account.<hex>` inside the card's `stat.count(…)` call.
- **The "domy" category also contains chaty/chalupy** (about 12%). Keep the sub-type in `property_subtype` and filter in analysis.
- CANABA catalogue houses show "s pozemkem 1 m²" with price on request. Treat land area = 1 as unknown.

**Detail page** (`/detail/…/<id>/`; a wrong slug 301-redirects to the canonical one)

`dataLayer.push({"event":"viewDetail",…})` gives:

| Key | Notes |
|---|---|
| `listing_id`, `listing_name` | |
| `listing_price` | int, or null when on request |
| `listing_brand` | |
| `listing_category` | e.g. "Byt/3+1", "Dům/Rodinný dům", "Dům/Chata nebo chalupa" |
| `listing_labels`, `listing_novostavba` | |
| `listing_localityRegion`, `…District`, `…City`, `…CityArea`, `…State` | |
| `listing_area`, `listing_landArea`, `listing_rooms` | |
| `listing_lat`, `listing_lon` | GPS, present on every detail page sampled |

The `.b-definition-columns dt/dd` table adds:
- **Číslo zakázky:** always prefixed `IDNES-`, used for the agency reference.
- Konstrukce budovy, Stav budovy, Vlastnictví, Užitná plocha, Podlaží, PENB, and similar.
- House fields: Poloha domu, Plocha pozemku, Zastavěná plocha, Rekonstrukce, and similar.
- Boolean fields are true when the dd contains `icon--check`.

Other detail states:
- **Discounted:** the old price is in `p.b-detail__price del`.
- **Reserved:** the H1 ends with "rezervováno".
- **Inactive:** HTTP 200 with "Nabídka již není aktivní" and **"Ode dne DD.MM.YYYY evidujeme nabídku jako neaktivní"**, which gives `removed_at`. There is no `viewDetail` and no price, so the last price comes from our history.
- **Purged:** 404.

**Cost**
- A full MSK pass is 129 list pages, about 5–8 min at a 2 s gap.
- About 10–20 new listings a day need detail fetches.
- The one-off bootstrap detail fetch of about 3,100 listings takes 2–3 h, spread over the first runs.

### 10.2 bezrealitky.cz

**Lists**
- `https://www.bezrealitky.cz/vypis/nabidka-prodej/{byt|dum}/moravskoslezsky-kraj?page=N`, with pages starting at 1. This route is robots-allowed. The GraphQL API is robots-disallowed and not used.
- The slug maps to `filter.region="497"`, `location:"exact"`.
- MSK today: **54 flats (4 pages), 22 houses (2 pages)**, 15 per page. Stop at ceil(totalCount/15); a page past the end returns a 307 to the last page.

**Parsing** (`__NEXT_DATA__` → `props.pageProps.apolloCache`)
1. In `ROOT_QUERY`, take the `listAdverts({…})` key that has no `discountedOnly`; the other one is a 3-item teaser query.
2. Follow `list[].__ref` to `Advert:<id>`.

Advert fields:
- `id`, `uri` (the detail URL is `/nemovitosti-byty-domy/<uri>`)
- `price`, `surface`, `surfaceLand`, `disposition` (`DISP_2_KK`…)
- `gps{lat,lng}`
- `address(...)`: match the key by the prefix `address({"locale":"CS"`
- `type`: the import type

**Gotchas**
- Exclude the `OHNEMAKLER` and `INVESTUJ_DO_POLE` import types. There are none in MSK today, but keep the filter.
- `originalPrice` is unreliable: sometimes 0, sometimes below the price, sometimes above it while `isDiscounted=false`. Use our own price history.
- `datePosted` exists only on the detail page, and it is a **re-publish** time, not the creation time.

**Removal:** `/nemovitosti-byty-domy/<id>` returns **404** "Inzerát nenalezen" (`__NEXT_DATA__.page="/_error"`). It is identical for removed and never-existing IDs, so the removal date is our own `missing_since`.

**Cost:** 6 requests per pass.

### 10.3 RE/MAX — remax-czech.cz

**Lists**
- Use the SEO paths. The GET form 301-redirects to them anyway.
  - Flats: `https://www.remax-czech.cz/reality/byty/prodej/moravskoslezky-kraj/?stranka=N`. 144 total, 7 pages.
  - Houses: `https://www.remax-czech.cz/reality/domy-a-vily/prodej/moravskoslezky-kraj/?stranka=N`. 100 total, 5 pages.
- The form parameters behind those paths: `sale=1`, `types[4]` (flats), `types[6]` (houses), `regions[132]` (MSK).
- 21 cards per page. Every card's address is in MSK, so no GPS fallback is needed.
- **Sold items are included by default.** Parameter names are inverted: `?sold=1` *hides* sold, `?reserved=1` *hides* reserved.
- **Order:** active (newest first), then reserved, then sold. Items with equal sort keys swap places between requests, so dedupe by ID and check that the unique count equals the total.

**Card fields** (`div.pl-items__item`)
- `data-url` → `/reality/detail/<numericId>/…`. The numeric ID is our `external_id`; `/reality/detail/<id>/` resolves on its own.
- "(ID 923-NP00023)" is the agency reference.
- `data-price` holds the price. It reads "Prodáno" once sold, or "Cena na vyžádání v kanceláři" on request.
- `data-gps` is in degrees/minutes/seconds. Convert with d + m/60 + s/3600.
- The address gives the okres; the municipality is the part of the title after its last comma.
- Disposition and area come from the title. Houses have no disposition.

**Status**
- **Sold:** class `pl-items__item--sold` plus badge `tags__item--sold` "Prodáno".
- **Reserved:** not marked on the card. Find reserved IDs by set difference against `?reserved=1`. The detail page shows `tags__item--reserved` "Rezervace".
- MSK today: flats 41 sold / 13 reserved / 90 active; houses 13 sold / 15 reserved / 72 active.

**Detail page**
- The parameter table (`pd-detail-info__label/value`) gives floor, areas, building type, condition, ownership, energy class, municipality part and "Poznámka k ceně".
- There are no dates (only "K nastěhování"), no JSON-LD and no GPS (take GPS from the card).
- **Sold detail pages hide the price.** The last asking price must come from our own history, so the 4 h cadence matters.

**Lifecycle**
- active → reserved → sold (the badge stays visible in the list and sitemap for months) → **410 Gone** ("Nemovitost nenalezena").
- A bogus ID returns 404.
- Rule: a "Prodáno" badge seen before the listing disappears sets `SOLD_CONFIRMED`. A 410 without a badge sets `REMOVED` (withdrawn or unknown).

**Schedule**
- Every 4 h: full default lists, 12 requests.
- Daily: the `?reserved=1` lists, 12 requests.
- Detail: once for each new ID, and once on disappearance to confirm the 410.
- Total: about 95 requests per day.

**Cross-matching**
- The agency reference format is `^\d{3}-NP?\d{5}$`.
- Normalise by trimming, uppercasing, and stripping a leading `IDNES-` or `ID `. Keep leading zeros.

### 10.4 reality.bazos.cz

**Lists**
- `https://reality.bazos.cz/prodam/{byt|dum}/{offset}/`, with offsets 0, 40, 80…, 40 per page.
- These cover **the whole country**: bazos's location filters are robots-disallowed, so we filter by PSČ ourselves.
- Today: 9,146 flats (229 pages) and 8,231 houses (206 pages).
- Estimated MSK share: **~1,200 flats** (800–1,650) and **~700 houses** (400–1,000).
- **Order:** first the active TOP (paid) ads, about 5–8 pages, ordered by TOP expiry. Then everything else by date, newest first.
- **Past the end returns 404** with 0 cards. Stop on 0 cards, a 404, or offset ≥ total.

**Card fields**
- **ID:** `/inzerat/<id>/<slug>.php`. IDs rise over time.
- **Title** and a ~250-character snippet.
- **Price:** numeric, or text (Dohodou, V textu, Nabídněte, Zdarma). For text prices store `price_czk=null` plus `price_note`. Treat < 100,000 Kč as implausible.
- **Location:** `div.inzeratylok` gives the okres label and the PSČ.
- **Date** `[d.m. yyyy]`: the posting or renewal date. It is not reliable for TOP ads.
- **TOP flag:** `span.ztop`.
- **Seller:** `odeslatakci('rating','<user_id>','<phone_id>','<name>')`.
  - Store only salted hashes of `user_id` and `phone_id`, **never the name**.
  - `phone_id` groups agency accounts: one agency used 21 user IDs but one phone ID.

**MSK filter: PSČ → kraj** (`geo/PostcodeRegistry`)
- Dataset: Česká pošta `https://www.ceskaposta.cz/documents/d/guest/csv_cobce_psc-zip?download=true`.
  - A 215 kB zip: cp1250, `;`-separated, columns `psc;…;kodokresu;nazokresu;kodkraj;…`.
  - It is refreshed monthly. Bundle a copy in resources and refresh it monthly.
- MSK is `kodkraj=132`.
- Algorithm:
  1. Pseudo-PSČ 98765/98766 (Slovakia, abroad) → not MSK.
  2. Kraj set = {132} → MSK. Kraj set doesn't contain 132 → not MSK.
  3. Split PSČ (78386, 79305, 79351) → MSK only if the card's okres label is "Bruntál".
  4. PSČ unknown → fall back to the prefix rule `70000–74999 ∪ 79200–79599` and log a warning.
- The okres label matched the PSČ lookup on all 663 sampled cards.

**Free-text extraction** (title + snippet)

| | Disposition | Floor area | Land area |
|---|---|---|---|
| Flats | 96% | 85% | – |
| Houses | 53% | 53% | 17% |

Regexes (case-insensitive):
```
DISP  (?<![\d,.])([1-9](?:[.,]5)?)\s*\+\s*(kk|\d)(?!\d)|(?<![\d,.+])([1-9])\s?(kk)\b|\b(garsonk\w*|garsoni[eé]r\w*)
AREA  (?<![\d,.])(\d{1,3}(?:[  ]\d{3})*|\d+)(?:[.,](\d{1,2}))?\s*(?:m2|m²|㎡|m\^2|m\s?2(?!\d)|m[’'](?!\w)|metrů)
LAND  (?:pozem\w*|zahrad\w*|parcel\w*|CP)[^0-9]{0,25}?(\d{1,3}(?:[  ]\d{3})*|\d+)(?:[.,]\d{1,2})?\s*(?:m2|m²|㎡|m’)
```
For floor area, take the first AREA match between 10 and 1,500 m² that isn't the land value.

**Detail page** (fetched once for each new MSK ad, ~30 per day)
- The full description: the only place the house's land area and "bez RK" private-seller signals usually appear.
- Approximate GPS from the Google Maps link.
- `Last-Modified` (last edit) and `X-Robots-Tag: unavailable_after` (= posting or renewal + 60 days).
- No structured parameters.

**Seller type** (`seller_kind` + evidence)
- 3 or more active ads per `phone_id` → agency.
- Agency name regex: `s\.?\s?r\.?\s?o\.|a\.\s?s\.|realit|\bRK\b|re/?max|century|makléř|pobočka|holding`.
- Agency text: reference numbers or "provize".
- Private text: "bez RK", "RK nevolat", "přímý majitel".
- In the MSK sample, about 78% were agencies.

**Removal**
- **410**, or a **301** to `/inzeraty/<slug>/`, means gone.
- **A 404 that still renders the ad (`h1.nadpisdetail`) means live with a wrong slug.** Any slug works: bazos serves the ad under `/inzerat/<id>/x.php` too (HTTP 404 with the full page, no redirect; checked live on 2026-12-11, one request).
- **Stored URL: `https://reality.bazos.cz/inzerat/<id>/x.php`, never the seller's slug.** The slug is built from the title and can hold a name. The adapter, `recognize()` and `PiiRedactor.redactUrl` all write this form and accept any slug on input; `redact-stored` rewrites old rows. Every detail fetch is therefore a 404 that renders the ad; the adapter treats it as live (200 and 404 with `h1.nadpisdetail` are the same). Do not use the canonical link's slug for storage.
- **Ads expire after 60 days**, removed in batches some time after `unavailable_after`. A removal at or after that time is recorded as `removal_evidence='expired'`, **not as a probable sale**.
- Agencies often re-post under a new ID. Link re-posts by (`phone_id` hash, normalised title, price) in phase 2.

**Schedule**
- Every 4 h: the TOP block plus newest pages until a page of known IDs (~18 requests).
- Daily full sweep: 435 requests, ~15 min. Editing an ad doesn't move it in the list, so price changes and removals are seen daily.
- Removal checks: ~30 per day.
- Total: about 575 requests per day.

### 10.5 sreality.cz — adapter built, **disabled by default**

**Compliance.** Every route goes against Seznam's rules.
- robots.txt is `Disallow: /`, and even SeznamBot gets `Disallow: /api/`.
- Sreality's terms (in force from 4 March 2026, art. III.9–10) forbid systematic or repeated extraction of the database, "zejména prostřednictvím scrapování dat" ("especially by scraping data").
- Seznam has litigated over this (Seznam v. Valuo, VS Praha 3 Cmo 60/2020).
- The only compliant route is a written licence from Seznam (info@example.org).
- References: [terms](https://o-seznam.cz/napoveda/sreality/smluvni-podminky-sluzby-sreality-cz/pro-uzivatele-premium-4-3-2026/), [VS Praha 3 Cmo 60/2020](https://msp.gov.cz/documents/d/vrchni-soud-v-praze/si-334-2025-3cmo-60-2020), [import API (agencies only)](https://o-seznam.cz/napoveda/sreality/wp-content/uploads/sites/11/2024/10/import.pdf).
- The flag `SOURCES_SREALITY_ENABLED` stays `false` until the owner decides otherwise.

**Routes evaluated**

| Route | Result |
|---|---|
| JSON API | ✅ Complete, exact region, prices on every run. Undocumented; the old v2 API already died. |
| HTML pages | ❌ Redirect through the Seznam autologin, then land on the consent wall (`cmp.seznam.cz/nastaveni-souhlasu`), which only JS can pass |
| Sitemaps | ❌ No region, no price, `lastmod` is just the generation date, contains stale IDs |
| Saved-search e-mail ("hlídací pes") | New listings only, no removals; needs a user account. A possible fallback for alerts. |
| RSS / official data product | None found. The only official API is *import*, for agencies. |

**API recipe** (if enabled)
- Search: `https://www.sreality.cz/api/v1/estates/search?category_main_cb={1 flats|2 houses}&category_type_cb=1&locality_region_id=12&limit=2500&offset=0&lang=cs`.
  - MSK is `locality_region_id=12`.
  - `limit` above 999 is honoured, so it's **one request per category**. offset + limit must stay ≤ 10k.
- MSK today: **2,015 flats and 1,502 houses**, more than idnes.
- **Unknown parameters are silently ignored.** Always check `pagination.total`, and check that every item has `locality.region_id == 12`.
- List item fields:
  - `hash_id` (our `external_id`), `price` (0 means on request, so store null; 6.6% of items)
  - `price_czk_m2`, `category_sub_cb` (disposition or house type)
  - `gps` (accurate to the municipality), locality parts with `_seo` names
  - `discount_show`, `premise_id`
- Detail: `GET /api/v1/estates/{hash_id}`. It adds:
  - `usable_area`, `floor_number`, `building_type`, `building_condition`, `ownership`, energy class
  - `since` and `edited` (dates), `price_summary_old`, and the premise name and IČ
  - The broker's name, e-mail and phone are **not stored**.
- Canonical web link for people: `/detail/prodej/{byt|dum}/{sub}/{city_seo}-{citypart_seo|city_seo}-{street_seo}/{hash_id}`. It is not machine-checkable, because it hits the consent wall.

**Removal**
- The API returns 404 `{"status_code":404,…}` for both removed and non-existent IDs, with no date and no last price.
- So removal comes from list diffs.
- Guards on the list run:
  - fetched count = `total`
  - every item is in region 12
  - `total` is within ±20% of the previous run
- A detail 404 serves as confirmation.

**Cost:** 2 search requests per 4 h, plus one detail request for each new listing (~10 per run).
