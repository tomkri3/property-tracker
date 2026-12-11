# Phase 2: plan

_Written 2026-12-11, after phase 1 was completed (tags `p1-fixed`, `p1-fix-c`, `p1-fix-d`). The user asked to "continue with development". The rules from phase 1 still apply:
- subagents do the work;
- each package works in its own worktree and branch;
- traffic to listing sites stays minimal;
- nothing is pushed;
- the stack is left running with the schedule off._

## Goals
1. **One property, many listings.** Recognise the same flat or house across sites and re-posts. Statistics and the interest list then count properties, not ads.
2. **Better "probably sold" signal.** Don't count a re-post as a sale. Calibrate "removed ⇒ sold" against RE/MAX's confirmed sales.
3. **Our own web page** on the LAN: browse listings and properties, view the price history, manage the watchlist from a form.
4. **MCP server.** A Claude session can add and inspect watchlist entries directly.
5. **Selective re-fetch.** Re-fetch chosen listing pages, e.g. the 13 descriptions damaged by the earlier name redaction, without a full crawl.

## Work packages

| Wave | Package | Owns | Done when |
|---|---|---|---|
| 1 | **P2-A Property matching and relists** | new `property/**`, `V7__property.sql`, `R__60_property.sql`, lifecycle hook | Deterministic, explainable matching with evidence and confidence. A relisted removal is excluded from "probably sold". Admin `POST /api/admin/match-properties`. Testcontainers tests. |
| 1 | **P2-C Web UI** | new `web/**` (Thymeleaf + HTMX, server-rendered), templates, static assets, login | Pages: listings and properties with filters, property detail (all listings across sites with links, price-history chart, building features, map), watchlist (add URL, note, remove), removed / probably sold. Form login (credentials in `.env`); the API keeps the bearer token. |
| 1 | **P2-D MCP server + selective re-fetch** | new `mcp/**`, `api/admin/RefetchController` | MCP over streamable HTTP at `/mcp` (token): `add_to_watchlist`, `list_watchlist`, `remove_from_watchlist`, `search_listings`, `get_property`. `POST /api/admin/refetch-details` with explicit IDs, capped and robots-checked. |
| 2 | **P2-INT** | merge, deploy, live run | Merge in the order A, D, C. Match properties on the live data (no network). Re-fetch the 13 damaged descriptions plus listing 4995 (about 15 requests). Smoke-test the web UI over the LAN and the MCP tools. |
| 3 | **P2-MB Metabase** ∥ **P2-REVIEW** | `metabase/**` ∥ read-only | Dashboards: properties (deduplicated), cross-site duplicates by site pair, relists, sold calibration. Then a review of the phase-2 diff, then fixes. |

### Frozen interface between A and C/D: view `v_property`
One row per property:
- `property_id`, `property_type`, `disposition`, `usable_area_m2`, `land_area_m2`, `city`, `district`, `lat`, `lon`
- `listing_count`, `active_listing_count`, `sources text[]`
- `best_price_czk` (lowest active asking price), `max_price_czk`, `price_on_request`
- `first_seen_at`, `last_seen_at`, `status` (ACTIVE / REMOVED / SOLD_CONFIRMED)
- `top_floor`, `heating text[]`, `insulation`, `reconstructed`, `reconstruction_year`, `energy_class`
- `match_confidence`, `relisted`

`v_interest_properties` is the same, filtered by `interest_profile`. `listing.property_id` links a listing to its property.

### Matching rules (P2-A)
All rules are conservative and configurable, and every match stores its evidence:
1. **Same agency reference** (normalised "číslo zakázky") across sites gives a strong match.
2. **Same property type** within **≤ 25 m GPS**, with usable area within ±3% (or ±2 m²) and the same disposition when both are known. The threshold is wider for sources whose GPS is approximate (bazos), and then the price must also be within ±15%.
3. **No GPS:** same city, the same usable area, the same disposition, and the same land area for houses.
4. **Never** match across property types, and never merge two listings from the same source unless one of them is REMOVED (that case is a relist).

**Relist:** a new listing that matches a property whose other listing was removed within the last 60 days marks that removal as `relisted`.

## Assumptions
- **New libraries may be downloaded** for the new features: Thymeleaf, Spring Security, the MCP Java SDK, htmx, Leaflet. This is build tooling, not listing-site traffic.
- **Map tiles in the web UI come from OpenStreetMap**, loaded by your browser, with attribution and light use.
- **Live traffic in phase 2:** only the about 15 re-fetch requests in P2-INT, plus the small smoke tests. Still pending your approval: the remaining ~1,800 bazos listing pages and turning on the schedule.
- **Phase 3, later:**
  - bargain detection: below the median price per m² for the district, type and disposition;
  - alerts: need a Telegram bot token or SMTP details from you.

## Decisions still open (for the user)
- **Git history:** rewrite `phase-1` to remove real broker names and a phone number from commits `55df9f2` and `087c98d`. This is needed before any push.
- **Firewall:** the Docker Desktop rule allows ports 23000 and 28080 on all network profiles. Narrow it, or switch `BIND_ADDRESS` back to 127.0.0.1 when away from home.
- **Traffic:** the bazos listing-page backfill (~1,800 requests); enabling the 4-hourly schedule (~1,500 requests a day).
