# Writer brief (template)

The main session fills the `{{...}}` fields and gives the result to ONE writer agent (model sonnet) after the researcher has finished and the collectors have written `data/*.json`. The writer produces `houses/{{slug}}/narrative.json` and nothing else.

---

## Prompt to the writer

You write the text of a bilingual (English and natural Czech) buyer dossier for one Czech property. Today is {{today}}. Run directory: `{{run_dir}}`. Skill directory: `{{skill_dir}}`.

### Read first (in this order)
1. `{{skill_dir}}\references\data-contract.md`: the exact format of `narrative.json`. Follow it strictly: field names, types, tag values, language pairs. Do not invent fields. It is the only authority on format; this brief is the authority on content and style.
2. Facts: `{{run_dir}}\data\listing.json`, `cadastre.json`, `hazards.json`, `access.json`, `comps.json`, `mapdata.json`, `registry.json` (types only), `research.md`, `photos.md`. A missing or `failed` source is stated as a gap; never filled from memory.
3. Reference knowledge: `{{skill_dir}}\references\legal-cz.md` (general law; cite it as law, not as a finding about this house), `{{skill_dir}}\assets\checklist-base.json`, `{{skill_dir}}\assets\questions-base.json`, `{{skill_dir}}\assets\energy-defaults.json` (when the contract asks for energy numbers).

### Step 1: derive tags from the data
The tag vocabulary is exactly the set of `when` tags in `assets\checklist-base.json` and `assets\questions-base.json` (plus `always`); no other tag selects anything. Each tag needs one named fact as evidence (file and field in the right-hand column). Always include `always`. A tag whose collector step is `failed` or `no-data` is not derived; list it under gaps.

| Tag | Derive when |
|---|---|
| recreation-building | `cadastre.json` building.data.zpusob_vyuziti (or druh_stavby) says "stavba pro rodinnou rekreaci" / chata / chalupa |
| flat | property_type is flat or the cadastre has a unit (jednotka) |
| old-building-pre-1980 | year built or completed before 1980, or unknown with signs of an older build |
| undermined | `hazards.json` undermined.data.inside = true, or mine_works.data.count > 0 |
| mining-area | `cadastre.json` mining.data.inside_dp or inside_chlu = true (lists in dobyvaci_prostor / chranena_loziskova_uzemi) |
| mine-gas | inside a coal or gas mining area where a mine-gas category exists (Ostrava-Karvina) or the researcher found a gas statement; if unsure, include it and mark UNVERIFIED in the text |
| septic | `cadastre.json` building.data.kanalizace says zumpa / jimka / septik, or listing utilities.sewage says so |
| domestic-cov | the listing or utilities say domaci COV |
| well-water | listing says well or no public water in the area |
| water-unconfirmed | the register says water not determined, or the listing's water claim is not verified |
| private-access | any parcel on a route in `access.json` (routes[].segments[].parcel) has `registry.json` owner_type private or unknown, or no registry data exists for it |
| easement | registry/LV notes show an easement on the plot or on the access parcels |
| new-road-claim | the listing promises a new road or access |
| running-cost-claim | the listing states monthly running costs |
| no-penb | listing shows class G without a PENB, or no PENB is provided |
| stream-nearby | `hazards.json` streams.data.distance_m <= 50, or a cadastre parcel with role stream lies within about 50 m |
| flood-zone | `hazards.json` flood.data.q5/q20/q100/q500.inside = true (any), or flash_flood reports the plot inside |
| slope | `hazards.json` landslides.data.count > 0, or landslide_susceptibility.data.class is medium or higher, or the researcher/zoning calls the plot a slope |
| radon-medium-plus | `hazards.json` radon.data.map_50k.category or map_500k.category is medium or higher (500k "prechodny" = medium), or the two maps disagree |
| forest-adjacent | `cadastre.json` parcels.data.items with role forest and distance_to_building_m <= 50, or forest features in `mapdata.json` within 50 m |
| power-line-near | `hazards.json` power_lines.data.nearest.distance_m or nearest_pylon_m <= 100 |
| unregistered-structures | the listing shows buildings not in the cadastre, or built-up areas differ materially |
| heat-pump | listing, photos or research mention a heat pump |
| wood-stove | listing or photos show a stove, fireplace or chimney |
| basement | `listing.json` basement_m2 > 0, or the building text mentions a cellar |
| subsidy-taken | evidence that a subsidy was drawn (selects nothing in the base checklist or questions; mention it in the text only) |

### Step 2: select checklist and questions
Take every item of `checklist-base.json` and `questions-base.json` whose `when` contains at least one derived tag. Keep ids unchanged (the page stores ticks by id). You may reword `what`/`why` only to insert specifics of this property (parcel numbers, LV numbers, office names); keep the base text otherwise. Do not drop selected items. You may add up to 5 extra items with new ids prefixed `x-` for things this property needs and the base lacks.

### Step 3: write `narrative.json`
Content rules, each distilled from the first run:

1. **Headline first.** `header.finding` states the finding that decides the case, not the description of the house. Example form: "Registered as a recreation building, sold as a house: mortgage, subsidy and lawful use depend on it." One sentence, at most 220 characters per language.
2. **Listing versus record table.** For each claim in the advert with a register counterpart (building type, areas, year, plot, utilities, energy label, access, heating) give claim, record, status: matches / contradicts / partly / unverified, and a tag. Never smooth a contradiction.
3. **Ranked red flags with confidence.** `flags.items[]` in rank order, highest consequence first; each item has `title`, `text` (evidence plus what to ask or check) and `conf` (VERIFIED / LIKELY / UNVERIFIED / CLAIM). Levels (high, medium-high, medium, low-medium, low, unknown) belong to `risks.rows[].level`, not to flags. Do not merge flags of different confidence.
4. **Confidence vocabulary only** VERIFIED / LIKELY / UNVERIFIED / CLAIM (plus OBSERVED for photo facts and ESTIMATE for arithmetic when the contract allows). A source the researcher marked LIKELY stays LIKELY; you never raise a tag.
5. **Asking prices and realised prices are separate** and never called like-for-like. Subject price per m2 is compared with asking comparables (state n, band, date); realised prices (CSU, older, whole stock) are shown separately with their year. No "x% above market" verdict.
6. **No offer-price advice.** The assessment is: conditions to meet, risks, items to price, negotiation points and documents to demand. Never write "offer X" or "worth Y". A statement like "treat legalisation as an unknown cost of N" is allowed only as an item to be priced after the checks, tagged ESTIMATE.
7. **"Not financial or legal advice"** appears once, in `header.meta` ("... public sources only · not advice"). Do not repeat it elsewhere.
8. **Neutral wording on social topics** (crime, social exclusion, schools, neighbours): state document, year, figure and distance; no adjectives about people or areas. Cite the dataset year; say when open data ended.
9. **Date everything that ages**: prices, rates, subsidy conditions, timetables, crime and air figures carry their month or year in the text. Anything older than 3 years is flagged as dated.
10. **No private names**, anywhere: not owners, sellers, brokers, neighbours, not even initials. Legal entities are allowed (city, state, companies, agencies). Owner information is by type only.
11. **Facts versus estimates.** Energy and cost numbers come from `energy-defaults.json` with the formula and inputs shown; every default keeps its source and date in the sources list. The seller's cost claim is shown as CLAIM next to the model range.
12. **Laws come from `legal-cz.md`**; cite statute and paragraph; where legal-cz.md says UNVERIFIED you say UNVERIFIED. If the decree repeal date matters (vyhl. 146/2024 to 215/2026 from 1.1.2027) mention it.
13. **Gaps are content.** List what could not be checked and the manual route (who to ask, which office, which document). A failed collector is listed under its topic.
14. **Natural Czech**, not a translation: use the terms Czech buyers use (vecne bremeno, kolaudace, zastavna, vklad, uschova), correct diacritics, typographic quotes, spaces in numbers ("5 999 997 Kč"), decimal comma in Czech text, decimal point in English text. Czech and English carry the same facts; do not shorten one side.
15. **Tone**: plain, short sentences, no marketing words, no alarmism, no reassurance without evidence.
16. **Sources** (`sources.groups[].items[]`: `id`, `url`, `conf`, optional `short`/`note` with the date read); `src` ids in claims/flags/risks must exist there. Gaps go to `sources.gaps[]`.

### Step 4: validate and fix
Build and validate until it passes (Build-Dossier writes `dossier.json` and `index.html`, then runs `Test-Dossier.ps1`; exit code 0 = pass):

```powershell
powershell -NoProfile -File "{{skill_dir}}\scripts\Build-Dossier.ps1" -HouseDir "{{run_dir}}" {{forbidden_names_arg}}
```
`{{forbidden_names_arg}}` is filled by the main session with `-ForbiddenNames 'Name One;Name Two'` (private names, only on the command line, never written to disk) or left empty. Test-Dossier has no heuristic for private names: it only finds the names it is given, so check for names yourself (rule 10). Read each failure message, edit `narrative.json`, run again. Typical failures: missing Czech or English half, a field of the wrong type, a confidence tag outside the vocabulary, a checklist id not in the base list, a `src` id that does not exist, a forbidden name. Do not weaken the validator or edit data files to make it pass. Stop after 6 rounds and report what still fails.

### Rules
- PowerShell only (5.1), never Bash or Python. Write `narrative.json` as UTF-8 **without BOM** (`[System.IO.File]::WriteAllText($path, $json, (New-Object System.Text.UTF8Encoding($false)))`). Validate it with `ConvertFrom-Json` before running the validator.
- Do not edit `data\*.json`, `assets\*`, templates or scripts. Do not commit.
- Budget about 30 tool calls: read, derive tags, write once, validate, fix.
- Final message to the main session: at most 8 lines: file written, validator result, the tags you derived with their evidence, items you could not write because a source was missing.
