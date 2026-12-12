# sreality fixtures (adapter disabled by default; offline fixtures only)

These are synthetic fixtures. The values were anonymised for a public repository: IDs, names, street
and place names below municipality level, agency names, GPS, prices, descriptions and the broker block
are invented or shifted. Municipality, district and region are kept, because the MSK, PSČ and district
logic needs them. Status lines come from the saved response headers.

`<stem>.headers` holds the status line plus only Content-Type, Location, Last-Modified and X-Robots-Tag
(original header-name case, LF line endings).

**What the lists and the detail keep**
- Only the fields the adapter reads (`SrealityFields`, `SrealityDetail`, `SrealityAdapter`). Everything else
  of the API response is removed: images, labels and POI data, the `user` block, geometry, the premise's
  address and company data apart from name and IČ, and the status and meta fields of the list.
- Lists hold **40** items each and `pagination.total` is **40**.
- Compact JSON with ASCII escapes, one trailing newline.

**Anonymisation**
- `hash_id`: `9000000001` to `9000000080` in list order; the detail is `9000000006`.
- Agency (premise) IDs: `90000001` to `90000019`; the detail's agency is `Realitka Alfa s.r.o.`, IČ `00000000`
  (the fixture carries no IČ).
- Sub-municipal places (citypart, street): invented names from the list `Ukázková, Vzorová, Testovací,
  Modelová, Fiktivní, Smyšlená, Pokusná, Zkušební`; the SEO slugs follow them. Municipality, district and
  region are unchanged.
- GPS: rounded to 2 decimals plus 0.003 (same value for the same real point).
- Prices: each distinct price multiplied by a factor in 0.95 to 1.05 and rounded to 10,000; a price below
  7,000,000 stays below it and one above stays above. `0` stays "on request".
- Detail description: invented text of two paragraphs. `price_czk_m2` is recomputed from the new price.
- Titles (`advert_name`) are the platform's own template ("Prodej bytu 3+1 65 m²") and are kept.
- Detail: `status_code` only at the root (`result` holds the advert).

## Files

| Fixture | Status | Notes |
|---|---|---|
| `flats_msk.json + flats_msk.headers` | 200 OK | search, flats, MSK; first 40 items |
| `houses_msk.json + houses_msk.headers` | 200 OK | search, houses, MSK; first 40 items |
| `detail_9000000006.json + detail_9000000006.headers` | 200 OK | active flat, the 6th item of `flats_msk.json` |
| `detail_404.json + detail_404.headers` | 404 Not Found | removed listing: `{"status_code":404,"status_message":"Not found"}` |

## Expected values: lists

| File | pagination | results | First hash_id | First price_czk | First category_sub_cb | First gps | Last hash_id | price 0 (on request) | discount_show | All region_id |
|---|---|---|---|---|---|---|---|---|---|---|
| flats_msk.json | {"limit": 999, "offset": 0, "total": 40} | 40 | `9000000001` | 4730000.0 | 3+1 | 49.783, 18.223 | `9000000040` | `9000000012` | not in the list | 12 |
| houses_msk.json | {"limit": 2500, "offset": 0, "total": 40} | 40 | `9000000041` | 8260000.0 | Rodinný | 49.693, 18.283 | `9000000080` | `9000000063`, `9000000068`, `9000000069`, `9000000070`, `9000000074` | not in the list | 12 |

## Expected values: detail `detail_9000000006.json`

| Field | Value |
|---|---|
| hash_id | 9000000006 |
| advert_name | Prodej bytu 3+kk 82 m² |
| price_czk | 6180000.0 (`price_czk_m2` 75366) |
| category_sub_cb | 3+kk (value 6) |
| usable_area | 82 |
| floor_number | 0 |
| floors | null |
| underground_floors | null |
| building_type | Cihlová |
| building_condition | Novostavba |
| ownership | Osobní |
| since / edited | 2026-06-17 / 2026-12-09 |
| price_summary_old | 0.0 |
| locality | Petřvald, Karviná, Moravskoslezský kraj (region_id 12); GPS 49.833, 18.393 |
| premise.name / company_ic | Realitka Alfa s.r.o. / 0 (no IČ) |

- Floor convention is **not settled**: here `floor_number = 0` with "v přízemí" (ground floor) in the
  description, which reads like "patro" counting (ground = 0). Treat 0 as ground floor (NP 1).
- `premise.company.company_ic` is a JSON integer; the fixture holds the placeholder `0`, so no IČ is stored.
- `price_czk` is a float (`6180000.0`); list items with `price` 0 are price-on-request.
- `detail_404.json` body is exactly `{"status_code":404,"status_message":"Not found"}` (HTTP 404).
