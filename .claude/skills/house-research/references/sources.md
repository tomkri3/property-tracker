# Sources for the collectors (Get-Cadastre.ps1, Get-Hazards.ps1)

All endpoints are public ArcGIS REST services, queried with the module's generic User-Agent `house-research/1.0`. Layer ids were verified against each service's `?f=json` listing on 2026-12-09. Re-check them if a service returns "Invalid layer" (ids can move after a re-publish).

Common query parameters: `f=json`, `inSR=4326`, `outSR=4326`, `spatialRel=esriSpatialRelIntersects`, point geometry as `lon,lat`. A `distance` + `units=esriSRUnit_Meter` turns the point into a buffer. Nearest-feature distances are computed in the script from the returned geometry (planar approximation around the point, error well below 1 m at these ranges). Line and polygon geometry is requested with `maxAllowableOffset=0.00002` (about 2 m) to keep responses small. Czech locale pitfall: never format coordinates with `-f` (decimal comma breaks the query); the scripts use `[string]$double` (invariant).

## 1. RUIAN (CUZK) - `https://ags.cuzk.cz/arcgis/rest/services/RUIAN/MapServer`

Used by `Get-Cadastre.ps1`. No key, no User-Agent restriction seen. The service is generally fast (<1 s per query).

| Layer | Name | Used for | Fields read |
|---|---|---|---|
| 1 | AdresniMisto | nearest address point (buffer 60 m, fallback 250 m; nearest by haversine) | `kod, cislodomovni, cisloorientacni, cisloorientacnipismeno, psc, stavebniobjekt, ulice, adresa` |
| 3 | StavebniObjekt | the building (by `kod = address.stavebniobjekt`, fallback: nearest within 25 m) and neighbour buildings (buffer 60 m) | `kod, cisladomovni, identifikacniparcela, typstavebnihoobjektukod, zpusobvyuzitikod, castobce, dokonceni (epoch ms), druhkonstrukcekod, obestavenyprostor, pocetbytu, pocetpodlazi, podlahovaplocha, pripojenikanalizacekod, pripojeniplynkod, pripojenivodovodkod, vybavenivytahemkod, zastavenaplocha, zpusobvytapenikod, isknbudovaid` |
| 4 | Ulice | street name by `kod` (attribute query, no geometry) | `nazev` |
| 5 | Parcela | parcels within 30 m of the building outline (polygon geometry + `distance=30`) | `id (ISKN id), kmenovecislo, poddelenicisla, cisloparcely, druhcislovanikod, vymeraparcely, druhpozemkukod, zpusobyvyuzitipozemku, katastralniuzemi` |
| 7 | KatastralniUzemi | k.u. name and code at the point | `kod, nazev` |
| 11 | CastObce | part of municipality by `kod = building.castobce` (no geometry layer, attribute query only) | `kod, nazev` |
| 12 | Obec | municipality at the point | `kod, nazev` |
| 15 | Okres | district at the point | `kod, nazev` |
| 17 | VyssiUzemneSamospravnyCelek | region (kraj) at the point | `kod, nazev` |
| 22 | DobyvaciProstor | mining licence areas (DP) containing the point | `cislo, nazev, nerost, odkaz, kod` |
| 24 | ChraneneLoziskoveUzemi | protected deposit areas (CHLU) containing the point | `cislo, nazev, nerost, kod` |

Example: `.../RUIAN/MapServer/1/query?f=json&where=nespravny%20IS%20NULL&geometry=18.4243942,49.7987165&geometryType=esriGeometryPoint&inSR=4326&outSR=4326&spatialRel=esriSpatialRelIntersects&distance=60&units=esriSRUnit_Meter&outFields=*&returnGeometry=true`

**Code lists** are read at run time from the coded-value domains in the layer metadata (`.../MapServer/3?f=json`, `.../MapServer/5?f=json`), so labels follow the service. Snapshot (2026-12-09), for reference:
- Building `zpusobvyuzitikod`: 3 objekt k bydleni, 6 bytovy dum, 7 rodinny dum, 8 stavba pro rodinnou rekreaci, 18 garaz, 13 zemedelska stavba, 12 stavba pro vyrobu a skladovani, 19 jina stavba (30 values total).
- `typstavebnihoobjektukod`: 1 budova s cislem popisnym, 2 budova s cislem evidencnim, 3 budova bez c.p. i c.ev. (so c.p. vs c.ev. comes from this, NOT from the use).
- `pripojenikanalizacekod`: 1 pripoj na kanalizacni sit, 2 vlastni cistirna odpadnich vod, 3 zumpa/jimka/septik, 4 bez kanalizace a jimky, 9 nezjisteno. `pripojenivodovodkod`: 1 s vodovodem, 2 bez vodovodu, 9 nezjisteno. `pripojeniplynkod`: 1 plyn z verejne site, 3 bez plynu, 9 nezjisteno (+ 2x LPG/CNG variants). `zpusobvytapenikod`: 1 centralni domovni (kotel ve stavbe), 2 centralni dalkove, 3 lokalni, 4 jine, 9 nezjisteno and 11-39 fuel-specific variants.
- Parcel `druhpozemkukod`: 2 orna puda, 5 zahrada, 6 ovocny sad, 7/8 trvaly travni porost, 10 lesni pozemek, 11 vodni plocha, 13 zastavena plocha a nadvori, 14 ostatni plocha. `zpusobyvyuzitipozemku`: 7 koryto vodniho toku prirozene/upravene, 8 koryto umele, 14 draha, 15 dalnice, 16 silnice, 17 ostatni komunikace, 18 ostatni dopravni plocha, 26 jina plocha, 30 mez/stran.
- Parcel `cisloparcely` is already formatted ("2613/2"); `druhcislovanikod` 1 = stavebni (st.), 2 = pozemkova.

**Role guess** (parcels block, a heuristic, never ownership): `house` = id equals the building's `identifikacniparcela`; `stream` = druh 11 or use 7/8; `forest` = druh 10; `road` = use 14-18; `candidate-own` = touches the house parcel (ring distance <= 0.5 m) and is zahrada/orna/sad/TTP/ostatni; everything else `neighbour`. `touches_building` and `touches_house_parcel` use the same 0.5 m ring distance.

**Failure modes / limits**
- `dokonceni` is an epoch-millisecond date, usually 31 Dec of the year (RUIAN often only knows the year). Treat the year as the fact.
- `vodovod` is frequently "Nezjisteno", `kanalizace`/`plyn` can be outdated. Record, not proof.
- A RUIAN `layer/query` with a geometry on a layer without geometry (11, attribute tables) returns an empty set, not an error: use `-NoSpatial` attribute queries there.
- A building outline in RUIAN may be a DKM or a UKM source (`zdroj`), accuracy differs.
- Parcels with `nespravny` set are filtered out.
- The nahlizenidokn.cuzk.gov.cz site (owners, LV, liens) is bot-protected and NOT queried by scripts. LV numbers come from the Chrome step.

Human viewer: https://nahlizenidokn.cuzk.gov.cz/ (public part without login: `ZobrazObjekt.aspx?typ=parcela&id=<iskn_id>`), map viewer https://ags.cuzk.cz/geoprohlizec/ , mining register link per DP is in `mining.dobyvaci_prostor[].register_link`.

## 2. CGS mining enrichment (DP organisation and status) - `https://mapy.geology.cz/arcgis/rest/services/Dulni_Dila/Udaje_o_uzemi/MapServer`

Layers 14 (Dobyvaci prostor tezeny) and 15 (netezeny), point query, fields `klic, nazev_dp, surovina, nerost, stav_vyuz, organizace, ico`. Joined to the RUIAN DP by name in `Get-Cadastre.ps1`; if the join fails the organisation/status stay null (the call is optional). CHLU (layer 2) only carries `cis_cl, nazev_cl, surovina`, so the CHLU organisation is always null.

## 3. CGS (Czech Geological Survey) - base `https://mapy.geology.cz/arcgis/rest/services`

Used by `Get-Hazards.ps1`. Public, no key. Occasionally slow (2-5 s).

| Block | Service / layer | Query | Fields read |
|---|---|---|---|
| undermined | `Dulni_Dila/poddolovana_uzemi/MapServer/1` Poddolovana uzemi | point (distance 0); if no hit, buffer 1000 m for nearest | `id_sur_pod, nazev, surovina, stari, projevy, rozsah, presnost, dokument, verohodno, signatury, rok` |
| mine_works | `Dulni_Dila/dulni_dila/MapServer/0` (Dulni dila) and `Dulni_Dila/Oznamena_dulni_dila/MapServer/0` | buffer 1000 m, points | `nazev_dila, kategorie_dila, druh_dila, surovina, hloubka_delka_dila, ukonceni_provozu, katastr_nazev` |
| landslides | `Geohazardy/sesuvy_Geofond/MapServer/0` (point), `/1` (area); `Geohazardy/svahove_nestability/MapServer/0` (point), `/1` (area) | buffer 1000 m | `klic_ses, lokalita, klas, sakt, stav` / `nazev, aktivita, skupina, podskupina` |
| landslide_susceptibility | `Geohazardy/sesuvna_nachylnost/MapServer/0` | point | `struktura` (text; class derived: nizk = low, stred = medium, vysok = high) |
| radon | `Geohazardy/radon50/MapServer/1` (index 1:50 000) and `Geohazardy/radon500/MapServer/0` (1:500 000) | point | `radon_idx, radon_popis, hornina, typ_horniny, mapid` / `radon_inde, radon, hodnoty_rn, horniny` |
| waste | `Odpady/IUM/MapServer/0` and `Odpady/RROUM/MapServer/0` (Ulozne misto) | buffer 2000 m | all attributes of the nearest (heaps and mining-waste sites carry `nazev`, `druh`, `stav`) |

Radon index: 1 = low (nizky), 2 = medium/transitional (prechodny/stredni), 3 = high (vysoky). The 1:50 000 map is only mapped for part of the country; the 1:500 000 map covers all of it, so `map_50k` can be null for some points.

**Failure modes**
- Zero hits in `dulni_dila` / `Oznamena_dulni_dila` does not mean "no old workings": the layers are incomplete for pre-1945 workings. The scripts report counts, the writer must say "none registered".
- The CGS `sesuvna_nachylnost` layer can return a different class than an earlier manual look at the web map (class "nizka" vs "stredni" was seen on 2026-12-09 for the same spot, the REST layer says low); quote the REST value and name the layer.
- Layers ids of `Dulni_Dila/*` and `Geohazardy/*` are separate map services, not folders of one: each has its own `/MapServer/<id>`.

Human viewer: https://mapy.geology.cz/ (choose the Geohazardy / Dulni dila themes), radon https://mapy.geology.cz/radon/ , mining register link in the DP record (gis.cbusbs.cz).

## 4. VUV T.G.M. - base `https://ags.vuv.cz/arcgis/rest/services`

| Block | Service / layer | Query | Fields read |
|---|---|---|---|
| flood | `isvs_voda/isvs_voda/MapServer`: 15 = Q5, 14 = Q20, 13 = Q100, 12 = Q500, 11 = aktivni zona (layer 16 = river sections) | buffer 2000 m, geometry returned, nearest polygon distance (0 = inside) | `NAZ_TOK, IDVT, REC_NAZ` |
| flash_flood: critical points | `strategie/navrhy_opatreni_kriticke_body/MapServer/0` | buffer 500 m | `Nazev, kategorie, Vyznamnost, ID_KB` |
| flash_flood: zonation | `strategie/navrhy_opatreni_kriticke_body/MapServer/7` (Zonace povodne) | point | `ID_Zona, Nazev_VU, Zon_Povodn, Zon_Eroze, Zon_Morfol` (A/B/C categories, meaning not documented in the service; treat as relative) |
| flash_flood: runoff lines | `strategie/odtokove_pomery/MapServer/1` (odtokove linie, 5 ha threshold) | buffer 100 m | `id` |

Designated zones exist only for larger streams (Q-zones are declared for rivers by the water authority); a small stream can flood with no Q zone. Critical points only mark where a runoff line of at least 0.3 km2 enters built-up land, so zero hits does not prove safety.

**Failure modes**: `ags.vuv.cz/.../zu/q/MapServer` and `inspire/FD_FA` are stopped or partial ("Service not started" / 171 features): do not use. The old WMS `wmsinspire.dll` returned blank images (round 1). Large polygon responses are trimmed with `maxAllowableOffset`; if a response still exceeds 2 MB, PowerShell 5.1 `ConvertFrom-Json` fails and the block is recorded as failed.

Human viewer: https://www.povis.cz/ (flood zones), https://heis.vuv.cz/ , runoff/flash flood indicator https://www.chmi.cz/voda/riziko-privalove-povodne (viewer only, no REST).

## 5. Registered watercourses (MZe / agrigis) - `https://agrigis.gov.cz/public/rest/services/ISVS_Voda/sprava_vodnich_toku/MapServer/6`

Buffer 500 m, nearest polyline. Fields `IDVT, TOK_NAZ, JEV_NAZEV, NAZEV_SPR, KOD_SPR, POVODI, URCENI`. `streams.name` = `TOK_NAZ`, else `JEV_NAZEV`, else "unnamed" (an empty name is common for small tributaries; the layer may also literally say "bezejmenny tok"). `NAZEV_SPR` is the manager class (e.g. "Spravce ostatni" with the evidence unit being the municipality for city-managed streams, "Povodi Odry", "Lesy CR", "Zemedelska vodohospodarska sprava"). `count` is the number of segments, not streams.

## 6. Noise (MZCR strategic noise map 2022) - `https://geoportal.mzcr.cz/server/rest/services/SHM2022/<service>/ImageServer`

Identify at the point: `.../ImageServer/identify?f=json&geometry={"x":<lon>,"y":<lat>,"spatialReference":{"wkid":4326}}&geometryType=esriGeometryPoint&returnGeometry=false`. The value is a class index; the band label comes from `.../ImageServer/rasterAttributeTable?f=json` (`ClassName`, `Year`). Services read: `Aglomerace_Celek_Ldvn` / `Aglomerace_Celek_Ln` (all sources, agglomerations only), `Silnice_Ldvn/_Ln`, `Zeleznice_Ldvn/_Ln`, `Letiste_Ldvn/_Ln`. Output: `lden_band`, `ln_band`, `year` plus every raw source in `sources`.
- Lden class 2 = "50 - 55 dB"; Ln value 1 on `Aglomerace_Celek_Ln` is below the lowest listed class (45 - 50 dB), reported as "below lowest mapped class".
- Outside agglomerations only the single-source maps exist; `lden_band` then names the loudest source, e.g. "55 - 60 dB (Silnice_Ldvn)". `NoData` everywhere = below the mapping threshold (roads under 3 million vehicles/year, railways under 30 000 trains/year, small airports), the block is `no-data`, not "quiet".
- Modelled values, not measurements.

Human viewer: noise map app linked from https://mzd.gov.cz/?p=130946 (Ministry of Health, Hlukova mapa).

## 7. Power lines (ZABAGED, CUZK) - `https://ags.cuzk.cz/arcgis/rest/services/ZABAGED_POLOHOPIS/MapServer`

Layer 88 Elektricke vedeni (fields `fid_zbg, nazev, napeti`; `napeti` is a STRING such as "22", "110", "400; 220", "35", or empty). Layer 87 Stozar elektrickeho vedeni (pylons). Queries: nearest line within 1500 m; nearest 110 kV+ with `where = napeti LIKE '110%' OR napeti LIKE '220%' OR napeti LIKE '400%'` within 10 000 m (a numeric comparison `napeti >= 110` fails with "Unable to complete operation" because the column is text); pylons within 500 m.
Voltage is empty for most medium and low voltage lines (empty = not recorded). Low-voltage service poles near a house are usually absent from ZABAGED. Protective zones (law 458/2000 Sb. section 46: 7 or 10 m each side for 22 kV, 12 or 15 m for 110 kV) are not computed here.

Human viewer: https://ags.cuzk.cz/geoprohlizec/ (ZABAGED layer), or mapy.cz.

## 8. Air (not collected by script)

`hazards.air` is always `no-data`: ČHMÚ values are per station, not per point. For the researcher/writer: yearbook tables `https://ovzdusi.chmi.cz/tabelarniRocenky/<YYYY>_enh/pollution_my/CZTKA_BaP_CZ.html`, `.../CZTKA_PM2_5_CZ.html`, PM10 `.../CZTKA_PM10_CZ.html` (rows per station, choose the nearest in the same district; BaP limit 1.0 ng/m3), plus https://ovzdusi.chmi.cz/ for live data.

## 9. Not available as open REST (checked 2026-12-09)

Mine-gas (DIAMO) risk categories, Havirov-type municipal planning limits (UAP layers carry no attribute text), SEKM and IRZ registers, thermally active heaps, ČHMÚ flash-flood indicator, Nahlizeni do KN (bot protection), geoportal.msk.cz (HTTP 403 without a browser UA, do not spoof). If one of these matters for a house, say UNVERIFIED and name the manual source; never bypass TLS or bot protection.

## 10. Operational notes

- Runtime for one point: about 6 s (Get-Cadastre) and 25-30 s (Get-Hazards) on a normal connection; each request retries 3 times with backoff inside the module (worst case a few minutes if a service is down; blocks fail independently).
- Czech locale: Windows PowerShell with cs-CZ culture formats doubles with a decimal comma in `-f` and `ToString()`. The scripts use `[string]$d` (invariant) and `ToString('R', InvariantCulture)`.
- Nothing here needs a key or login; no personal data is requested or stored.
