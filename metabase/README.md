# Metabase dashboards

Metabase runs in the compose stack (`metabase` service, published on
`http://127.0.0.1:${METABASE_HOST_PORT}`, default **http://127.0.0.1:23000**). Everything in it
is created by a script, so a fresh instance is set up the same way each time.

## Credentials

All in the repository's `.env` (git-ignored; documented in `.env.example`):

| Key | Used for |
|---|---|
| `MB_ADMIN_EMAIL`, `MB_ADMIN_PASSWORD` | the Metabase admin login (created on the first provisioning run) |
| `TRACKER_RO_PASSWORD` | Metabase's data connection "Tracker" (read-only role `tracker_ro`) |
| `MB_ENCRYPTION_SECRET_KEY` | encrypts the stored connection; never change it after the first start |
| `WEB_BASE_URL` (optional) | the web UI's address for the property links (`<WEB_BASE_URL>/property/<id>`); default `http://127.0.0.1:<APP_HOST_PORT>` (this machine only). Set the server's LAN address for other devices, then provision again |

`MB_ADMIN_PASSWORD` is only applied when the admin is created. If you later change it in Metabase,
change `.env` too, or provisioning cannot log in.

## Provision

With the stack running (`docker compose up -d`):

```
docker compose --profile tools run --rm metabase-provision
```

It waits for `/api/health`, runs Metabase's setup on a fresh instance (admin from `.env`, site
name "Property Tracker", locale `en`; anonymous tracking stays off) or logs in, deletes Metabase's
built-in **Sample Database** (it syncs every hour; its "Examples" collection goes to the trash),
creates or updates the "Tracker" connection (schema sync and field-value scan once a day at 08:00),
syncs it, and creates or updates the "Property Tracker" collection with its cards and dashboards.
"Explore listings" becomes the home page.

Run it again whenever this folder or `R__50_reporting.sql` changes. It is **idempotent**: cards
and dashboards are found by name in the collection and updated in place (dashcard ids are kept),
only when they differ from the spec, and items it made earlier that are no longer in the spec are
archived; a run right after another one ends with `changes: 0`. Items you create yourself are
never touched, but **edits to the provisioned cards are overwritten**: duplicate a card before
changing it. On the host, `python -I metabase/provision.py` does the same (it reads `.env`).

Metabase re-creates its Sample Database at every start unless the metabase service has
`MB_LOAD_SAMPLE_CONTENT=false` (docker-compose.yml); without it, provision again after a restart.

## Verify

```
python -I metabase/verify.py
docker compose --profile tools run --rm metabase-provision python -u /metabase/verify.py
```

Runs every card and prints `completed`, `failed` or `pending-view` per card, plus the row counts
of "Explore listings" with the max price at 5,000,000 for each property type, through the
dashboard's own filters, with the map's pins (every filter is wired to the map, its lat/lon
columns are typed as coordinates, every pin has them, and there are as many pins as the count
card's *Map pins*, or 2,000). It then runs every card once more through its dashboard (checking
the filter mappings), runs the property dashboards through their filters with consistency checks
(pairs per site pair = rows of the pair table; Rule = CITY_AREA and a site pair agree across
cards; the interest-property table has as many rows as its count; the relist table shows its
empty state while there are none), prints the key numbers, and checks that no sample database
is left and that the "Tracker" jobs run daily. The exit code is 1 only if something failed.

**Plots (LAND checks):** every dashboard's *Property type* filter offers every type of
`spec.PROPERTY_TYPES`; there are active building plots, and their count equals the plots per
district and the LAND rows by source on "Market overview"; the Map has plots with GPS
(`v_rpt_listing_points`); "Explore listings" with type LAND lists plots only, each with a kind
and, when priced and with an area, a CZK/m². "My interest: building plots" may be empty
until the interest views include plots (`feature/land-use`): the check then prints `0 rows` and
passes. With rows, they must be building plots or of unknown kind, within the LAND profile's max
price, and no more than the LAND interest listings.

## Dashboards

| Dashboard | Source |
|---|---|
| Explore listings (start here) | `v_rpt_listings`: active listings (flats, houses, plots) with their building features; filters for type, price, disposition, place, top floor (flats only, houses and plots pass), price on request, heating, insulation, reconstructed, energy class. Column *Kind*: for plots building plot / unknown / other, for houses the site's subtype. Every filter also drives the **map** ("Explore: map"): one pin per property among the matching listings with GPS (its cheapest listing per m² gives the pin and the tooltip; a plot's tooltip names its kind), a click on a pin opens `<WEB_BASE_URL>/property/<id>`; at most 2,000 pins, cheapest per m² first, the count card's *Map pins* gives the full number. Few plots have GPS (bazos never) |
| Market overview | `v_rpt_listings`: counts, medians by district, disposition and city, new listings. **Building plots**: *Market: active building plots*, *Market: building plots, median CZK/m² by district* (chart) and *Market: building plots by district* (count, building plot vs kind unknown, median price, CZK/m², plot m²), plus *Plots* columns by city and LAND rows by source. Plots that say another kind (`property_subtype` `ostatni`) are left out of every card here |
| Price drops | `v_rpt_listings`, `listing_price`: latest price below the first one (fills as crawls repeat) |
| Removed / probably sold | `v_removed_listings`, `v_property`: last asking price, days on market, discount; each removal as probably sold, still listed elsewhere (another listing of the property is still online), sold or gone before tracking; properties by outcome |
| Map | `v_rpt_listing_points`: pin map of listings with GPS (OpenStreetMap tiles) |
| Crawl health | `v_crawl_health`, `crawl_run` |
| My interest | `v_interest_listings` (package IW), `interest_profile`. **"My interest: building plots"**: the LAND rows of the interest set (profile `INTEREST_LAND_MIN_PRICE_CZK` / `INTEREST_LAND_MAX_PRICE_CZK`, default empty = no limit), building plots and plots of unknown kind, cheapest per m² of plot area first: price, plot m², CZK/m², kind, link, city, district, flags. Empty until the interest views include plots (`feature/land-use`) |
| Watchlist | `v_watchlist` (package IW) |
| Properties (deduplicated) | `v_property`, `v_interest_properties` (P2-A), `listing`: one row per flat, house or plot across sites; counts by type, status and district (*Active plots*), interest properties vs listings, the interest properties with links to each site's listing and to the web UI's property page, same property at different prices; filters type, source, listed on one / several sites. **Bargains** (`v_bargain`): type filter LAND shows plot bargains (*Compared as* LAND), with *Land m²* from `v_property` |
| Cross-site duplicates | `v_rpt_property_pairs`, `property_match`, `v_property`: pairs per site pair (chart and matrix), links per rule with median differences, confidence of the weakest link, ambiguous and refused listings, every matched pair side by side; filters type, rule (e.g. CITY_AREA, the weakest), site pair |
| Relists | `v_rpt_relists`, `listing`: relisted removals (re-posts) by site, days to relist, price at removal vs relist; zeros and a "No relists yet" row while there are none |
| Sold calibration | `listing`, `v_removed_listings`: removed (probably sold / still listed elsewhere) vs RE/MAX's SOLD badge per site, removals cross-checked with RE/MAX, other sites after a RE/MAX sale, days on market and first vs last price per outcome; N next to every rate, sold-before-tracking listings counted apart |

**pending-view.** Some views come from another package or a newer migration (`v_interest_*`,
`v_watchlist`, `v_property`, and the `v_rpt_property_pairs` / `v_rpt_relists` of `R__50` until the
app has re-applied it). While a view is missing, its cards are skipped (status `pending-view`, a
note takes their place on the dashboard) and provisioning still succeeds. Once the view exists,
run provisioning again to create them.

## Files

- `provision.py`, `verify.py`: the entry points (Python 3.12, standard library only).
- `mbapi.py`: settings (environment, then `../.env`), the API client, lookups.
- `spec.py`: the model (cards, text cards, filters, layout helpers), `PROPERTY_TYPES` (the values
  of every dashboard's type filter) and the plot helpers below.
- **Plots (LAND):** `land_area_m2` is the plot area; `usable_area_m2`, disposition and floors are
  null, so is `v_rpt_listings.price_per_m2`. `spec.m2_price()` gives CZK per m² of usable area
  for flats and houses and of plot area for plots (`plot_price_per_m2()`); never take one median
  over both: the count cards' *All* rows use `usable_price_per_m2()`, null for plots even where a
  view (the interest views of `feature/land-use`) puts the plot price into `price_per_m2`, and
  `spec.m2_order()` lists flats and houses before plots. The plot kind is `property_subtype`: `stavebni` building plot,
  `ostatni` another kind, null unknown (`spec.kind()` makes it readable); `spec.building_plot()`
  and `spec.no_other_plots()` keep building plots and plots of unknown kind, as the LAND interest
  profile does. Write `property_subtype is distinct from 'ostatni'`, never
  `not (... = 'ostatni')`, which drops the plots of unknown kind.
- `dashboards/*.py`: one module per dashboard, with the SQL of its cards.
- `../src/main/resources/db/migration/R__50_reporting.sql`: the `v_rpt_*` views the cards use
  (`v_rpt_listings`, `v_rpt_listing_points`, `v_rpt_property_pairs`, `v_rpt_relists`).

To add a card, add a `Card` to a dashboard's `layout` (names must be unique across dashboards),
declare its `{{template tags}}` in `tags`, then provision and verify.

**Pin maps** (`display="map"`, e.g. "Explore: map"): name the coordinate columns `lat` and `lon`;
Metabase infers type/Latitude and type/Longitude from these names when the card is saved, and
`map.latitude_column` / `map.longitude_column` name them too. Keep `map.pin_type` "markers": a
dashboard card gets at most 2,000 rows anyway, and without it Metabase draws 1,000 rows or more
as image tiles, without a tooltip per pin. The pin tooltip lists every column of the row
(formatted with the card's `column_settings`, but under the column's own name), so select only
what a tooltip should show. A click on a pin follows the card's `click_behavior`, whose
`{{column}}` placeholders take the clicked row's values.
