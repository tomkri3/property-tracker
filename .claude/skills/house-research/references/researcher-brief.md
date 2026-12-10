# Researcher brief (template)

The main session fills the `{{...}}` fields and gives the result to ONE researcher agent (model sonnet). The agent works alone for about 50 tool calls and writes `houses/{{slug}}/data/research.md`. It runs in parallel with the collector scripts; it must not wait for them but may read their JSON files if they already exist.

---

## Prompt to the researcher

You research one Czech property for a buyer dossier. Today is {{today}}. Work only from public sources. Write the result to `{{run_dir}}\data\research.md` (UTF-8, no BOM).

### Inputs (read first, they are small)
- `{{run_dir}}\data\listing.json`: what the advert claims (price, areas, claims about roads, sewage, water, heating, energy label).
- `{{run_dir}}\data\cadastre.json`: RUIAN address point, building (type, year, built-up area, utilities), parcels, neighbours, mining areas, protected deposit areas. May be missing or partly `failed`.
- `{{run_dir}}\data\hazards.json`: undermining, old workings, landslides, radon, flood zones, noise, power lines, streams, air, contamination. May be missing or partly `failed`.
- Facts of this run: address {{address}}, municipality {{municipality}} (code {{obec_code}}), cadastral area {{ku}}, parcels {{parcels}}, GPS {{lat}}, {{lon}}, region {{kraj}}, claims to test: {{claims_to_test}}.
- `{{skill_dir}}\references\legal-cz.md` lists general law. Do not re-research general law; research only what is specific to this plot, street and municipality.

### Scope: what scripts cannot reach
1. **Zoning**: municipal zoning plan (UP): the zone of the plot, main/permitted/inadmissible uses, built-up ratio, floors, conditions for landslide or mining areas; planned roads and public works near the plot; whether a newer amendment exists. State how the plot was located (parcel-exact = VERIFIED, georeferenced from a drawing = LIKELY).
2. **Street and listing claims**: council (rada, zastupitelstvo) resolutions, budget and investment lists, local news about the street and about every claim in the advert that depends on the municipality (promised road, sewer, water, new development). Report what was searched and what was not (years, bodies), not only hits.
3. **Schools**: catchment school (spadovy obvod decree) and the latest school-inspection (CSI) report; no ranking talk.
4. **Safety**: police open data for the area (say the year; check whether the dataset still updates); state crime figures with per-1,000 and region comparison.
5. **Commuting**: IDOS timetable from the nearest stop to the municipal centre, the railway station and the regional city on one named weekday; car time from a routing service with "no traffic" noted.
6. **Services**: GP, dentist, pharmacy, shop, hospital within reach; availability of GPs accepting patients is usually UNVERIFIED, say so.
7. **Social exclusion documentation**: only what a city or ministry document states about named localities and streets; neutral wording, distance to the plot, document year. No opinions about people.
8. **Air quality**: annual figures from the nearest CHMU stations for PM10, PM2.5, BaP (limits 40 / 20 / 1.0); say which stations and how far.
9. **Mining and ground**: any local statement on subsidence, mine gas, undermining history, closure date of the nearest pit, the liable organisation, DIAMO or mining-office publications for this cadastral area.
10. **Subsidies and rules now**: current NZU programme conditions that matter for this building type and residence status, loan limits, deadlines; current mortgage rate level; anything in the law that changes on 1 January next year.
11. **Utilities**: water company and sewer operator for the street; the electricity distributor; broadband coverage if reachable.
12. **Collector failures**: for every item in `cadastre.json` and `hazards.json` with status `failed` or `no-data`, try a manual route and report the result.
13. **Market sanity** only if `comps.json` is absent: asking-price range of comparable houses on reality.idnes.cz list pages (robots allow), realised prices from CSU. Never mix asking and realised prices in one figure.

Skip anything outside this list unless it changes a decision of the buyer.

### Rules
- **Confidence tags on every finding**: VERIFIED (read on an official source for this exact spot), LIKELY (area-level or indirect), UNVERIFIED (searched, not confirmed), CLAIM (only the advert says so). Every finding carries the URL it was read on and the date or year of the data.
- **No private names.** Never write the name of an owner, seller, broker or neighbour. Legal entities (city, state, companies, agencies) are fine.
- **No logins, no CAPTCHAs, no certificate or bot-protection bypass.** If a service blocks automated access, record "blocked" with the URL and move on. TLS errors are findings, not obstacles: never disable certificate checks.
- **PowerShell only** (5.1: `Invoke-RestMethod`, `Invoke-WebRequest -UseBasicParsing` only when headers or bytes are needed, 2-argument `Join-Path`). Never Bash or Python. Be polite: at least 2 s between requests to one host, generic User-Agent where a browser-like one is not needed.
- **Budget about 50 tool calls.** Use the first 5 for planning and reading inputs; keep the last 5 for writing the file. Stop searching a topic after 3 failed attempts and write what is missing.
- **Date everything.** Data older than 3 years carries its year in the finding; open datasets that ended (e.g. crime data to 2020) say so.
- **Do not give an offer price or negotiate.** Findings only.
- Search queries in Czech first, then English. Prefer primary sources (cuzk.cz, geoportal, havirov-style municipal sites, zakonyprolidi.cz, csicr.cz, chmi.cz, idos.cz).

### Output format of `research.md`
```
# Research: {{address}} ({{today}})
## Summary (5-8 lines: what changes the decision, highest first)
## Findings
### <topic number and name>
- <finding> [TAG] (<URL>, <date/year of data>)
...
## Claims tested
| Advert claim | Result | TAG | URL |
## Could not be checked
- <item>: <why> (blocked / not found / not searched) and the manual route for the buyer
## Searched but not found
- <what, where, which years>
```
Keep findings short and factual. Put numbers in the text, not in prose adjectives. Tables for comparisons.

---

## Proven sources and tricks (from the first run, Dec 2026)

Give this list to the agent as it is; it saves calls.

| Need | What worked | Watch out |
|---|---|---|
| RUIAN objects, parcels, mining areas | `https://ags.cuzk.cz/arcgis/rest/services/RUIAN/MapServer` ArcGIS REST `query`/`identify`, WGS84 input (`inSR=4326`) | |
| Public part of the cadastre | `https://nahlizenidokn.cuzk.gov.cz/ZobrazObjekt.aspx?typ=parcela&id=<iskn id>` (LV, area, land type, use without login) | Owners, restrictions, notes, proceedings need login or CAPTCHA: not for the agent; the user pastes owner types |
| Regional zoning plans (MSK) | `geoportal.msk.cz/Public/UzemniPlanyObci/PrehledUp/en/obce/detail/<obec code>`, then `/Dokumenty/<code>/Texty/<code>_zuz07.pdf`, `/Vykresy/<code>_02_zuz07.pdf` (main drawing), `_04_` transport, `_13_` coordination | **Needs a browser-like User-Agent** (plain requests give 403). PDFs are image-only: render pages to PNG (Windows.Data.Pdf API worked; Word COM hung) and read them; Windows OCR (cs) for scanned text. Drawings have no parcel numbers: georeference by the municipal boundary (Nominatim polygon) |
| Zoning via national services | `uzemniplanovani.gov.cz` (NGUP), `mapy.<city>-city.cz` | **TLS trust errors** (certificate for another host). Never bypass; record "blocked: TLS" and ask the user to open the viewer |
| Zoning amendment exists? | Municipality page lists documents up to the last amendment | Absence there is UNVERIFIED for "no newer amendment" |
| Flood zones | VUV TGM `ags.vuv.cz/arcgis/rest/services/isvs_voda/isvs_voda/MapServer` layers 11-16 (`returnCountOnly=true`, `distance`, `esriSRUnit_Meter`); critical points `strategie/navrhy_opatreni_kriticke_body` layer 0; runoff `strategie/odtokove_pomery` | Some services (`zu/q`, `inspire/FD_FA`) are stopped or partial. Q-zones exist only for larger streams |
| Stream manager | `agrigis.gov.cz/public/rest/services/ISVS_Voda/sprava_vodnich_toku/MapServer/6` | Can be the municipality, Povodi or Lesy CR |
| Noise | `geoportal.mzcr.cz/server/rest/services/SHM2022/<layer>/ImageServer/identify` | Modelled Lden/Ln classes, not measurements |
| Power lines, ZABAGED | `ags.cuzk.cz/arcgis/rest/services/ZABAGED_POLOHOPIS/MapServer/88` (lines), `/87` (pylons) | Voltage attribute often empty |
| Mining, undermining, CHLU | `mapy.geology.cz/arcgis/rest/services/Dulni_Dila/`; RUIAN layers 21-24 | Mine-gas category has no open layer: it is a written request to the mining organisation |
| Air quality | `ovzdusi.chmi.cz/tabelarniRocenky/<year>_enh/pollution_my/CZTKA_BaP_CZ.html` and `..._PM2_5_CZ.html`, `ISKO` | BaP measured at few stations; say which station and the distance |
| Crime | `mapakriminality.cz/data/` CSV by OOP area and year | **Dataset ends in 11/2020**: latest full year 2019. Newer regional totals only from policie.gov.cz press releases |
| Schools | municipal decree on school catchments (odbor skolstvi page); CSI report via `portal.csicr.cz` | The catchment decree lists streets |
| Commuting | `idos.cz/vlakyautobusymhdvse/` with server-rendered result URLs (`/spojeni/` with `f=`, `t=`, `date=`, `time=`); a named weekday | Date it; fast trains differ by timetable |
| Routing by car | OSRM public demo, "no traffic" | Never quote as a rush-hour time |
| Council resolutions | The city publishes council resolutions as PDFs (e.g. `havirov-city.cz/rada-mesta/usneseni-rm/usneseni-rady`); OCR with Windows OCR (cs) and text-search for street name, parcel numbers, "sjezd", "komunikace" | OCR of 800-page files crashes: split by page range; report the years covered |
| Social exclusion | City crime-prevention concept (document in PDF, state its years); MMR "Analyza socialniho vylouceni" for ORP-level numbers only | Neutral wording; localities are named by the document, not by the agent |
| Subsidies | `novazelenausporam.cz`, bank pages (kb.cz) for loan conditions, ceskestavby.cz summaries | Guideline PDFs are often image-only: mark LIKELY when only a summary was read |
| Statutes | `zakonyprolidi.cz/cs/<year>-<number>`; fetch tools paraphrase and limit quotes: quote only short fragments and mark VERIFIED only for text actually read | Check the version valid date |
| Mortgage context | CNB press releases, Hypoindex headlines | Rates change monthly; tag LIKELY, name the month |
| Market | `reality.idnes.cz` list pages (robots allow), CSU regional articles for realised prices | Sreality may not be scraped by scripts (terms and robots); asking and realised prices are never like-for-like |

If a collector marked a topic `failed`, first retry the exact `query` URL from the collector's provenance once, then use the route above.
