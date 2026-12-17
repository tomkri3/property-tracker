# Data contract `house-dossier/1`

One house = one `narrative.json` (written by the writer agent) + `data/*.json` (written by scripts) -> `Build-Dossier.ps1` -> `dossier.json` + `index.html`. The renderer (`assets/template/`) shows **only** what is in `dossier.json`; every fixed UI string (labels, buttons, section titles, legend, default intros) lives in the renderer's bilingual dictionary. `Test-Dossier.ps1` enforces everything below. The regression fixture was an example dossier built by this skill; it is kept locally, not in the repo.

## 1. Types and conventions

| Type | Meaning |
|---|---|
| `Bi` | `{"en": "...", "cs": "..."}`. Both keys required and non-empty wherever a `Bi` is required. |
| `Val` | `string` (same in both languages, e.g. `"4 990 000 CZK"`) or `Bi`. Used for key-figure values and table cells. |
| `Conf` | `VERIFIED` `LIKELY` `UNVERIFIED` `CLAIM` (the four tags of design.md). `OBSERVED` and `ESTIMATE` are also accepted (photo notes, model text). |
| `Status` | `matches` `contradicts` `unverified` `partly` |
| `Level` | `high` `medium-high` `medium` `low-medium` `low` `unknown` |
| `Block` | `{ "h"?: Bi, "parts": [Part, ...] }`. `Part` has exactly one key: `p` Bi (paragraph), `sm` Bi (small paragraph), `an` Bi (assessment note, shown only in Assessment mode, prefixed "Assessment:"), `ul` / `ol` `[Item]`, `table` `Table`, `box` `{title: Bi, text: Bi}`. `Item` = `Bi` or `{t: Bi, x: Bi}` (bold lead `t`, then text `x`). |
| `Table` | `{ "cols": [{"h": Bi, "n"?: true (right-aligned number), "b"?: true (bold first-column style)}], "rows": [[Val, ...]] }`; every row has exactly `cols.length` cells. |
| `Columns` | array of 1 or 2 columns; a column is an array of `Block`. Two columns sit side by side from 900 px, stacked below. |

Text inside a `Bi` is **plain text**. No HTML. Two inline markers are allowed: `**bold**` and a confidence token `{VERIFIED}` `{LIKELY}` `{UNVERIFIED}` `{CLAIM}` `{OBSERVED}` `{ESTIMATE}` that the renderer turns into a chip in the reader's language (so write `... {LIKELY}` in both the `en` and the `cs` text). Quotes, `<`, `&` are written as they are; the renderer escapes everything.

Rules for text: no names of private persons (owners, sellers, brokers, neighbours); legal entities are fine. Listing text is paraphrased, never quoted. Czech terms of art (`LV`, `věcné břemeno`, `PENB`) may stay in the English text with a gloss.

## 2. `narrative.json`

Fixed section order and ids (the nav and the page follow this order): `top` (header + map) -> `claims` -> `flags` -> `risks` -> `legal` -> `energy` -> `market` -> `hood` -> `checklist` -> `questions` -> `assessment` -> `sources`. A missing section renders "not available for this property" (warning in the test, not an error); `contract`, `meta` and `header` are required.

```
contract   "house-dossier/1"                                   required
meta       { slug, brand, title, asOf, description, ... }      required
header     { finding, meta, keyFigures[] }                     required
map        { houseLabel?, hatch?, intro?, houseInfo?, towerNote? }
claims     { intro?, rows[] }
flags      { items[] }
risks      { intro?, rows[] }
legal      { parcelsTitle?, parcels[], parcelTotals[], parcelsNote?, registry?, columns }
energy     { photos, penb, calculator, renovation }
market     { chartNote, compare, readTitle?, readComparables[], contextTitle?, context[], an }
hood       { columns }
checklist  { select[], extra[], groups[], intro?, legacyDbKeys? }
questions  { select[], items[] }
assessment { intro?, risks[], conditions[], negotiation[] }
sources    { method, groups[], gaps[] }
footer     Bi, optional ({d} is replaced by meta.asOf)
```

### meta
| Field | Type | Notes |
|---|---|---|
| `slug` | string, required | ASCII kebab case `^[a-z0-9]+(-[a-z0-9]+)*$`, the folder name. Keys the checklist storage, so it must never change for a house. |
| `brand` | string, required | Short name shown in the top bar, on the map pin and the price chart ("Ukázková 12"). |
| `title` | string, required | The `h1` ("Ukázková 12, Vzorov"). Page `<title>` is `<brand> dossier`. |
| `asOf` | `YYYY-MM-DD`, required | Research date; shown in the default footer. |
| `description` | string, required, <= 700 chars | English; becomes `<meta name="claude:search">`. Say what the page contains and how it looks. |

### header
- `finding` (Bi, required): one-sentence headline, <= 220 characters per language. States the conflict between listing and record when there is one.
- `meta` (Bi, required): "Research as of ... · listing published ... · public sources only · not advice".
- `keyFigures` (3 to 8): `{ value: Val, label: Bi, flag?: true }`. `flag` colours the value red (use for red findings only). Typical: asking price, price per m² and what it equals, year built, registered use, plot offered vs on the LV, energy label.

### map
Optional texts for the map (the geometry comes from `data/mapdata.json`, routes from `access.json`, owner colours from `registry.json`):
- `houseLabel` (string): label of the house on the neighbourhood view; default `meta.brand`.
- `hatch` (Bi): legend text of the hatch overlay. **Present = the hatch layer exists** (use only when the whole extent lies in one area such as undermined/flood land). Absent = no hatch, no layer toggle.
- `intro` (Bi): sentence appended to the default hint in the info panel.
- `houseInfo` (Bi): panel text when the house pin is tapped (address, type, year, built-up area; listing figure for contrast).
- `towerNote` (Bi): text added after "Lattice pylon, N m from the house.".

### claims (id `claims`)
`rows[]`: `{ topic: Bi, listing: Bi, record: Bi, status: Status, conf: Conf }`. `listing` is a paraphrased claim (the renderer adds a CLAIM chip); `record` is what registers/photos show, with `conf` as its chip. Optional `intro: Bi` replaces the default text. Optional on every row: `src: [sourceId]`.

### flags (id `flags`)
`items[]` in rank order (index = rank): `{ title: Bi, text: Bi, conf: Conf }`. Typically 5 to 10.

### risks (id `risks`)
`rows[]`: `{ risk: Bi, level: Level, evidence: Bi, source: string | src: [sourceId], conf: Conf }`. `source` is short free text ("KN; RUIAN; OSM"); alternatively `src` ids resolve to the `short` label (or URL) of the sources. At least one of `source`/`src`. Optional `intro: Bi`. Level is for the plot itself; `conf` is how well the level is evidenced.

### legal (id `legal`)
1. `parcelsTitle` (Bi, optional; default "Parcels and neighbours") then a parcel table. `parcels[]`: `{ n: string (parcel number "100/2"), role?: Bi, druh?: Bi, note?: Bi }`. **The writer lists parcel numbers and prose only.** Build/renderer fill LV, area and land type from `data/registry.json` (then `cadastre.json`, then mapdata) by parcel number; `druh` overrides the Czech land type with a bilingual text. The order here is also the order of parcel chips and map label priority.
2. `parcelTotals[]`: `{ lv, note?: Bi }` adds a summary row per LV (area = sum of the listed parcels on that LV).
3. `parcelsNote` (Bi): reconcile advertised vs registered land.
4. `registry`: `{ title?: Bi, conf: Conf, checkedAt?: string, items: [Item] }`. Facts read in the signed-in land-registry view (owner **type**, encumbrances, protection, road-parcel owners, what is still open). Rendered as a box when `data/registry.json` exists; otherwise (or when `items` is empty) a "pending: owner, liens, easements" box is shown instead, with optional `pendingTitle`/`pendingText` (Bi).
5. `columns`: the legal blocks. Convention: column 1 = zoning, access road (routes with lengths and owners, legal nuance, what was searched), column 2 = what the recreation status means (permanent residence, change of use, mortgage, subsidies, wastewater) ending with an `an` part.

### energy (id `energy`)
- `photos`: `{ title?: Bi, intro?: Bi, items: [{ text: Bi, conf: Conf }] }`: text-only photo notes (use `OBSERVED` for what is plainly visible, `UNVERIFIED` for what is not shown). No photo is ever reproduced.
- `penb`: a `Block` on the energy label (what the label means, legal duty, what to ask for).
- `calculator`: `{ areaM2 (number > 0, required for the calculator), heatBand?, claimCzkMonth?, claimLabel?: Bi, note?: Bi, assumptions?: Bi, overrides? }`. Without `areaM2` the calculator shows "not available". `claimCzkMonth` draws the seller's claim on the scale. `note` = what is excluded + caveats; `assumptions` = the "Model and assumptions" box. `overrides` is a partial of the resolved parameter block below (deep-merged), e.g. `{"price":{"default":3.86},"scop":{"default":4.0}}`. `heatBand` selects another row of `heat_demand_by_insulation` (e.g. `"fully_renovated"`).
- `renovation`: `{ table: Table, note?: Bi }`, columns by convention: measure, cost CZK, saving, payback, subsidy.

#### Calculator parameter block (resolved by Build into `resolved.calculator`)
Defaults come from `assets/energy-defaults.json` (flat `key: {value, unit, source, as_of, note}` entries). Mapping (built-in fallback in brackets when a key is missing):

| Resolved field | From `energy-defaults.json` key |
|---|---|
| `heatDemand.values` / `default` | `heat_demand_by_insulation.value[heatBand]` -> `[low, mid, high]`, default `mid` (65/90/125 for `insulated_walls_other_unknown`) |
| `useFactor` `{"1","2","default"}` | `heating_use_factor_one_person` -> `"1"`; `"2"` = 0.85, `default` = 1.0 (built in) |
| `heatedShare` | `heated_area_share_of_usable_area` (1.0) |
| `scop.default` (range 2.5 to 4.5, step 0.05) | `scop_air_water_radiators.value.mid` (3.25) |
| `price.default` (range 1 to 12 CZK/kWh incl. VAT) | `electricity_price_blended_hp_tariff` (4.0) |
| `fixedMonthly.default` (0 to 3000, step 25) | `fixed_charges_default_yearly / 12` (575) |
| `hotWater` `{kwhPerPerson, standingKwh, hpCop, default}` | `dhw_electric_kwh_per_person` (760), `dhw_standing_loss` (200), `dhw_heat_pump_water_heater_cop` (3.0); `default` `boiler`/`hp` |
| `appliancesKwh` `{"1".."5"}` | `appliances_kwh_by_household_size` (1500/2300/3000/3500/4000) |
| `pv` `{max, step, default, yieldKwhPerKwp, selfUse, exportCzkPerKwh}` | `pv_yield` (1000), `pv_self_use_share.no_battery` (0.35), `electricity_export_price` (1.8) |
| `household` (1 to 5), `scaleMaxCzkMonth` (5000) | built in |

Model (shown to the reader in the sum box): heating kWh = demand x areaM2 x heatedShare x useFactor[n] / SCOP; hot water kWh = (kwhPerPerson x n + standingKwh) (/ hpCop for a heat-pump heater); appliances = `appliancesKwh[n]`; cost = kWh x price + 12 x fixedMonthly - PV saving, PV saving = kWp x yield x (selfUse x price + (1 - selfUse) x export).

### market (id `market`)
- `chartNote` (Bi): what the scatter shows (n, source, band, what is cut off).
- `compare` (Block): the "asking vs realised" explanation, usually `h` + `table` (statistics rows written by the writer from `comps.json` stats and any realised-price source) + `p`.
- `readComparables[]`: `{ id: string (a listing id in data/comps.json), name?: Bi, price?, area?, plot?, ppm?: string|number, text: Bi, url?, linkLabel? }`. Numbers default to the `comps.json` listing; give strings to override (e.g. `"105 (+50 basement)"`). These listings are highlighted blue on the chart and on the neighbourhood map. `readTitle` (Bi) overrides "Comparables read in detail".
- `context[]` (Bi list; mortgage rates, population, region, listing history) with optional `contextTitle`.
- `an` (Bi): assessment note.

### hood (id `hood`)
`columns`: blocks. Convention: column 1 = commuting (table: To, Public transport, How, Car) + small source note, school, doctors; column 2 = amenities (table: Place, Metres `n`, Note), crime (table + note, always with the age of the data), social exclusion, internet/mobile note. Distances: OSM straight line; the listing's own figures go in the note as `CLAIM`.

### checklist (id `checklist`)
- `select[]`: ids from `assets/checklist-base.json`. Unknown id = Build error. The writer picks the items whose `when` tags match this house.
- `extra[]`: house-specific items `{ id, group, when: [tags], what: Bi, why: Bi, cost: Bi | null }`.
- `groups[]`: `{ id, title: Bi }` for groups that are not one of the built-in ones. Built-in group ids (titles supplied by Build): `documents`, `offices`, `inspections`, `finance-insurance`, `contract`.
- `intro` (Bi, optional), `legacyDbKeys` (bool, optional, see Persistence).
- Ids are stable ASCII `^[a-z0-9][a-z0-9-]*$`, unique across `select` + `extra`, and **never renamed**: ticks are stored by id.

`assets/checklist-base.json` shape: a JSON array of `{ "id", "group", "when": ["tag", ...], "what": Bi, "why": Bi, "cost": Bi | null }`. Display order = `select` order, then `extra`; grouped by `group` in the order documents, offices, inspections, finance-insurance, contract, then custom groups. A cost containing a digit is shown with " CZK" appended.

`questions`: `select[]` ids from `assets/questions-base.json` (`[{id, when, text: Bi}]`) then `items[]` extra `Bi`s; resolved to an ordered list.

#### Persistence (renderer)
Ticks are saved to the user's account (`window.claude.use('db')`, collection `data/users/<userId>`, document id `<slug>__<itemId>`), falling back to `localStorage` key `hd-<slug>-checklist`, falling back to memory; the status line says which. `legacyDbKeys: true` additionally accepts plain `<itemId>` documents (written by the first, hand-built page) as ticked. The page declares `{db:{}, user:{}}` at publish time (main session).

### assessment (id `assessment`, shown only in Assessment mode)
`{ intro?: Bi, risks: [Bi], conditions: [Bi], negotiation: [{ point: Bi, evidence: Bi }] }`. Interprets findings; never recommends a price or a decision.

### sources (id `sources`)
`method` (Bi: what was queried, when, tag meanings, map accuracy); `groups[]` `{ title: Bi, items: [{ id, url, conf: Conf, short?: string, note?: Bi }] }`; `gaps[]` (Bi list: what could not be checked online). Source `id` is unique (`s1`, `s2`, ...) and is what `src: [..]` fields in claims/flags/risks refer to; unknown ids fail the test. `url` must start with `http(s)://`.

## 3. `data/*.json` (script output, merged without the writer)

Shapes are fixed in `references/design.md` (`mapdata`, `access`, `comps`, `registry`). Renderer details and the few optional additions:
- **mapdata**: parcel `c` roles `house garden own-other stream road forest neighbour`; aliases `own-track` (= own-other), `own-streambed` (own water, blue), `road-*` (= road) are accepted; unknown roles draw as a neutral parcel. Polygons may be nested one level (`[[[x,y]..]]`).
- **access**: routes are drawn with `vehicle: true` solid, others dashed, labelled "Route <id>: <length_m> m to <to_name>". `parcels[]` with `xy` that are not in mapdata are drawn as owner-coloured polygons.
- **registry**: `owner_type` must be one of `own city state company private unknown`. `owner_entity` may only be set for `city`/`state`/`company` (a legal entity); for `own`/`private`/`unknown` it must be `null` (test error otherwise). The map offers **Role / Owner** colouring when any parcel has an owner type; in Role mode road parcels are already owner-coloured.
- **comps**: optional additions the renderer uses when present: `subject.id` (the subject's own listing id, so it is drawn as the subject dot), `stats.*.median_price` (CZK, for the price-mode reference lines; otherwise the municipality band median price is computed from the listings), `listings[].url`. The band (`lo`/`hi`) shades the chart. The chart x-axis, y-axis and neighbourhood price markers (`lat`/`lon`) are derived from the listings. `source` is shown in the info panel.
- **cadastre** (optional): `parcels` (array of `{parcel|n, lv, area_m2, druh, vyuziti}` or an object keyed by number) is used only as a fallback for the parcel table. Nothing else of `cadastre.json` is embedded.

## 4. What Build does

1. Parses `narrative.json`; reads each existing `data/*.json` (invalid JSON is a Build problem).
2. Resolves `checklist.select` against `assets/checklist-base.json`, `questions.select` against `assets/questions-base.json`, and computes the calculator block (section 2, energy).
3. Writes `dossier.json`: `{ "contract", "generated" (yyyy-MM-dd), "narrative": <narrative.json verbatim>, "data": { "map", "access", "comps", "registry", "cadastre" }, "resolved": { "calculator", "checklist", "questions" } }`, compact, every `<` as `<`. The writer never copies the data blocks.
4. Renders `index.html` = `assets/template/shell.html` with `styles.css`, `app.js` and the dossier JSON (`<script type="application/json" id="dossier">`) inlined; app script last, wrapped in an IIFE.
5. Runs `Test-Dossier.ps1`; exit code 0/1.
`-Publishable` additionally strips owner-detail from the embedded registry (owner_entity of non-legal-entity owners, owner_count, restrictions, other_records, price_records) and the test applies forbidden names (case-insensitive) on every run: `-ForbiddenNames 'Name One;Name Two'` on the Build-Dossier command line (never written to disk), plus an optional `<HouseDir>\forbidden-names.txt` fallback (one name per line). Same inputs give the same bytes, except `generated`.

## 5. Hosting rules the test enforces

`index.html` starts with `<!DOCTYPE html>`; has `<title>` and `meta claude:search`; the embedded JSON parses and contains no raw `<`; exactly two `<script>` blocks, app last; no `src=`/`url(`/`<link href>` to any host except `fonts.googleapis.com` and `fonts.gstatic.com`; no `fetch`, `XMLHttpRequest`, `import()`, `eval`; size < 2 MB; no forbidden names. The page works with no theme set, in light and dark (`color-scheme: light dark`), at 400 px and 700 px without sideways scroll, and prints nothing extra. All data reaches the DOM through `textContent` or an escaping function.

## 6. Minimal annotated example

```jsonc
{
  "contract": "house-dossier/1",
  "meta": { "slug": "example-street-1-town", "brand": "Example Street 1", "title": "Example Street 1, Town",
            "asOf": "2026-12-09", "description": "Bilingual due-diligence dossier on a house ..." },
  "header": {
    "finding": { "en": "Sold as a family house; registered as a recreation building.", "cs": "Prodává se jako rodinný dům; v katastru je rekreační stavba." },
    "meta":    { "en": "Research as of 9 Dec 2026 · public sources only", "cs": "Stav k 9. 12. 2026 · pouze veřejné zdroje" },
    "keyFigures": [
      { "value": "4 990 000 CZK", "label": { "en": "asking price", "cs": "nabídková cena" } },
      { "value": "1985",          "label": { "en": "completed (cadastre)", "cs": "dokončeno (katastr)" } },
      { "value": { "en": "Recreation", "cs": "Rekreační" }, "flag": true,
        "label": { "en": "registered use", "cs": "evidované využití" } }
    ]
  },
  "claims": { "rows": [ {
      "topic":   { "en": "Building type", "cs": "Druh stavby" },
      "listing": { "en": "Family house", "cs": "Rodinný dům" },
      "record":  { "en": "Recreation building, č.p. 12. {VERIFIED}", "cs": "Rekreační stavba, č.p. 12. {VERIFIED}" },
      "status": "contradicts", "conf": "VERIFIED" } ] },
  "risks": { "rows": [ {
      "risk": { "en": "Legal access", "cs": "Právní přístup" }, "level": "high",
      "evidence": { "en": "All routes cross company land, no easement.", "cs": "Všechny trasy vedou přes pozemek společnosti, bez břemene." },
      "source": "KN; OSM", "conf": "VERIFIED" } ] },
  "legal": {
    "parcels": [ { "n": "100/2", "role": { "en": "House plot", "cs": "Pozemek domu" },
                   "note": { "en": "In the offer.", "cs": "V nabídce." } } ],
    "columns": [ [ { "h": { "en": "Zoning", "cs": "Územní plán" },
                     "parts": [ { "p": { "en": "Most likely zone BI. {LIKELY}", "cs": "Nejspíše plocha BI. {LIKELY}" } } ] } ] ]
  },
  "energy": { "calculator": { "areaM2": 84, "claimCzkMonth": 3400,
                              "claimLabel": { "en": "Seller's claim, one person", "cs": "Tvrzení prodávajícího, jedna osoba" } } },
  "checklist": { "select": [ "doc-lv", "doc-penb" ],
                 "extra": [ { "id": "con-esmt", "group": "contract", "when": ["private-access"],
                              "what": { "en": "Make a registered easement a condition", "cs": "Zápis věcného břemene jako podmínka" },
                              "why":  { "en": "Access depends on a private owner.", "cs": "Příjezd závisí na soukromém vlastníkovi." },
                              "cost": null } ] },
  "questions": { "select": [ "q-penb" ], "items": [ { "en": "Who is the beneficiary of the easement?", "cs": "Kdo je oprávněný z věcného břemene?" } ] },
  "sources": { "method": { "en": "...", "cs": "..." },
               "groups": [ { "title": { "en": "Land registry", "cs": "Katastr" },
                             "items": [ { "id": "s1", "url": "https://nahlizenidokn.cuzk.gov.cz/", "conf": "VERIFIED",
                                          "note": { "en": "signed-in view", "cs": "přihlášený náhled" } } ] } ],
               "gaps": [ { "en": "Easement content not public.", "cs": "Obsah věcného břemene není veřejný." } ] }
}
```
