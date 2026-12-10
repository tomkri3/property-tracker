# Chrome steps (main session only)

Subagents cannot use the Chrome tools, so these steps stay with the main session. Load the tools in one ToolSearch call:
`select:mcp__claude-in-chrome__tabs_context_mcp,mcp__claude-in-chrome__navigate,mcp__claude-in-chrome__get_page_text,mcp__claude-in-chrome__javascript_tool,mcp__claude-in-chrome__computer,mcp__claude-in-chrome__find,mcp__claude-in-chrome__browser_batch,mcp__claude-in-chrome__tabs_close_mcp`

Work in a tab of your own. Close it at the end of the run.

## Step 1 — read the listing once (any portal)

1. `navigate` to the listing URL, then `get_page_text`. This gives the description, parameter table and amenities.
2. Run the structured-data probe below with `javascript_tool`. It returns candidate fields from JSON-LD, `__NEXT_DATA__`, `dataLayer` and meta tags. Its output omits URLs because query strings in output get blocked.
3. Write `houses/<slug>/data/listing.json` yourself in the shape below. Use judgment: GPS from the object that also holds the address/locality, not from POIs or agency offices.
4. If no GPS is present: resolve the address via RÚIAN in `scripts/Get-Cadastre.ps1 -Address`. If that fails too, ask the user to confirm the address.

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

On Sreality, the listing's own GPS is in `__NEXT_DATA__` under `"locality":{"latitude":…,"longitude":…,…,"houseNumber":…}`. The other lat/lon pairs on the page belong to POIs and the agency.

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
2. Run the snippet below with the parcel ids from `data/cadastre.json` (house + touching parcels) and `data/access.json` (route parcels).
3. If the user's browser is signed in, the snippet also classifies owner TYPE. It never returns a private person's name.

```js
// fill ids: {"<parcel number>": <ISKN id>, ...}
const ids = {/*"2613/2":783247833*/};
const out = {};
for (const [k,id] of Object.entries(ids)) {
  try {
    const h = await fetch('/ZobrazObjekt.aspx?typ=parcela&id='+id).then(r=>r.text());
    const d = new DOMParser().parseFromString(h,'text/html');
    const t = (d.querySelector('#content')||d.body).innerText.replace(/\s+/g,' ');
    const pick = re => { const m=t.match(re); return m?m[1].trim():null; };
    const own = pick(/Vlastnické právo\s*Podíl\s*(.+?)(?= Způsob ochrany| Seznam BPEJ| Omezení|$)/);
    let owner_type = null, owner_entity = null;
    if (own) {
      const legal = own.match(/(Statutární město[^,]*|Město [^,]*|Obec [^,]*|Česká republika[^,]*|[^,]*kraj[^,]*|[^,]*(s\.r\.o\.|a\.s\.|s\.p\.|státní podnik|spol\. s r\.o\.|z\.s\.|družstvo|v\.o\.s\.)[^,]*)/i);
      if (legal) { owner_entity = legal[0].trim(); owner_type = /město|obec/i.test(owner_entity)?'city':/Česká republika|státní/i.test(owner_entity)?'state':/kraj/i.test(owner_entity)?'region':'company'; }
      else owner_type = 'private';
    }
    out[k] = { iskn_id:id, lv:pick(/Číslo LV:\s*([0-9]+)/), area_m2:+pick(/Výměra \[m2\]:\s*([0-9]+)/),
      druh:pick(/Druh pozemku:\s*(.+?)(?= Ukázka| Způsob| Součástí| Nemovitost| Typ| Zobrazen|$)/),
      vyuziti:pick(/Způsob využití:\s*(.+?)(?= Druh| Ukázka| Nemovitost| Součástí| Zobrazen|$)/),
      owner_type, owner_entity,
      restrictions: pick(/Omezení vlastnického práva\s*(?:Typ\s*)?(.+?)(?= Jiné zápisy| Řízení|$)/),
      other_records: pick(/Jiné zápisy\s*(?:Typ\s*)?(.+?)(?= Řízení|$)/),
      price_records: pick(/cenový údaj \(celkem ([0-9]+)\)/) };
  } catch(e) { out[k] = { iskn_id:id, error:String(e) }; }
}
JSON.stringify(out)
```

LV numbers are per cadastral area: `LV 10001` was the city of Havířov's title deed in k.ú. Dolní Suchá, but the same number can belong to anyone elsewhere. So never infer an owner from an LV number alone. A signed-in view or a sibling parcel whose owner is known settles it.

## Step 5 — the user's signed-in view

Owner, restrictions and transfers need a CAPTCHA or a sign-in, and Claude never solves CAPTCHAs. Ask with AskUserQuestion, giving the direct links, for:

1. The house parcel page: the owner section, *Omezení vlastnického práva*, *Jiné zápisy*, and the price-record proceeding (its V-number and dates).
2. Every route or neighbouring parcel whose owner is still unknown and matters for access.

Record into `data/registry.json` (shape in `design.md`):
- owner **type** and count, and legal-entity names
- restriction and record types
- proceeding numbers and dates

Never record private persons' names, even when the user pastes them. Details of an easement ("věcné břemeno podle listiny") are not public on Nahlížení. Point the buyer to the LV extract (part C) and the deed collection (sbírka listin).
