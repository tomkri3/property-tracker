# house-research — design and interfaces

The skill turns one property listing link into a fixed-layout, bilingual (EN/CS) interactive dossier page, with as little agent work as possible.

## Pipeline (one run)

| # | Step | Who | Output (in `houses/<slug>/`) |
|---|---|---|---|
| 1 | Read the listing once in Chrome (any portal), plus optional photo review | main session (Chrome) | `data/listing.json`, `data/photos.md` |
| 2 | Collectors | PowerShell scripts | `data/cadastre.json`, `data/hazards.json`, `data/mapdata.json`, `data/access.json`, `data/comps.json` |
| 3 | Researcher (runs in parallel with step 2) | 1 Sonnet agent | `data/research.md` |
| 4 | LV numbers for parcels (public part of Nahlížení do KN) | main session (Chrome JS snippet) | `data/registry.json` (lv, land type) |
| 5 | Owner type, restrictions and transfers from the user's signed-in view | user pastes → main session | `data/registry.json` (types only, never private names) |
| 6 | Writer | 1 Sonnet agent | `narrative.json` |
| 7 | Assemble + render + validate | `Build-Dossier.ps1`, `Test-Dossier.ps1` | `dossier.json`, `index.html`; publishable builds also go to `dossiers/<slug>/<date>.html` + `latest.html` (committed) |
| 8 | Publish the artifact and declare `{db:{}, user:{}}` | main session | artifact URL |

`<slug>` = ASCII kebab case of street + house number + municipality, e.g. `pod-svahem-287-havirov`.
`houses/` lives at the repo root and is git-ignored. Runs can contain owner-type data and must not be committed by default.

## Hard rules

- **PowerShell 5.1 compatible**, never Bash or Python.
  - Use Invoke-RestMethod, not Invoke-WebRequest, unless you need headers or bytes; then add `-UseBasicParsing`.
  - 2-argument Join-Path only.
  - `@()` around results that may be empty.
  - `.ps1`/`.psm1` files containing non-ASCII characters must be saved as UTF-8 **with BOM**. Otherwise PS 5.1 reads them as cp1250 and mangles Czech text.
  - JSON outputs are UTF-8 **without** BOM. Use `Write-HrJson` from the module.
- **No personal data.** Never store or print names of private persons (owners, sellers, brokers, neighbours). Legal entities (city, state, companies, agencies) are fine.
- **Be polite to public services.** Use a generic User-Agent `house-research/1.0` with no personal data, retries with backoff, and at least 2 s between requests to a commercial portal.
  - Sreality must not be scraped by scripts (terms + robots; see `docs/PLAN.md` §10.5). A one-time manual view of a single listing in Chrome is fine.
  - Comparables come from reality.idnes.cz list pages, which robots allows (PLAN §10.1).
- **Every collected fact keeps its provenance:** the exact query URL and a status of `ok`, `no-data` or `failed`. A failed service must not stop the run. Record the failure and continue.

## Shared module `scripts/lib/HouseResearch.psm1` (owned by the orchestrator; use it, don't fork it)

| Function | Purpose |
|---|---|
| `Invoke-HrGet -Uri <string> [-Query <hashtable>] [-Raw] [-TimeoutSec 30] [-Retries 3]` | GET with UA, gzip, timeout, retries with backoff. Returns the parsed JSON, or the string with `-Raw`. Throws after the retries, quoting the start of a non-JSON answer. |
| `Invoke-HrPost -Uri <string> -Body <string> [-ContentType <string>] [-Raw] [-TimeoutSec 30] [-Retries 3]` | POST with the same policy. For Overpass, pass `-TimeoutSec` above the query's `[timeout:N]` (the 30 s default aborts it) and `-Retries 1`, letting the caller rotate mirrors. |
| `ConvertTo-HrLocal -Lat <double> -Lon <double> -OriginLat <double> -OriginLon <double>` | → `@{x; y}`, in metres, north up. `x = (lon−lon0)·111320·cos(lat0)`, `y = (lat−lat0)·110574` |
| `Get-HrDistance -Lat1 -Lon1 -Lat2 -Lon2` | Haversine distance in metres |
| `Write-HrJson -Object <obj> -Path <string> [-Depth 30]` | UTF-8 without BOM, `ConvertTo-Json -Depth`; creates the folder |
| `Read-HrJson -Path <string>` | Reads UTF-8 (BOM-safe) → object |
| `New-HrResult -Status ok|no-data|failed -Query <string> [-Data <obj>] [-ErrorText <string>]` | The standard provenance wrapper `{status, query, data, error, at}` |
| `Resolve-HrAddress -Street <string> -HouseNo <string> -City <string>` | RÚIAN address point for a listing address → `@{lat; lon; adresa; hits}` or `$null`. HouseNo may be "287", "287/7" or an evidence number ("č.ev. 1"). Used by `Invoke-Collectors.ps1` when `listing.json` has no GPS. |

## Data files the template consumes directly (fixed shapes)

These are produced by scripts and merged by `Build-Dossier.ps1` without passing through the writer.

### `data/mapdata.json` (Get-MapData.ps1)
```
{ "origin": {"lat","lon"},
  "plot": {"extent_m":250, "features":[{"k","n"?,"c"?,"a"?,"g":"line|poly|point","p":[[x,y],...]}]},
  "hood": {"extent_m":2000, "features":[...]},
  "pois": [{"name","cat","x","y","dist_m"}],
  "attribution": "© OpenStreetMap contributors (ODbL); parcels © ČÚZK" }
```
- Kinds `k`: building, road, path, rail, stream, water, forest, meadow, farmland, residential, industrial, allotments, park, cemetery, power, power_tower, fence, parcel.
- Parcels have `k="parcel"`, `n` = parcel number, `a` = area in m² and `c` = role. Roles: house, garden, own-other, stream, road, forest, neighbour.

### `data/access.json` (Get-AccessRoute.ps1)
```
{ "routes":[{"id":"A","to_name","to_class","length_m","vehicle":true|false,"xy":[[x,y],...],
             "segments":[{"parcel","iskn_id","length_m","ambiguous":bool}]}],
  "parcels":[{"parcel","iskn_id","area_m2","druh","vyuziti","xy":[[x,y],...]}],
  "own_or_public_only_connection": true|false|null,
  "notes":[ "..." ] }
```

### `data/comps.json` (Get-Comparables.ps1)
```
{ "source":"reality.idnes.cz", "fetched_at", "scope":{"municipality","okres","property_type","list_urls":[...]},
  "listings":[{"id","url","title","locality","area_m2","plot_m2","price_czk","czk_m2","subtype","lat"?,"lon"?}],
  "stats":{"municipality":{"n","p25","median","p75"}, "municipality_band":{"lo","hi","n","p25","median","p75"},
           "okres":{...}, "okres_band":{...}},
  "subject":{"area_m2","price_czk","czk_m2"} }
```
The band is ±40 % of the subject's usable area, rounded to tens of m².

### `data/registry.json` (main session, from Chrome + the user's paste)
```
{ "checked_at", "parcels": { "<parcel number>": {"iskn_id","lv","area_m2","druh","vyuziti",
     "owner_type": "own|city|state|company|private|unknown", "owner_entity": "<legal entity name or null>",
     "owner_count": n|null, "manager_entity": "<legal entity holding 'právo hospodaření s majetkem státu', e.g. Lesy České republiky, or null>",
     "restrictions":["..."], "other_records":["..."], "price_records":[{"proceeding","filed","entered"}]}},
  "building": {"cislo","druh_stavby","lv"}, "notes":["..."] }
```

## Data files only the writer reads (shapes defined by their scripts, documented in `references/sources.md`)

- `data/listing.json`: written by the main session from the Chrome step; shape in `references/chrome-steps.md`.
- `data/cadastre.json`: RÚIAN address point, building, parcels, neighbours, mining areas (DP), protected deposit areas (CHLÚ).
- `data/hazards.json`: undermining, old mine workings, landslides, radon (2 maps), flood zones, flash flood, noise, power lines, streams, air, waste and contamination.
- `data/research.md`: researcher findings with confidence tags and URLs.
- `data/photos.md`: photo observations.

## Narrative and dossier

The writer writes `narrative.json` per `references/data-contract.md` (owned by the template builder). It holds the bilingual text: headline, listing-vs-record, red flags, risk scorecard, legal sections, building and energy text, market text, neighbourhood, checklist selection, questions, assessment, sources and gaps.

`Build-Dossier.ps1` merges `narrative.json` + `data/*.json` into `dossier.json` (contract `house-dossier/1`). It renders `assets/template/*` into a single `index.html` and runs `Test-Dossier.ps1`.

## Confidence vocabulary (everywhere)

| Tag | Meaning |
|---|---|
| VERIFIED | read on an official source for this exact spot |
| LIKELY | area-level or indirect evidence |
| UNVERIFIED | searched, not confirmed |
| CLAIM | only the listing says so |
