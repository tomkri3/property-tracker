# Chrome steps (main session only)

Subagents cannot use the Chrome tools, so these steps stay with the main session. Load the tools in one ToolSearch call:
`select:mcp__claude-in-chrome__tabs_context_mcp,mcp__claude-in-chrome__navigate,mcp__claude-in-chrome__get_page_text,mcp__claude-in-chrome__javascript_tool,mcp__claude-in-chrome__computer,mcp__claude-in-chrome__find,mcp__claude-in-chrome__browser_batch,mcp__claude-in-chrome__tabs_close_mcp`

Work in a tab of your own. Close it at the end of the run.

## Step 1 — read the listing once (any portal)

1. `navigate` to the listing URL, then `get_page_text`. This gives the description, parameter table and amenities.
2. Run the structured-data probe below with `javascript_tool`. It returns candidate fields from JSON-LD, `__NEXT_DATA__`, `dataLayer` and meta tags. Its output omits URLs because query strings in output get blocked.
3. Write `houses/<slug>/data/listing.json` yourself in the shape below. Use judgment: GPS from the object that also holds the address/locality, not from POIs or agency offices.
4. If no GPS is present: leave `gps` out of `listing.json`. `Invoke-Collectors.ps1` then resolves the address through `Resolve-HrAddress`, which handles "287", "287/7" and evidence numbers like "č.ev. 1". If that fails too, ask the user to confirm the address.

```js
// structured-data probe: run on the listing page
const out={jsonld:[],next:null,dl:[],meta:{},gps:[]};
for(const s of document.querySelectorAll('script[type="application/ld+json"]')){try{out.jsonld.push(JSON.parse(s.textContent))}catch(e){}}
const nd=document.getElementById('__NEXT_DATA__');
const blob=(nd?nd.textContent:'')+' '+[...document.scripts].map(s=>s.textContent).filter(t=>/dataLayer|listing_lat|latitude/.test(t)).join(' ').slice(0,400000);
for(const m of blob.matchAll(/"(lat|latitude|listing_lat|gpsLat|y)"\s*:\s*"?(4[89]\.[0-9]{3,})"?[\s\S]{0,120}?"(lon|lng|longitude|listing_lon|gpsLon|x)"\s*:\s*"?(1[2-9]\.[0-9]{3,})"?/g)) out.gps.push([+m[2],+m[4],blob.slice(Math.max(0,m.index-160),m.index).replace(/https?:[^"\s]*/g,'URL').slice(-160)]);
for(const m of document.querySelectorAll('meta[property^="og:"],meta[name^="geo"],meta[name="description"]')) out.meta[m.getAttribute('property')||m.getAttribute('name')]=(m.content||'').replace(/https?:\S*/g,'URL').slice(0,300);
if(window.dataLayer) out.dl=window.dataLayer.filter(e=>e&&typeof e==='object'&&JSON.stringify(e).includes('listing')).map(e=>JSON.parse(JSON.stringify(e).replace(/https?:[^"]*/g,'URL'))).slice(0,3);
out.jsonld=JSON.parse(JSON.stringify(out.jsonld).replace(/https?:[^"]*/g,'URL'));
JSON.stringify(out).slice(0,12000)
```

**Sreality:** skip the generic probe. Its output gets blocked ("Cookie/query string data"), as it did in the December 2026 run. Read the listing's own `locality` object directly instead. The first `"locality":{` in `__NEXT_DATA__` is the listing; the others belong to POIs and the agency.
```js
const t=document.getElementById('__NEXT_DATA__').textContent; const i=t.indexOf('"locality":{');
t.slice(i,i+600).replace(/https?:[^"]*/g,'URL').replace(/[?&=]/g,' ')
```
If `houseNumber` is null, the page says "Lokalita je pouze orientační" and the pin is only approximate. In that case:
1. List the RÚIAN address points within about 400 m of the pin (layer 1, `distance=400`).
2. Pick the one that matches the listing: the street, or an evidence number (č.ev.) that the text names.
3. Use that point as the GPS, with `precision: "address"` and the pin's offset in `from`.

`Resolve-HrAddress` in the module does the address-to-point lookup when only an address is known.

**When the listing hides the address** (December 2026 lessons):
- `inaccuracyType: "street"` (street known, no number): list the street's RÚIAN address points and compare each building's attributes with the listing: built-up area, completion year, floors, utilities. Then check for a house number visible in the photos. Martinov was pinned this way in a few minutes.
- `entityType: "municipality"` (only the town): ask the user at intake to get the street or parcel numbers from the agency. Petřvald took more than 10 agent runs without a result. They covered RÚIAN attribute matching, parcel-sum enumeration, public notices, orthophoto sector scans, ZABAGED forest-edge contact sheets and mapy.com 3D. An unregistered building and drone photos taken from an unknown direction defeat all of these.
  - What finally worked was the user reading the drone photo's distinctive landmarks: a cemetery on a hill, a Stations of the Cross, and a chimney on the skyline.
    - Stations of the Cross show up in OSM as a cluster of `historic=wayside_shrine` nodes (14 in two rows). Query shrine clusters within 10 km and rank the cemeteries by shrines within 800 m.
    - The line from the chimney (`man_made=chimney`) through the landmark gives the camera heading.
    - Then check the candidate in mapy.com 3D (`&m3d=1&yaw=<deg>`).
  - The proof is the parcel areas. Sum the RÚIAN layer 5 `vymeraparcely` of the parcels under and around the candidate, and compare the sums with the areas written on the listing photos: 211 + 1,864 = 2,075 and 1,175 + 23 = 1,198 matched exactly.
- **No address point for the house** (unnumbered or unregistered): `Get-Cadastre` then anchors on the nearest neighbour's address point. It reports that neighbour's building, and its parcel roles centre on the neighbour's plot.
  - Check `address_point.data.distance_from_input_m`: anything over about 15 m is suspect.
  - To correct it, set `address_point` and `building` to `no-data` with an explanation, reassign the parcel roles, and set the same roles on the `k: "parcel"` features in `mapdata.json`. Keep the collector's original output next to it as `*.collector-original.json`.
- **Ad-hoc registry lookups must be as name-safe as the snippet.** In December 2026, a one-off regex for the "Stavba" line captured 140 characters and ran into the owner table, printing a private name. Cut the text at `Sousední parcely` / `Vlastníci` before matching anything, or extend the snippet instead.
- **Never test an owner cell as a whole, and never print raw owner cells.** In December 2026 an ad-hoc owner-type check ran a broad regex over the whole cell (name plus address) and printed a neighbour's private names. Test legal forms on the part before the first comma only. Even for a "quick check", extend the snippet instead.

### `data/listing.json` shape
```json
{
  "source_url": "https://…", "portal": "sreality|idnes|bezrealitky|remax|bazos|other", "captured_at": "2026-12-09T13:00:00",
  "title": "…", "price_czk": 5999997, "price_note": null,
  "property_type": "house|flat", "subtype": "Rodinný dům", "disposition": "3+1",
  "usable_m2": 84, "built_up_m2": 50, "plot_m2": 371, "basement_m2": 48,
  "address": {"street": "Pod Svahem", "house_no": "287", "city": "Havířov", "city_part": "Dolní Suchá", "okres": "Karviná", "kraj": "Moravskoslezský"},
  "gps": {"lat": 49.7987165, "lon": 18.4243942, "precision": "address|street|municipality", "from": "__NEXT_DATA__ locality"},
  "energy_label": "G", "energy_label_note": "Mimořádně nehospodárná, vyhl. 78/2013",
  "building": {"construction": "cihlová", "condition": "velmi dobrý", "floors": 2, "year_built": null, "reconstruction_year": null},
  "utilities": {"water": "vodovod", "sewage": "ČOV", "heating": "tepelné čerpadlo + krb", "hot_water": "bojler elektro", "electricity": "3 fáze", "gas": null, "road": "neupravená"},
  "claims": [{"id": "c-renovation", "topic": "building", "cs": "prošel rozsáhlou rekonstrukcí", "en": "extensively renovated"}],
  "listed_at": "2026-11-25", "edited_at": "2026-12-02",
  "agency_name": "NEXT REALITY", "agency_ref": "N121006",
  "photo_count": 25, "has_video": true, "has_basement_photos": false
}
```
Keep claims short and paraphrased. Don't copy the listing text: portals' terms forbid reuse. Never record the broker's or seller's personal name, phone or e-mail.

## Step 1b — photo review (optional, about 10 screenshots)

1. Open the gallery and scroll it, taking screenshots at `scale: 0.5–0.6`.
2. Write `data/photos.md` with what is OBSERVED and what is LIKELY. Cover the exterior and envelope, heat source, outdoor units, windows, roof, plinth and basement, chimney/stove, sewage lids, wells, power lines and poles, the access road, outbuildings, and interior finish.
3. List what is NOT shown. Basement, technical room, electrical panel, roof space and septic chambers are the usual gaps.

Never embed or link the photos in the dossier: they are copyrighted.

## Step 4 — land-registry LV numbers (public part, no sign-in)

1. Open https://nahlizenidokn.cuzk.gov.cz/ZobrazObjekt.aspx?typ=parcela&id=<ISKN id of the house parcel> in the tab. Scripts get blocked by bot protection there; your own tab doesn't.
2. Run the snippet below with the parcel ids from `data/cadastre.json` (house + touching parcels) and `data/access.json` (every parcel on every route).
3. Without a sign-in it returns LV, area and land type. **Signed in** (step 5) it also returns owner type and count, the state-property manager, and restriction, record and price-proceeding types.
4. **It never returns a private person's name.** The owner table is read in the page, and only legal-entity names leave it. Restrictions and records are read from the type column only, and `clean` cuts everything after " - ": some record types carry a person's name there. An insolvency record ("Rozhodnutí o úpadku … - <name>") leaked a name through v2 in December 2026.
5. The tool output is cut off after about 1,000 characters. So the snippet returns one short line per parcel and keeps the full result in `window.__regS`. Read it in 900-character slices in one `browser_batch`: `window.__regS.slice(0,900)`, `slice(900,1800)`, and so on (`chars=` gives the total).

```js
// land-registry snippet v4 (2026-12-11: legal test on the name part only, spaced and foreign legal forms, SJ/SJM always private). Fill ids: {"<parcel number>": <ISKN id>, ...}
const ids = {/*"3134/4":795254833*/};
const LEGAL_CS = /(statutární město|město |městský obvod|obec |česká republika|kraj(?=$|[\s,.;])|s\.\s?r\.\s?o\.|a\.\s?s\.|s\.\s?p\.|státní podnik|státní organizace|příspěvková organizace|z\.\s?s\.|z\.\s?ú\.|o\.\s?p\.\s?s\.|družstvo|v\.\s?o\.\s?s\.|k\.\s?s\.|spol\.\s?s\s?r\.\s?o\.)/i;
const LEGAL_FOREIGN = /(\bGmbH\b|\bSE\b|\bAG\b|\bLtd\.?|\bB\.V\.|\bN\.V\.|\bS\.A\.)/;   // case-sensitive on purpose: "se", "ag" are ordinary words; "kraj" must end the word (surnames like Krajčí)
const isLegal = n => LEGAL_CS.test(n) || LEGAL_FOREIGN.test(n);
// Known limit: the name is cut at the first comma, so a legal form written after a comma ("Seznam.cz, a.s.") is missed and the row counts as private.
// That is the safe direction: it under-reports legal entities and never leaks a person's name.
const typeOf = e => /město|obec|městský obvod/i.test(e)?'city':/česká republika|státní/i.test(e)?'state':/kraj/i.test(e)?'region':'company';
const clean = s => s.replace(/\s+-\s+.*$/, '');   // record types may end in " - <person's name>"
const STOP = '(?= Generování| Ukázka| Způsob| Druh| Součástí| Nemovitost| Typ| Zobrazen|$)';
const out = {};
for (const [k,id] of Object.entries(ids)) {
  try {
    const h = await fetch('/ZobrazObjekt.aspx?typ=parcela&id='+id).then(r=>r.text());
    const d = new DOMParser().parseFromString(h,'text/html');
    const root = d.querySelector('#content')||d.body;
    const all = root.innerText.replace(/\s+/g,' ');
    const pick = re => { const m=all.match(re); return m?m[1].trim():null; };
    const before = t => { const r=d.createRange(); r.setStart(root,0); r.setEndBefore(t); return r.toString().replace(/\s+/g,' ').slice(-300); };
    const rec = { iskn_id:id, signed_in: !/vyřešte CAPTCHA/.test(all), lv:pick(/Číslo LV:\s*([0-9]+)/), ku:pick(/Katastrální území:\s*(.+?\[[0-9]+\])/),
      area_m2:+pick(/Výměra \[m2\]:\s*([0-9]+)/), druh:pick(new RegExp('Druh pozemku:\\s*(.+?)'+STOP)), vyuziti:pick(new RegExp('Způsob využití:\\s*(.+?)'+STOP)),
      owner_type:null, owner_entity:null, owner_count:null, owner_shares:[], owner_sjm:false, manager_entity:null,
      restrictions:[], other_records:[], protection:[], price_records:+(pick(/cenový údaj \(celkem ([0-9]+)\)/)||0), price_proceedings:[] };
    for (const t of root.querySelectorAll('table')) {
      const ths = [...t.querySelectorAll('th')].map(x=>x.innerText.trim());
      if (ths.includes('Vlastnické právo')) {            // owner table: only legal-entity names leave the page
        let sec='', own=[], mgr=[];
        for (const tr of t.querySelectorAll('tr')) {
          const th=tr.querySelector('th'); if (th) { sec=th.innerText.trim(); continue; }
          const c=[...tr.querySelectorAll('td')].map(x=>x.innerText.trim()); if (!c.length) continue;
          const name=c[0].split(',')[0].trim();               // the address after the comma must never reach the legal test
          const sjm=/^SJM? /.test(c[0]);                       // "SJM " / "SJ " = spouses' joint ownership: always private persons
          const legal=!sjm && isLegal(name); const row={legal, entity: legal?name:null, sjm, share:c[1]||null};
          (/hospodaření|hospodařit|správ/i.test(sec)?mgr:own).push(row);   // "Právo hospodaření s majetkem státu" = manager, not owner
        }
        const le = own.filter(o=>o.legal);
        rec.owner_count = own.length; rec.owner_shares = own.map(o=>o.share).filter(Boolean); rec.owner_sjm = own.some(o=>o.sjm);
        rec.owner_type = !own.length ? 'unknown' : le.length===own.length ? typeOf(le[0].entity) : le.length ? 'mixed' : 'private';
        rec.owner_entity = le.length && le.length===own.length ? le.map(o=>o.entity).join('; ') : null;
        rec.manager_entity = mgr.filter(o=>o.legal).map(o=>o.entity).join('; ') || (mgr.length?'private':null);
        continue;
      }
      if (ths.includes('BPEJ')) continue;                  // soil-quality codes, listed under "Způsob ochrany" but not a protection type
      const sect = before(t);
      const at = Math.max(...['Omezení vlastnického práva','Jiné zápisy','Způsob ochrany','cenový údaj'].map(s=>sect.lastIndexOf(s)));
      const label = at<0 ? '' : sect.slice(at, at+30);
      const first = [...t.querySelectorAll('tr')].map(tr=>tr.querySelector('td')).filter(Boolean).map(td=>clean(td.innerText.trim().replace(/\s+/g,' ')));
      if (/^Omezení/.test(label)) rec.restrictions = first;      // type column only
      else if (/^Jiné/.test(label)) rec.other_records = first;
      else if (/^Způsob/.test(label)) rec.protection = first;
      else if (/^cenový/.test(label)) rec.price_proceedings = [...t.querySelectorAll('tr')].map(tr=>[...tr.querySelectorAll('td')].map(x=>x.innerText.trim())).filter(r=>r.length).map(r=>({proceeding:r[0], filed:r[1]||null}));
    }
    out[k] = rec;
  } catch(e) { out[k] = { iskn_id:id, error:String(e) }; }
}
window.__reg = out; window.__regS = JSON.stringify(out);
Object.entries(out).map(([k,v])=>[k,v.lv,v.owner_type,v.owner_count,v.manager_entity||'-',(v.restrictions||[]).length,(v.other_records||[]).length,v.price_records].join('|')).join('\n')+'\nchars='+window.__regS.length
```

LV numbers are per cadastral area: `LV 10001` was the city of Havířov's title deed in k.ú. Dolní Suchá, but the same number can belong to anyone elsewhere. So never infer an owner from an LV number alone. A signed-in view or a sibling parcel whose owner is known settles it.

`owner_type: "mixed"` means private persons and legal entities share the title. Record it in `registry.json` as `private` and add a note: `Test-Dossier` accepts only own, city, state, company, private and unknown.

## Step 5 — the signed-in view (the user signs in, never Claude)

Owner, restrictions and transfers need a CAPTCHA or a sign-in, and Claude never solves CAPTCHAs or types credentials. Ask with AskUserQuestion and offer two ways:

- **Sign in yourself in Chrome (preferred, used in the second run):** the user signs in to Nahlížení in the same Chrome profile. Then rerun the step 4 snippet with every house and route parcel. It covers 20+ parcels in one call. Afterwards, close your tab and tell the user they may want to sign out.
- **Paste:** the user pastes, for the house parcel and every route or neighbouring parcel whose owner is unknown, the owner section, *Omezení vlastnického práva*, *Jiné zápisy* and the price-record proceeding (its V-number and dates).

Record into `data/registry.json` (shape in `design.md`):
- owner **type** and count, and legal-entity names
- restriction and record types
- proceeding numbers and dates

Never record private persons' names, even when the user pastes them. Details of an easement ("věcné břemeno podle listiny") are not public on Nahlížení. Point the buyer to the LV extract (part C) and the deed collection (sbírka listin).
