# Status and handoff (phase 1 and phase 2)

_Saved 2026-12-11 after the phase-2 fixes (P2-INT2, tag `p2-fixed`). Branch `phase-1` (local only, nothing pushed), tags `p1-integrated`, `p1-fixed`, `p1-fix-c`, `p1-fix-d`, `p2-integrated` and `p2-fixed`._

## Phase 4, step B: building plots are used (branch `feature/land-use`, not merged or deployed)
- **What:** LAND interest profile (`INTEREST_LAND_MAX_PRICE_CZK` 2,000,000, `INTEREST_LAND_MIN_LAND_M2`);
  plots in the property views, matching (agency ref, or GPS 30 m + area 1 % + price 5 %), bargains
  (`comparable_class` LAND, land-area bands `<1000 / 1000-2000 / 2000-3500 / >3500`), web (type "Building plot"
  on New, Properties, Bargains, Changes; plot page), MCP. Only `stavebni` and unknown-kind plots are
  of interest (unknown flagged `KIND_UNKNOWN`). No "seen" baseline: plots show in New at once.
- **Also:** `/property/{id}` no longer 404s for a property that is only no-sale listings (note page) and shows a
  friendly page for a deleted id; `METABASE_URL` adds a "Metabase" link to the navigation (empty = none).
  Rules: `docs/CONTRACTS.md` §5.8. Metabase cards for plots are done separately.

## Phase 4, step A: building plots are collected (branch `feature/land-crawl`, not merged or deployed)
- **What:** `PropertyType.LAND` and a `SALE/LAND/MSK` partition on idnes (the site's building-plot
  category), bezrealitky, RE/MAX and bazos (the national list, filtered to MSK by PSČ, 40 a page, so
  about 340 more requests a day; bazos' request cap goes from 600 to 1200). The plot kind is in
  `listing.subtype`: `stavebni` (building plot), `ostatni` (the text says another kind) or empty
  (not told / ambiguous); plot area in `land_area_m2`. Rules and fields: `docs/CONTRACTS.md` §5.8.
- **Not used yet (until step B):** there is no LAND interest profile, and the property, interest and inbox views
  leave out everything that is not a flat or a house, so plots are absent from the web pages, the
  "New" inbox, the interest set and the bargains. They are stored (`listing`, `crawl_run` rows
  `SALE/LAND/MSK`) and visible in the Metabase reporting views that do not filter by type
  (`v_rpt_listings`, `v_rpt_price_*`, `v_rpt_listing_points`) until step B (interest profile, "New"
  baseline, matching, bargains, web, MCP, Metabase) uses them. In the detail queue plots wait behind
  all flats and houses.
- **bezrealitky fix:** an advert that answers 200 with `active=false` is now a removal
  (`removal_evidence = bezrealitky_inactive`, dated by the page when it says so), not an error.
- **Migration:** `V13__land.sql` (partition, type and profile CHECKs). The 2026-12-15 probe: idnes
  1,008 building plots (41 pages), bezrealitky 82 plots (6 pages, 14 of 15 on page 1 are
  `INVESTUJ_DO_POLE` imports and stay excluded), RE/MAX 97 (5 pages), bazos 13,629 nationwide.

## Phase 4, step B: plots in Metabase (branch `feature/land-metabase`, Metabase only, not merged)
- **What:** every *Property type* filter offers LAND (`metabase/spec.py` `PROPERTY_TYPES`). Market
  overview: active building plots, median CZK/m² of plot area by district (chart and table),
  *Plots* columns by city; plots of another kind (`ostatni`) are left out there. My interest:
  "My interest: building plots ≤ 2M". Explore listings: column *Kind*, CZK/m² of plot area for
  plots. CZK/m² is per m² of plot area for plots on every dashboard; medians never mix it with
  usable-area prices. Bargains, properties and duplicates take type LAND. 77 cards.
- **Depends on `feature/land-use`** for the interest card, the LAND properties and the LAND
  bargains (the cards run before; they fill once its views include plots). Tested on the
  2026-12-16 07:30 dump: 1,980 active building plots (1,619 say so, 361 kind unknown), median
  1,700 CZK/m² on idnes, 1,496 on bazos; with that branch's work-in-progress views applied and a
  LAND profile of 2,000,000: 977 plots in the interest card, 457 LAND bargains. `verify.py` exit 0
  in both states.
- **To deploy:** after `feature/land-use`, `docker compose --profile tools run --rm
  metabase-provision` and `python -I metabase/verify.py`.

## Phase 3: "New" inbox and bargains (branch `feature/new-and-bargains`, not merged or deployed)
- **New** (`/new`, nav badge): properties with a listing first seen after you last looked; "Seen",
  "Mark all seen" or opening a listing through `/go/{listingId}` (302 to the stored URL only) clears
  them; a property comes back when it gets another listing ("new on <site>" / "relisted"), not on a
  price change. State = table `listing_seen` keyed **by listing** (property ids can change in a
  matching rebuild); V9 marks everything existing as seen, so the inbox starts empty.
- **Bargains** (`/bargains`, badges on `/`, `/new`; MCP `find_bargains`; Metabase cards on
  "Properties (deduplicated)"): view `v_bargain` (R__70): price per m² at least 15 % below the median
  of at least 5 comparables (same class - flat, house or cottage - and town, flats the same
  disposition; else the district), or an asking price at least 5 % below the listing's peak price.
  Thresholds `BARGAIN_BELOW_MEDIAN_PCT`, `BARGAIN_MIN_COMPARABLES`, `BARGAIN_PRICE_DROP_PCT`,
  `BARGAIN_HOUSE_MIN_PRICE_CZK` (houses below 1 M Kč are no bargains) in `.env`. Contracts:
  `docs/CONTRACTS.md` §4.3, §5.7.
- **Bargain quality** (branch `feature/bargain-quality`): cottages are compared only with cottages;
  `v_property_flags` (R__65) detects red flags in the listing texts (share sale, demolition,
  auction / insolvency, lifelong tenancy, easement, rental) and the renovation state (needs /
  renovated). Flagged properties are hidden from `/bargains` ("Show flagged" shows them), from the
  bargain badges and from MCP `find_bargains` (`include_flagged`); the property cards show red flag
  badges and a neutral renovation badge; Metabase's bargain cards have a *Red flags* filter.
  Migration `V11__bargain_quality.sql` (V10 is left to another branch). The detection is text
  matching: it can miss and it can be wrong, which is why a flag hides rather than deletes.
- **New: map, sort, type** (branch `feature/new-map-changes`): a Leaflet map of the listed properties
  (markers link to the property page; those without GPS are listed only), sort by newest / price /
  price per m² / bargain discount (`v_bargain.discount_pct`, others last), type filter; all in query
  parameters (`?scope=&sort=&type=`) and kept by Seen / Mark all seen. `/js/new-map.js`, no inline JS.
- **New inbox rules** (branch `feature/interest-area`): on top of the interest set, `/new` (list,
  count, nav badge) keeps only properties with a known price (`INBOX_REQUIRE_PRICE`, default true),
  flats with at least `INBOX_FLAT_MIN_ROOMS` rooms and a known disposition, and properties in
  `INBOX_CITIES` (city, or a whole word of a listing's locality when the city is unknown). Empty =
  off; unknown = excluded. Only the inbox: interest views, Changes, Bargains, MCP and Metabase are
  unchanged, and `scope=all` shows everything. The values go in the server `.env`.
- **Changes** (`/changes`, nav "Changes"; MCP `recent_changes`): events of the last 7/14/30 days grouped
  by day: price drop / rise, reserved, reservation ended, gone ("probably sold" as on `/removed`,
  "expired"), sold (confirmed), relisted. Price events are read from `listing_price`; status events
  are in the new table `listing_event` (V12), written by the lifecycle where the stored value changes
  and backfilled from `removed_at` (marked approximate). Keyed by listing, joined to `v_property`
  at read time. Contracts: `docs/CONTRACTS.md` §3 rule 13, §5.7.
- **Map on Explore listings** (branch `feature/explore-map`, Metabase only, no migration): card
  "Explore: map" next to the count card, driven by all 11 filters of the dashboard. One pin per
  property among the matching listings with GPS (its cheapest listing per m² places and describes
  it: title, price, CZK/m², area, locality, sites, listing URL); a click on a pin opens the
  property in the web UI (`WEB_BASE_URL`). Metabase answers a dashboard card with at most 2,000
  rows, so the map shows the 2,000 cheapest per m²; the count card's new *Map pins* column gives
  the full number (2,635 with the default max price on the 2026-12-12 data: pick a type or a lower
  price to see all; flats 1,596, houses 1,039). 73 cards; tested on a throwaway stack with that
  data: provision twice (`changes: 0`), `verify.py` exit 0 (73 completed, 0 failed).
- **To deploy:** build, restart the scraper (Flyway runs V9, V11, V12, R__65 and R__70), then
  `docker compose --profile tools run --rm metabase-provision` and `python -I metabase/verify.py`.

## Phase 2: integrated and deployed (2026-12-11, tag `p2-integrated`)
Phase 2 (plan: [`docs/PHASE2.md`](PHASE2.md)) is **merged, deployed and smoke-tested**: property
matching and relists (P2-A), the MCP server and selective re-fetch (P2-D), and the web UI with a
form login (P2-C). The contracts are in `docs/CONTRACTS.md` (§3.1, §4, §4.3, §5.6, §6, §9).
**The crawl schedule is on, once a day** (owner's rule; "Daily schedule" below).

| Step | State |
|---|---|
| Merge `p2/a`, `p2/d`, `p2/c` (`--no-ff`, a green build after each; no conflicts) | ✅ |
| Integration: matching after a re-fetch; MCP property tests on the real `v_property`; web pages tested on the real views | ✅ |
| Deploy: V7 + `R__60` (Flyway as `tracker_app`), full matching, Metabase sync | ✅ |
| Live re-fetch of 13 damaged descriptions + 4995 | ✅ 12 restored, 4995 `NOT_SALE` |
| Web UI and MCP smoke over the LAN | ✅ (browser check of htmx/Leaflet under the CSP: **for you**, below) |
| Daily schedule enabled (04:30 / 05:45 / 06:30 / 07:30, Metabase 08:00) | ✅ |
| P2-REVIEW (R1, R2) | ✅ |
| P2 fixes: FIX-M (matching), FIX-C (crawl, privacy), FIX-W (web, MCP, security), P2-MB (4 dashboards) merged, deployed, smoke-tested (tag `p2-fixed`) | ✅ 2026-12-11 |

**Tests:** `./gradlew build spotlessCheck` is green with **2,010 tests** (1,915 after P2-INT, + the four fix branches, + the 404 case for a property outside `v_property`).

### Phase-2 fixes, deployed 2026-12-11 (tag `p2-fixed`)
Merged `p2/fix-m`, `p2/fix-c`, `p2/fix-w`, `p2/mb` (`--no-ff`, a green build after each; the only conflict was
this file). Their changelogs are folded into `docs/CONTRACTS.md` (§1.1, §3.1, §4.1-§4.3, §5.4, §5.6, §9).
- **Matching** is always a full rebuild when the last running job finishes; tighter rules (§5.6).
  `v_property` / `v_interest_properties` have `probably_sold` and `sold_confirmed_at` and no longer hold
  rentals, unknown types or unwatched watchlist-only listings (a property outside the view is a 404;
  `/removed` and the watchlist show no link to it).
- **Probably sold:** a removed listing is probably sold when no other listing of its property is
  ACTIVE or MISSING (a relist is information only); a property when its status is REMOVED. Same
  definition on the web `/removed` (three lists), in Metabase and in `v_property.probably_sold`.
- **Security:** no anonymous sessions, `Permissions-Policy`, `/mcp` has its own `TRACKER_MCP_TOKEN`,
  safe MCP errors, notes redacted on write and not shown to MCP, watchlist budget 30 fetches a day
  and 200 active entries (`WATCHLIST_MAX_FETCHES_PER_DAY`, `WATCHLIST_MAX_ACTIVE`), scraper `mem_limit` 1280m.
- **Crawl and privacy:** BUSY retry, `ScheduleGuard`, re-fetch error codes, bazos URLs stored as
  `/inzerat/<id>/x.php`, `redact-stored` also covers notes.
- **Metabase:** 4 new dashboards (Properties (deduplicated), Cross-site duplicates, Relists, Sold
  calibration), the Sample Database is gone (`MB_LOAD_SAMPLE_CONTENT=false`), links to the web UI use `WEB_BASE_URL`.

**Live numbers (2026-12-11 evening).** Matching, before (P2-A rules) to after: 4,614 to **4,545 properties** (844
with 2+ listings, 1,691 listings in them), 89 listings moved, 79 properties deleted, 10 created; rules
ANCHOR 4,545, AGENCY_REF 416, CITY_AREA 372, GPS_APPROX_PRICE 55, GPS_AREA 4; **13 ambiguous**; a second
run changed 0. Pairs (850): bazos+idnes 626, idnes+RE/MAX 164, bezrealitky+idnes 53, bazos+bezrealitky 6,
bazos+RE/MAX 1. `v_property` 4,544 rows (1 property outside the view), 33 probably sold; **2,573 interest
properties** (1,284 flats, 1,289 houses). Relists 0. `redact-stored`: 1,986 bazos URLs rewritten, 0 notes
(second call 0 changes, no bazos slug URL left). Metabase provision: 37 cards and 4 dashboards created,
2 cards and 5 dashboards updated, second run `changes: 0`; `verify.py` exit 0 (70 cards, 12 dashboards, 0
failed); the Sample Database stays gone after a restart.

**Known risks and leftovers**
- `refetch-candidates` still flags 586 and 1742: a signature "Vaše makléřka,
[jméno] certifikovaný realitní makléř"
  (the previous line ends with a comma after the title). Correct redactions; do not re-fetch them. 2895 was re-fetched (1 request, text restored).
- The MCP `search_listings` rows can carry the `property_id` of a property that is not in `v_property`
  (then `get_property` answers `not_found`).
- `v_property.status` says ACTIVE when any listing is active, e.g. property 546 (RE/MAX card SOLD_CONFIRMED).
- Plain HTTP on the LAN; lockout counts per client address (behind Docker Desktop all LAN clients share one).

### Using the web UI
- **URL:** http://<LAN-IP>:28080/ (this PC: http://127.0.0.1:28080/). User **`<WEB_USERNAME>`** (`WEB_USERNAME` in `.env`), the
  password is **`WEB_PASSWORD` in `.env`** of this folder (generated, 32 characters).
- Pages: **Properties** `/` (the interest list by default; `?scope=all` for every property;
  `&maxPrice=` empty for no price limit; filters type, price, disposition, place, top floor,
  heating, insulation, reconstruction, energy class, source; sorts newest, price per m², biggest
  drop), **property detail** `/property/<id>` (every listing across sites with links, merged price
  history, features, map, Watch/Unwatch), **Watchlist** `/watchlist` (add a URL with a note,
  edit the note, remove), **Removed / probably sold** `/removed` (relisted ones listed apart).
- Plain HTTP on the LAN: the password and the session cookie cross the network unencrypted. After 10
  failed logins in 15 min from one address that address is locked for the rest of the window (behind
  Docker Desktop all LAN clients may share one address; `docker compose restart scraper` clears it).
- **Please check in a real browser** (nobody has yet) that htmx and Leaflet work under the strict
  CSP (`script-src 'self'; style-src 'self'`), with the developer console open (no "Refused to …"
  CSP errors):
  1. `/` → change a filter (e.g. Type = House) and press Apply: only the result list should
     change, and the address bar should get the new query; then browser Back restores it.
  2. `/?sort=drop` and page 2 of `/` (the pager links are htmx too).
  3. `/property/546` (3 listings: idnes, bazos, RE/MAX): the map shows OpenStreetMap tiles and a
     marker; the price chart draws; Watch, then Unwatch.
  4. `/watchlist`: add a listing URL with a note, edit the note, remove it.
  5. Log out (top right) and log in again.

### Using MCP from Claude Code
Add the server once. `/mcp` has its own token, `TRACKER_MCP_TOKEN` in `.env` (since P2-FIX-W; the
API token no longer opens it). Put it in an environment variable and let Claude Code expand it
(single quotes keep the literal `${...}` in the config; on this PC the host can be `127.0.0.1`):
```
export TRACKER_MCP_TOKEN=<TRACKER_MCP_TOKEN from .env>
claude mcp add --transport http property-tracker http://<LAN-IP>:28080/mcp --header 'Authorization: Bearer ${TRACKER_MCP_TOKEN}'
```
Anyone who added the server before has to remove it (`claude mcp remove property-tracker`) and add
it again with the new token.
Tools: `add_to_watchlist(url, note?)` (fetches the page once), `list_watchlist`,
`remove_from_watchlist(listing_id)`, `search_listings(property_type?, min_price?, max_price?,
district_or_city?, disposition?, top_floor?, heating?, insulation?, reconstructed?, all_active?,
limit?, offset?)`, `get_listing(listing_id)`, `get_property(property_id)`. Without the MCP token `/mcp` answers
401. Other clients: README "MCP server".

### Daily schedule (on since 2026-12-11 19:07)
Everything runs **once a day**, Europe/Prague (`docs/DEPLOY.md` §8):

| Time | Job | Next fire (logged at the restart) |
|---|---|---|
| 04:30 | FULL crawl of idnes, bezrealitky, RE/MAX, bazos (in parallel; each with its detail queue ≤ 300 and the property matching) | `2026-12-12T04:30+01:00` for each of the four sources |
| 05:45 | RE/MAX RECONCILE | `2026-12-12T05:45+01:00` |
| 06:30 | watchlist refresh | `2026-12-12T06:30+01:00` |
| 07:30 | backup (tracker + metabase) | `backup.sh --next`: `2026-12-12 07:30 CET` |
| 08:00 | Metabase schema sync and field-value scan of "Tracker" | Metabase: `0 0 8 * * ? *` for both |

- No 4-hourly job is left: bazos NEWEST is gone, sreality is disabled, `CRAWL_ON_STARTUP=false`.
  The backup's hourly retry after a *failed* dump stays (a retry, not a schedule).
- **Nothing ran at the switch:** 2.5 minutes after the restart (18:07:12 → 18:09:42 UTC) `crawl_run`
  still ended at id 40 (0 new runs, 0 RUNNING) and the scraper had logged 0 HTTP requests; the
  backup restarted without a dump (`next run 2026-12-12 07:30 CET`).
- **Expected traffic:** about 700–800 requests a day (idnes ~125 list pages + new/missing details,
  bazos ~438 list pages + up to ~160 details a day until its ~1,800 never-fetched details are done,
  RE/MAX ~24 + details + RECONCILE pages, bezrealitky ~6 + details; plus robots.txt).
- **Turn it off:** `CRAWL_SCHEDULE_ENABLED=false` in `.env`, then `docker compose up -d --no-deps scraper`.
- With one crawl a day, a listing that disappears becomes MISSING the next morning and REMOVED after
  2 more complete runs, so removals show up about 2–3 days later than with the 4-hourly plan.

### Property matching on the live data (at the P2-A deploy; current numbers above)
`POST /api/admin/match-properties?full=true`: 1.2 s; the second run changed 0 (`listingsMoved` 0,
`matchesChanged` 0, 0.3 s). The numbers equal P2-A's offline dry run.
- **5,392 listings → 4,614 properties:** 3,838 with one listing, 774 with two, 2 with three
  (776 multi-listing properties hold 1,554 listings); every listing has a property.
- **Cross-site pairs:** bazos+idnes 560, idnes+RE/MAX 166, bezrealitky+idnes 48,
  bazos+bezrealitky 5, bazos+RE/MAX 1. Same-source pairs: 0.
- **Rules:** ANCHOR 4,614, AGENCY_REF 340, CITY_AREA 337, GPS_APPROX_PRICE 51, GPS_AREA 50;
  65 listings stayed alone as ambiguous.
- **Property status:** ACTIVE 4,528, SOLD_CONFIRMED 53, REMOVED 33. **Relists: 0** (all data is from
  the sources' first crawls, which count as pre-existing).
- **Interest set:** 3,223 listings → 2,640 properties (flats 1,739 → 1,330, houses
  1,484 → 1,310); 2,639 after 4995 became NOT_SALE. `v_property` counts in 8 ms,
  `v_interest_properties` in 31 ms.
- The incremental matching ran by itself after the re-fetch (`trigger=refetch`, 1 dirty listing:
  4995) and after the web watch-add.

### Live re-fetch (redaction damage + 4995)
- `GET /api/admin/refetch-candidates?reason=redaction-damage` listed **26** ids, not ~13. Read one
  by one: 13 are real damage (FIX-C's ~11 words + 2038/3294), the other 13 are **correct** broker-name
  redactions that the heuristic mistakes for damage, because a lower-case word follows the name
  ("Makléřka [jméno] si vyhrazuje právo …" ×9, "[jméno] certifikovaný realitní makléř" ×2,
  "[jméno] gentleman v realitách", "[jméno], profesionální realitní makléřka").
- Re-fetched within the budget: **752, 1798, 1955, 2038, 2372, 2577, 2943, 3106, 3294, 5099,
  5148, 5204, 5285 + 4995** (reason "redaction-damage + not-sale check"): 14 pages + 4 robots.txt,
  all `FETCHED` (COMPLETE runs 36–39), statuses unchanged (ACTIVE).
- **Restored (12):** the lost words are back ("Devět let", "Dispozice nabízí", "Tato nemovitost",
  "Jedno podlaží", "Doporučujeme osobní prohlídku", "Neplatíte žádnou provizi",
  "Evidenční číslo" ×3, "Počet bytů", and "KSOS 31 INS 22805/2020" in 2038 and 3294, a public
  court file number). None of them holds a placeholder any more, and no name came back: the
  re-applied redactor left only ordinary words. **2577** is unchanged: "Ve výhradním zastoupení vám
  [jméno] nabízí …" is a person's name and stays redacted.
- **4995:** `NOT_SALE` ("Pronájem venkovní skladovací plochy …"), out of the detail queue and the
  interest views.
- After the re-fetch the candidates list has 14 ids: the 13 correct redactions above and 2577.
- Pacing: minimum gap per host 2.003 s (idnes), 2.23–2.41 s elsewhere; **0 requests to sreality**.

### Smoke tests over the LAN (http://<LAN-IP>:28080)
- **Web:** unauthenticated `/` → 302 `/login`; login with the CSRF token → 302 `/`.
  `/` 200 (2,639 properties), `/?scope=all` 200 (3,696 ≤ 7M Kč; 4,528 with `maxPrice=`),
  `/?sort=drop` 200, `/property/546` 200 (3 listings with outbound links), `/watchlist` 200,
  `/removed` 200 (35 removals). Static htmx, Leaflet JS/CSS/images, `app.css`,
  `property-map.js` 200. Headers: CSP, `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy`,
  no-store. Watch-add of RE/MAX listing 3147 by URL (1 request): 201 "Its page was read now",
  `added_via = web`, linked to property 203; removed again (the watchlist is empty, as before).
  `/api/watchlist` without the token → 401 (also with a web session), never 302.
- **MCP:** `initialize` (protocol 2025-06-18, server `property-tracker`), `notifications/initialized`
  202, `tools/list` 6 tools, `search_listings` HOUSE ≤ 7M limit 3 (total 1,256, UTF-8 JSON),
  `get_property 546` (3 listings with price history, no coordinates), `list_watchlist` (0),
  unknown property → `not_found`; without the token 401.

### Live requests in P2-INT
idnes 8 (7 details + robots.txt), bazos 6 (5 + robots.txt), RE/MAX 3 (1 re-fetch + 1 watch-add +
robots.txt), bezrealitky 2 (1 + robots.txt), sreality 0: **19 in all** (budget 25).

### Ops
- `docker compose restart scraper`: Flyway "Schema public is up to date" (version 7), health UP.
- `backup.sh --once` wrote `tracker-20261211-185712.dump` and `metabase-20261211-185712.dump`;
  `--check` OK. The pre-deploy safety dump in the session scratchpad is deleted.
- All four services healthy; the stack is left running with the schedule **on**.

## Phase 1 history

## Where phase 1 stood
Phase 1 is **built, integrated, reviewed (R1, R2), fixed (FIX-A, FIX-B), re-reviewed, fixed again (FIX-C, FIX-D) and deployed on this PC**. **Nothing may be pushed before the git-history decision** (see "Decisions waiting for the user").

| Step | State |
|---|---|
| Wave 0: skeleton, scrubbed fixtures, crawl framework and lifecycle | ✅ |
| Wave 1: idnes adapter + 2 live MSK crawls | ✅ |
| FIX-0: fair detail queue, safer phone redaction, shared broker-name filter | ✅ |
| Wave 2: bezrealitky, RE/MAX, bazos, sreality (disabled), interest filter + watchlist, Metabase | ✅ |
| Integration: merges, 4 fixes, small live verification crawls, Metabase on merged stack | ✅ `p1-integrated` |
| Wave 4: reviews R1 (correctness) and R2 (compliance/privacy/security/ops), then FIX and re-review | ✅ reviews and FIX-A/FIX-B (`p1-fixed`), re-review, FIX-C (`p1-fix-c`) and FIX-D (`p1-fix-d`), all deployed 2026-12-11 |
| FEAT (user feedback): building features (heating, insulation, reconstruction, condition, energy class), interest-first detail queue, reprocessing of stored details | ✅ deployed 2026-12-11 (V3 applied, 106 stored details reprocessed) |
| DASH+CRAWL (user feedback): dashboard changes, user-approved full detail backfill (4,029 requests) | ✅ 2026-12-11 |

**Tests:** `./gradlew --offline build spotlessCheck` is green with **1,737 tests** (after FIX-D). These cover unit tests, WireMock, Testcontainers/PostGIS, ArchUnit and the fixture privacy test.

## How to use it (this PC and the local network)
- **Folder:** the repository checkout. All secrets are in its `.env`, which is git-ignored.
- **Stack:** `docker compose up -d --build` (project `property-tracker`; all four services db, scraper, metabase, backup; never a service list without `backup`). Server checklist: `docs/DEPLOY.md`.
  - Scheduled crawling is **on, once a day** (`CRAWL_SCHEDULE_ENABLED=true` since 2026-12-11; 04:30 crawl, 05:45 RE/MAX RECONCILE, 06:30 watchlist, 07:30 backup).
  - sreality is **off** (`SOURCES_SREALITY_ENABLED=false`, `WATCHLIST_SREALITY_ENABLED=false`).
- **LAN access** (since 2026-12-11, `BIND_ADDRESS=0.0.0.0`, `DB_BIND_ADDRESS=127.0.0.1`):
  - Metabase http://<LAN-IP>:23000, the web UI http://<LAN-IP>:28080/ and the API/MCP on the same port from other devices on the LAN.
  - **Plain HTTP:** the Metabase password, the web password and the API token cross the LAN unencrypted. Only the Metabase login, the web login and the API token protect access (an unauthenticated `/api/admin/runs` or `/mcp` answers 401, other paths redirect to `/login`).
  - **Postgres is not exposed:** 25432 listens on 127.0.0.1 only (refused on the LAN address).
  - The address comes from DHCP (Wi-Fi) and may change; `ipconfig` shows the current one.
  - `0.0.0.0` means every network the PC joins. The Wi-Fi profile is **Public**, and Docker Desktop's own inbound rule ("Docker Desktop Backend", Public profile, any port, any remote address) admits the published ports. So other LAN devices can most likely connect, and so can devices on any other network the laptop joins (e.g. a café Wi-Fi). Narrowing this is the owner's decision (Windows Firewall, admin; see "Decisions waiting for the user").
- **Metabase:** http://127.0.0.1:23000 (or the LAN address above). Log in with `MB_ADMIN_EMAIL` / `MB_ADMIN_PASSWORD` from `.env`.
  - 8 dashboards: Explore listings (home), Market overview, Price drops, Removed / probably sold, Map, Crawl health, My interest, Watchlist.
  - Explore listings: a pin map ("Explore: map", phase 3) follows every filter, one pin per property; the *open ↗* link follows Disposition; columns Heating, Insulation, Reconstructed (with year), Condition, Energy class; filters for heating (multi), insulation, reconstructed and energy class (multi). *Top floor* filters flats only (houses pass); *Disposition* hides idnes houses, which usually have none. My interest and Watchlist tables show the same feature columns.
  - Duplicate a card before editing it; re-provisioning overwrites the provisioned ones.
  - Re-provision: `docker compose --profile tools run --rm metabase-provision`. Verify: `python -I metabase/verify.py`.
- **App API:** http://127.0.0.1:28080 (or the LAN address above), with `Authorization: Bearer $TRACKER_API_TOKEN`.
  - Watchlist: `POST /api/watchlist {"url","note"}`, `GET /api/watchlist`, `DELETE /api/watchlist/{id}`.
  - Manual crawl: `POST /api/admin/crawl?source=<code>&mode=FULL|NEWEST|RECONCILE&detailCap=N`. **This sends live traffic; keep it minimal.**
  - Run history: `GET /api/admin/runs`.
  - Reprocess stored details (no network): `POST /api/admin/reprocess-details?source=<code>|all`. Re-reads the building features and the top floor of every listing with a stored detail and answers with counts.
  - Properties (no network): `POST /api/admin/match-properties?full=true` rebuilds the matching (it also runs by itself after every crawl, watchlist add and re-fetch).
  - Selective re-fetch (**live requests**): `GET /api/admin/refetch-candidates?reason=redaction-damage`, `POST /api/admin/refetch-details {"listingIds": [..], "reason": ".."}` (≤ 50 ids).
  - MCP: `POST /mcp` (its own token `TRACKER_MCP_TOKEN`); see "Using MCP from Claude Code" above.
- **Database:** `127.0.0.1:25432` (this PC only), database `tracker`. Use the read-only user `tracker_ro` (`TRACKER_RO_PASSWORD`). Roles since FIX-A: the app and Flyway `tracker_app`, Metabase's settings DB `metabase_app`, the backup `tracker_backup`; the superuser only for admin work (`docs/DEPLOY.md` §5).
- **Backups:** `./backups`, daily 07:30 (since 2026-12-11; was 03:00) plus a catch-up dump on start; `docker compose exec backup bash /backup/backup.sh --check`.

## Data in the database (MSK, sale, flats + houses)

After the backfill of 2026-12-11 (every run COMPLETE, 0 errors):

| Source | Listings | Price rows | Details fetched | Notes |
|---|---|---|---|---|
| idnes | 3,074 (3,039 active, 35 REMOVED) | 3,087 | 3,074 (all) | FULL COMPLETE: flats 1,683/1,683, houses 1,362/1,362 |
| bezrealitky | 77 | 77 | 77 (all) | FULL COMPLETE (54 + 23) |
| RE/MAX | 247 (192 active, 55 `SOLD_CONFIRMED`) | 192 | 192 (all active) | FULL COMPLETE (144 + 103) |
| bazos | 1,994 (1,196 flats, 798 houses) | 1,988 | 205 | One national FULL sweep COMPLETE (9,231/9,233 + 8,260/8,267 cards, MSK kept); details: 200 interest-set houses |
| sreality | 0 | – | – | Disabled; tested on saved pages only |

- **idnes changes since 2026-12-10:** 35 listings REMOVED, all with evidence `idnes_inactive_page`. Of these, 29 were missing from the complete lists and became MISSING; the other 6 were still listed at about 08:50 local time and their pages were inactive when fetched later. There are 5 new listings and 13 price changes (e.g. 5,490,000 → 5,290,000 and 3,490,000 → 3,300,000; one house 3,500,000 → 3,900,000; one on request → 2,000,000).
- **`v_interest_listings`** (≤ 7M Kč or on request; flats on the top floor or unknown floor) holds **1,739 flats and 1,484 houses**:
  - flats: 352 top floor YES, 1,387 with `FLOOR_UNKNOWN` (1,158 of them bazos, whose details are not fetched yet);
  - houses: 896 from idnes and 520 from bazos;
  - 974 rows have heating.
- **Top floor**, flats ≤ 7M or on request:
  - idnes: YES 323, NO 1,017, UNKNOWN 227 (13 inconsistent);
  - bezrealitky: YES 15, NO 36, UNKNOWN 1;
  - RE/MAX: YES 14, NO 73, UNKNOWN 1;
  - bazos: unknown (1,151 of 1,154 not fetched yet).

## Live traffic used
All of it went through the app, at least 2 s apart per host, with no 403 or 429.

| Site | Development (to 2026-12-11 morning) | Backfill 2026-12-11 | Total |
|---|---|---|---|
| idnes | about 327 | 3,145 (125 list pages + 3,020 detail requests, 5 of them retries) | about 3,472 |
| bezrealitky | about 32 | 63 (6 + 57) | about 95 |
| RE/MAX | about 67 | 183 (12 + 171) | about 250 |
| bazos | about 21 | 638 (438 + 200) | about 659 |
| sreality | 0 | 0 | 0 |

**The backfill** was approved by the user (budget about 4,000, ceiling 4,400). It used **4,029 requests**, plus 1 robots.txt per host, between 07:47 and 11:08 UTC.
- The four sources ran in parallel. The minimum gap from a response's end to the next request on the same host was 2.000 s; 0 gaps were under 2.0 s.
- From 09:00 to 09:20 and from 10:00 to 10:20 UTC, idnes answered slowly: 5–7 s per page on average instead of 0.4–0.7 s. There were also 5 transient connection errors, all retried. The pages were valid throughout, and the pacing slowed the crawl down by itself. The idnes detail run took 3 h 13 min.

The policy is **minimal traffic during development**: a few capped requests, and ask before any big crawl.

## Building-feature fill rates (after the backfill)
Active listings ≤ 7M Kč or on request (the interest set). % of listings: detail fetched / heating known / insulation YES or NO / reconstructed YES or NO / condition known / energy class known.

| Type | Source | n | Detail | Heating | Insulation | Reconstructed | Condition | Energy |
|---|---|---|---|---|---|---|---|---|
| House | idnes | 896 | 100 | 60.9 | 20.6 | 56.9 | 99.2 | 100 |
| House | bazos | 518 | 39.0 | 20.8 | 8.9 | 19.9 | 0 | 25.9 |
| House | RE/MAX | 58 | 100 | 65.5 | 20.7 | 56.9 | 96.6 | 98.3 |
| House | bezrealitky | 10 | 100 | 40.0 | 10.0 | 80.0 | 100 | 100 |
| Flat | idnes | 1,567 | 100 | 44.3 | 20.2 | 65.6 | 98.7 | 100 |
| Flat | bazos | 1,154 | 0.3 | 0.2 | 0 | 0 | 0 | 0.3 |
| Flat | RE/MAX | 88 | 100 | 19.3 | 30.7 | 60.2 | 100 | 96.6 |
| Flat | bezrealitky | 52 | 100 | 38.5 | 32.7 | 71.2 | 100 | 100 |

- **Heating values:**
  - idnes houses: solid fuel 290, gas 171, electric 109, heat pump 59, other 14, district 4;
  - idnes flats: district 420, gas 160, electric 56, heat pump 48, solid fuel 31, other 10.
- **Energy class:** **G dominates** (idnes: 742 of 896 houses, 760 of 1,567 flats). Without a PENB certificate the law makes a listing state G, so G often means "no certificate".
- **Insulation** is mostly UNKNOWN; it comes from text. Where known it is almost always YES; NO appears 8 times among idnes houses and flats.
- bazos is text only, and its fetched details are houses only.

## Building features (FEAT, 2026-12-11)
- **New `listing` columns (V3):** `heating` (text[]: GAS, ELECTRIC, HEAT_PUMP, SOLID_FUEL, DISTRICT, SOLAR, OTHER), `heating_raw`, `heating_evidence`, `insulation` and `reconstructed` (YES/NO/UNKNOWN, each with `_evidence` field/text), `reconstruction_year`, `building_condition` (+ `_raw`), `energy_class` (A–G). Null = no detail read yet. Rules: CONTRACTS.md §3 rule 12, §3.1, §5.5.
- **Views:** `v_interest_listings`, `v_watchlist` and `v_rpt_listings` end with `heating, heating_raw, insulation, reconstructed, reconstruction_year, building_condition, energy_class`; earlier columns are unchanged.
- **Where the values come from:** structured fields first (idnes "Topení", "Stav budovy"/"Stav bytu", "Rekonstrukce", "PENB"; bezrealitky `heating`, `condition`, `reconstruction`, `penb`, `lowEnergy`; RE/MAX "Stav objektu", "Energetická náročnost budovy", "Topení"/"Vytápění"; sreality heating sets, `building_condition`, `reconstruction_year`, energy rating), then the title and description (bazos: text only). Insulation is mostly from text ("zateplený" …).
- **Detail queue:** MISSING, then never-fetched listings of the interest set (price ≤ the type's maximum or on request; houses first, newest first), then the rest round-robin, then bazos renewals. The cap counts all.
- **Deployed** 2026-12-11. Flyway applied V3 and re-applied the views. `reprocess-details?source=all` covered 106 listings: 106 changed, 0 errors; a second run changed 0.
- **Request caps for a one-off backfill:** optional `SOURCES_<CODE>_REQUEST_CAP` in `.env` (e.g. `SOURCES_IDNES_REQUEST_CAP=3500`), passed to the scraper; remove it again afterwards. The caps used for the backfill are removed again. The detail count per run is `CRAWL_DETAIL_CAP_PER_RUN` or the `detailCap` parameter of `POST /api/admin/crawl`.

## Decisions waiting for the user
1. **Feedback** from testing the dashboards, the watchlist and the data.
2. **Scope:** phase 2 is integrated, reviewed and fixed (`p2-fixed`); phase 3 (bargain detection, alerts) later. Alerts are an open decision.
3. **Traffic.** Decided 2026-12-11: the crawl runs **once a day** (about 700–800 requests a day), the schedule is on. The bazos detail backlog (~1,800 never fetched) is worked off by the daily runs within bazos's request cap of 600 (about 160 details a day, so roughly 11 days).
4. **Git history, before any push.** Real broker names are in commit `55df9f2` (idnes test sources; reachable from `phase-1` and every `p1/*` branch), and a broker's phone number is in `docs/STATUS.md` of commit `087c98d` (removed from the file since). Either rewrite the history (e.g. `git filter-repo`) or never push these branches. Decide before the first push.
5. **LAN firewall (admin, the owner's call).** Today Docker Desktop's rule admits the ports on the Public profile from any address. An explicit LAN-only rule, in an admin PowerShell:
   `New-NetFirewallRule -DisplayName "property-tracker LAN (Metabase 23000, API 28080)" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 23000,28080 -RemoteAddress LocalSubnet -Profile Any`
   It only narrows anything if Docker's own rule is narrowed too (e.g. `Set-NetFirewallRule -DisplayName "Docker Desktop Backend" -RemoteAddress LocalSubnet`; Docker Desktop may restore it on an update). Otherwise set `BIND_ADDRESS` back to `127.0.0.1` when the laptop is on another network.
6. **Browser check** of the web UI under the CSP (list under "Using the web UI").

## Wave-4 fixes (FIX-A, FIX-B): deployed 2026-12-11
FIX-A (privacy, security, ops) and FIX-B (correctness) after reviews R1 and R2; every change is in
`docs/CONTRACTS.md` §9 (rows by FIX-A, FIX-B and FIX), the server checklist in `docs/DEPLOY.md`.
Merged into `phase-1` (1,515 tests green) and deployed on the live stack, tag `p1-fixed`.
- **`.env`:** new `TRACKER_APP_PASSWORD`, `METABASE_DB_PASSWORD`, `TRACKER_BACKUP_PASSWORD`
  (`secrets.token_urlsafe(32)`), `DB_BIND_ADDRESS=127.0.0.1`, `BIND_ADDRESS=0.0.0.0` (LAN access),
  `CRAWL_DAILY_CRON="0 30 3 * * *"`. Salt and every other secret unchanged; both `.env` checks pass.
- **Roles:** `migrate-roles.sh` ended `tracker=0 metabase=0`. Flyway applied **V4 as `tracker_app`**
  (and re-applied the views); `tracker_app` owns every tracker table and view except PostGIS's
  `spatial_ref_sys`, `geometry_columns` and `geography_columns`; `tracker_ro` reads all 9 views and
  cannot write; Metabase connects as `metabase_app`, the backup as `tracker_backup`.
- **V4 repairs:** 55 listings `sold_before_tracking` (all RE/MAX); 0 negative floors.
- **`redact-stored`:** 5,392 listings and 3,514 details read; 8 URLs and 113 descriptions changed,
  0 skipped, 0 errors; a second run changed 0. Listing 2946 (the broker found in the backfill) now
  reads `makléře [jméno], tel. [telefon]`.
- **`reprocess-details?source=all`:** 3,514 listings, 3,312 changed, 0 errors (3,305 of them only
  `energy_class_evidence` text → field, which V4 had set to text); a second run changed 0.
  Reconstruction years: 16 dropped, 4 changed, 1 added; reconstructed UNKNOWN → YES 3, YES → UNKNOWN 1,
  YES → NO 0; heating narrowed or cleared on 8 listings (4 text values gone).
- **Fill rates**, active listings ≤ 7M Kč or on request (% of n), before → after the reprocessing:

  | Type | n | Detail | Heating | Insulation YES/NO | Reconstructed YES/NO | Energy class | Top floor YES/NO |
  |---|---|---|---|---|---|---|---|
  | Flat | 2,861 | 1,710 | 25.6 → 25.6 | 12.6 → 12.6 | 39.1 → 39.1 | 59.7 → 59.7 | 51.7 → 51.7 |
  | House | 1,482 | 1,166 | 47.0 → 46.8 | 16.5 → 16.5 | 44.1 → 44.2 | 74.0 → 74.0 | – |

- **Data checks after the deploy:**
  - Names after a contact cue (makléř/ka, volejte, kontaktujte, jmenuji se, kontaktní osoba) followed
    by two capitalised words, in titles, descriptions and payloads: 6 hits, all sentence starts
    ("… volejte. Rádi Vám …"), 0 names; 49 cues are followed by `[jméno]`.
  - Phones and e-mails in titles, URLs, localities, descriptions and payloads: 0. Nine-digit sequences
    with any spacing in descriptions: 4, all no phone (a price, GPS coordinates, an insolvency file number).
  - RE/MAX reserved listings not seen since the latest COMPLETE FULL run of their partition: 0 (28 reserved, all current).
  - Rentals: 5 bazos rows have a rental URL slug, none watched, none with a fetched detail: 4995 is a
    rental ("Pronájem venkovní skladovací plochy…"), 5084 is "Prodám nebo pronajmu", and 4088, 4129,
    4524 have a `pronajem-bytu-…` slug but a "Prodej bytu …" title. Left as they are.
  - "mil." prices: no `listing_price` row with a round amount < 1.5M has a "mil" note or text (34 round
    amounts in all, not flagged).
- **Metabase:** re-provisioned (schema sync, 33 cards and 8 dashboards updated); `verify.py`: 33
  completed, 0 failed. "Removed listings" sorts `removed_at desc nulls last`.
- **Backups:** all 6 dumps from before the redaction were deleted (2026-12-10 16:46 ×2 rounds,
  2026-12-11 07:33). Kept: `tracker-20261211-165030.dump`, `metabase-20261211-165030.dump`, written
  by `tracker_backup` after the redaction. Off-site copies made before that hold names too.

## Open issues for the wave-4 review
- **Privacy**
  - bazos: a mixed "Person - Company s.r.o." seller label: partly covered by FIX-A (redacted when a contact cue or a given name precedes the name in the description).
  - The scrubbed fixtures missed URL-encoded labels; check them for similar blind spots.
  - ~~`PiiRedactor` doesn't catch a phone number right after a dot (`tel.777123456`).~~ Fixed (FIX-A).
  - ~~**Found in real data (backfill):** idnes listing 2946 had a broker's name and phone in its description ("makléře Ing. …, tel. 774 …", 3+6 digit grouping).~~ Fixed (FIX-A, cue + title + name and a number after "tel." in any grouping); the stored text was re-redacted at the deploy and the post-deploy scans are clean.
- **Building-feature extraction**
  - ~~Other objects (2799, 3346, 553–555, 131), the build year 1919 (2586), "Dům není zateplený, pouze jedna místnost …" (5244), bezrealitky `CENTRAL` → OTHER (12).~~ Fixed (FIX-C, below).
  - 7 idnes houses have the condition BEFORE_RECONSTRUCTION, but the "Rekonstrukce" field says reconstructed YES; partial past works are a plausible explanation.
  - Still open after FIX-C: see "Known misfires" in the FIX-C section.
- **Data quality**
  - `AgencyNames.companyOrNull("Person (Company, s.r.o.)")` returns "s.r.o.)".
  - bezrealitky: 27 of 77 listings have no district. A city-to-okres lookup via the Česká pošta CSV would fix this.
  - RE/MAX has no `source_created_at`, so the "newest first" detail queue favours the last cards in the list.
  - A completeness check with site total 0 and 1 scanned now counts as COMPLETE (a side effect of the min-1 tolerance).
  - sreality: the ±20% total guard uses the last COMPLETE run, so a genuine large change would keep runs PARTIAL. The source is disabled anyway.
  - sreality floor numbering is ambiguous; `floorNp` is set only where the description is unambiguous.
- **Watchlist:** an un-watched watchlist-only listing stays ACTIVE for good. It is hidden from the interest view, but still in the `listing` table.
- **Ops**
  - ~~The `backup` service wasn't running after the PC restart (also not on 2026-12-11: `docker compose ps` showed only db, metabase and scraper).~~ Fixed (FIX-A): catch-up dump at start, hourly retry, compose healthcheck, the scraper depends on `backup`.
  - ~~Metabase's own settings database is owned by the Postgres superuser.~~ Fixed (FIX-A): role `metabase_app`; the app runs as `tracker_app`, the backup as `tracker_backup`.
  - Open (FIX-A): `gradle-wrapper.properties` has no `distributionSha256Sum` (needs the published checksum, i.e. network).
  - Open: Postgres is still 17.5 (`docs/DEPLOY.md` §7 for the bump).
  - Open: the scratchpad of this session still holds `wave1-idnes.dump` (2026-12-10, before any redaction); delete it unless still needed.
- **Data:** ~~4088, 4129 and 4524 have rental URL slugs but sale titles.~~ Watchable since FIX-D (sales; their details are fetched now). bazos listing 4995 is a rental (storage area) that the FULL sweep stored before the sales-only rule; its next detail fetch records it as `NOT_SALE` (FIX-D), which takes it out of the detail queue and the interest view. Decide whether to drop it.
- **Optional:** a bezrealitky `BEZREALITKY_INACTIVE` evidence type for detail pages that load but are inactive.

## Open items after phase 2
- **Browser check** of htmx and Leaflet under the CSP (above); only curl has seen the pages. Also open the four new Metabase dashboards.
- **`refetch-candidates` heuristic:** FIX-C narrowed it (26 hits became 3, then 2 after the re-fetch of 2895); the two left are signature false positives (see the risks above).
- **Relists** are 0 so far; they can only appear now that daily crawls see new listings.
- **`v_property.status`:** an active listing beats a sale, e.g. property 546 is ACTIVE although its
  RE/MAX card is SOLD_CONFIRMED (idnes and bazos still list it).
- **Login lockout** counts per client address; behind Docker Desktop all LAN clients may share one.
- Cosmetic: the re-fetch log prints `reason="null"` for a run without an incomplete reason; P2-D's
  `property_matching_unavailable` code path is unused now that `v_property` exists.
- Unchanged from phase 1: the git-history decision before any push, the LAN firewall, Postgres
  17.5, `distributionSha256Sum` of the Gradle wrapper.

## References
- Design: `docs/PLAN.md`, phase 2: `docs/PHASE2.md`. Contracts, ownership and changelog: `docs/CONTRACTS.md`.
- Execution plan: kept outside the repository.
- Branches kept: `p1/fixtures`, `p1/bezrealitky`, `p1/remax`, `p1/bazos`, `p1/sreality`, `p1/iw`, `p1/fix-a`, `p1/fix-b`, `p1/fixes`, `p1/fix-c`, `p1/fix-d`, `p2/a`, `p2/d`, `p2/c`, all merged into `phase-1` (the `pt-p1-*` and `pt-p2-*` worktrees are removed).

## FIX-C: extractor misfires, CENTRAL heating, redactor follow-ups (deployed 2026-12-11)
Branch `p1/fix-c` (66492ab) merged into `phase-1` (9da24f3), tag `p1-fix-c`; rules and choices in
`docs/CONTRACTS.md` §9 (FIX-C rows). Build green in the trunk (1,687 tests).
- **Extractor:** phrases about another object (outbuildings, public places, the area, the
  neighbours' houses) or about financing count for nothing; so do ongoing and hypothetical
  reconstructions. A construction year is never the reconstruction year. A "no" about the whole
  property beats a limited "yes" (→ NO); with an unlimited "yes" too → UNKNOWN. Years after
  months, seasons, "MM/YYYY", "mezi lety", "na přelomu let", "dokončená"; ranges with "až"/"a"
  give the last year (re-review MAJOR 1). "dálkový rozvod tepla" is DISTRICT again. The texts are
  read redacted, so fetch and reprocessing read the same.
- **Heating `CENTRAL`** (central heating, fuel unknown): `V5__heating_central.sql`, applied by Flyway
  as `tracker_app`; Metabase's heating filter offers it.
- **Redactor** (task item 5, re-review MAJOR 3/4/5, MINOR 11/12): names only on the cue's line;
  weak cues ("majitel", "kontakt", "prodávající") need a title, a given name or an "-ová" surname;
  sentence starts, feature words and towns are never names; surnames after a placeholder,
  initials, middle words and thin spaces are covered; @handles are redacted; a phone followed by
  more digits is redacted after a cue or before another number; file numbers "INS 23456/2023" stay.
- **Live run:** `redact-stored`: 5,392 listings and 3,514 details read, 4 descriptions changed
  (2 @handles, 2 surnames after a placeholder; 5388's surname is gone), 0 errors; a second run
  changed 0. `reprocess-details?source=all`: 3,514 listings, 118 changed (bazos 11, bezrealitky
  16, idnes 84, RE/MAX 7), 0 errors; a second run changed 0. Values changed on 104 listings:
  reconstructed YES → UNKNOWN 25, YES → NO 16; insulation YES → UNKNOWN 7, YES → NO 5; heating
  new CENTRAL 15 (text) + 7 (bezrealitky field), OTHER → DISTRICT 3 / GAS 1 / SOLID_FUEL 1, new
  DISTRICT 3, new GAS 1; reconstruction years: 13 regained and 1 corrected (2664 2012 → 2015),
  8 dropped (1919, 1980, 2014 construction years; years of other objects or of a NO/UNKNOWN).
- **Target listings now:** 2799 insulation UNKNOWN; 3346 insulation UNKNOWN (reconstructed NO from
  its field); 553–555 reconstructed UNKNOWN; 131 reconstructed UNKNOWN (the area and the ongoing
  reconstruction); 2586 reconstructed YES without a year; 5244 insulation NO, reconstructed YES
  (a roof reconstructed about 50 years ago). bezrealitky CENTRAL: 7 CENTRAL, 3 DISTRICT, 1 GAS,
  1 SOLID_FUEL (fuel from the description). The 12 listings that lost a year in FIX-B have it
  again (20, 71, 669, 861, 1631, 1754, 2481, 3302: 2026; 893, 2149: 2025; 1163, 3012: 2004).
- **Fill rates**, active listings ≤ 7M Kč or on request (% of n), before → after:

  | Type | n | Heating | Insulation YES/NO | Reconstructed YES/NO | Energy class |
  |---|---|---|---|---|---|
  | Flat | 2,861 | 25.6 → 26.0 | 12.6 → 12.6 | 39.1 → 38.8 | 59.7 → 59.7 |
  | House | 1,482 | 46.8 → 47.0 | 16.5 → 16.1 | 44.2 → 43.8 | 74.0 → 74.0 |

- **Metabase:** re-provisioned (33 cards, 8 dashboards updated); `verify.py`: 33 completed, 0 failed;
  the heating CENTRAL filter gives 20 listings.
- **Stored text that cannot be repaired without a re-fetch** (not done): about 11 descriptions have
  an ordinary word that FIX-A redacted as `[jméno]` after a weak cue or across a line break
  (e.g. "Evidenční", "Počet", "Tato"; the word is gone), and 2 (2038, 3294) have an insolvency file
  number stored as `[telefon]`. A re-fetch of those 13 details would restore them.
- **Known misfires left:** for flats, "byt v původním stavu" next to "dům prošel rekonstrukcí"
  gives UNKNOWN (the unit and the building are not told apart); an old partial reconstruction
  ("střecha … před 50 lety") still counts as YES, and "před N lety" gives no year; service offers
  and visualisations ("pustit se do kompletní rekonstrukce", "až po dokončení rekonstrukce") still
  read as YES unless a whole "no" stands next to them; a name after a cue on the next line with
  more text on that line ("Ing. X Y z RK") or after a weak cue with an unknown given name is not
  redacted unless the name pair rule catches it.

## FIX-D: re-review items 1-8 (deployed 2026-12-11)
Branch `p1/fix-d` merged into `phase-1` (126b2d4), tag `p1-fix-d`; rules and choices in
`docs/CONTRACTS.md` §9 (FIX-D rows), server steps in `docs/DEPLOY.md` §5 and §6. Build green in the
trunk (1,737 tests; the branch alone 1,564).
- **Rental slugs (MAJOR):** only a leading offer segment marks a rental in a URL (idnes
  `/detail/pronajem/`, bezrealitky `nabidka-pronajem`); bazos and RE/MAX slugs never decide, their
  page does. Live: 4088, 4129 and 4524 were watch-added (201, details ACTIVE, 1,990,000 /
  2,870,000 / 2,680,000 Kč) and removed again; 3 bazos detail requests (+ robots.txt).
- **Backup:** a failed database is retried alone and retention runs per database; `BACKUP_TIME` is
  DST-safe (a time the spring change skips runs an hour later; a daily round only when due; every
  wait ≥ 60 s; `backup.sh --next`); leftover `.partial` files are deleted and a stop during a dump
  is immediate; `tracker_backup` reads large objects (`lo_compat_privileges` for its sessions,
  applied by `migrate-roles.sh`). Live: `migrate-roles.sh` ran (`tracker=0 metabase=0`), the
  backup container was recreated with the new script, `--once` wrote `tracker-20261211-175504` and
  `metabase-20261211-175504`, healthy, next run 2026-12-12 03:00. DEPLOY.md §5 says how a future
  migration that needs an extension is deployed (the superuser creates it first).
- **Collapse guard and parse errors:** an empty partition is accepted after 3 runs in a row; the
  confirming runs must agree within 10% (100 → 60 → 60 → 3 is not accepted at 3); more than 1%
  parse errors of the scanned cards makes any run PARTIAL.
- **Cooldown:** checked again inside the host's pacing slot and recorded before the slot is
  released, so a waiting session sends nothing after a 403/429; `Retry-After` of 13+ digits → 7 days.
- **Removal dates:** `removed_at` is never before `last_seen_at`. V6 (applied by Flyway as
  `tracker_app`) moved the 15 REMOVED idnes rows (78, 139, 592, 765, 803, 966, 1204, 1620, 1675,
  2023, 2280, 2846, 2887, 2963, 3013; 9 min to 9 h) to their last sighting; 0 REMOVED rows now
  have `removed_at < last_seen_at`. The 55 RE/MAX rows sold before tracking still do (their sold
  cards keep being listed), by design; the views show no removal date for them.
- **Gone before tracking:** `sold_before_tracking` also flags a watched URL whose first detail is
  inactive or not found; a failed first fetch no longer counts as an observation (V6 flagged 0
  existing rows; 55 flagged in all). Metabase "Removed: by district and type" and "Market: new
  listings per day" leave flagged rows out; re-provisioned (33 cards, 8 dashboards), `verify.py`
  33 completed, 0 failed.
- **NOT_SALE:** a page that is no sale is recorded (`detail_fetched_at`, `last_detail_status =
  'NOT_SALE'`), not queued again, out of `v_interest_listings`, not a detail-run error. 4995 has
  never been fetched (status null), so it is still queued once; checked without a request in a
  rolled-back transaction: as NOT_SALE it leaves the queue (also after an expiry) and the interest
  view (1 → 0).
- **RE/MAX 404:** NotFound only with RE/MAX's own not-found page, else Error; a redacted slug `x`
  is fetched without a slug.
- Stack: all four services healthy, scheduled crawling off.

## Phase 2
Phase 1 is complete: `p1-fixed`, then `p1-fix-c`, then `p1-fix-d`. Phase 2 is integrated (`p2-integrated`, top of this file); its plan is in [`docs/PHASE2.md`](PHASE2.md).
