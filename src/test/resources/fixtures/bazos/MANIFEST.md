# bazos fixtures

Synthetic fixtures for the bazos adapter tests. Listing IDs, slugs, titles, descriptions, prices, GPS,
image URLs and agency references are invented; the place names (municipality, district, PSČ) and the
page structure are kept so the parser paths are the same as on the live site. Status lines come from the
saved response headers. Bodies keep UTF-8.
`<stem>.headers` holds the status line plus only Content-Type, Location, Last-Modified and X-Robots-Tag
(LF line endings).

**Anonymisation applied to every file**
- Listing IDs: synthetic 9-digit IDs `9000000NN`; file names and the `/inzerat/<id>/…` links follow them.
  Stored URLs keep the `/inzerat/<id>/x.php` form.
- Titles, descriptions and snippets: replaced by short invented Czech text. Only the facts a test needs
  (disposition, area, land area, heating, insulation, reconstruction, energy class, "RK nevolat", "Přímý majitel")
  are kept.
- Prices: moved by about 2–5 %, rounded to 10 000 Kč, on the same side of 7 000 000 Kč. Equal prices stay equal.
- GPS: rounded to 2 decimals, then +0.003 on both coordinates (still inside the same municipality).
- Street names: invented (Ukázková, Vzorová, Testovací, Modelová, Fiktivní, Smyšlená, Pokusná, Zkušební).
- Agency references (`ev.č.`, the number after a title): synthetic numbers; the seller's `Ev. číslo` is `TST-0001`.
- Images: `https://example.invalid/img/<n>.jpg`.
- Seller label `Prodejce`; seller and phone IDs `99000NNN` / `98000NNN` (placeholders, kept as before).
- Removed: `<script>`, `<style>`, `<svg>`, `<noscript>`, `<iframe>`, HTML comments, a sidebar advertisement and
  the Facebook admin meta tag. No analytics or tag-manager IDs remain.
- Sidecar headers: unchanged except that the file names carry the synthetic IDs.

**bazos-specific**
- `odeslatakci('rating','<user_id>','<phone_id>','<label>')`: the label is `Prodejce`; `99000NNN` and `98000NNN`
  are placeholders and group the sellers consistently across the fixtures.
- Phone numbers on the detail pages are shown as a prefix only (`775… zobraz číslo`).

## Files

| Fixture | Status | Notes |
|---|---|---|
| `list_byt_o0.html + .headers` | 200 OK | flats page 1: TOP block |
| `list_byt_o4560.html + .headers` | 200 OK | flats, middle of the date-ordered part |
| `list_byt_o9120.html + .headers` | 200 OK | last flats page |
| `list_byt_o9600.html + .headers` | 404 Not Found | past the end: 404 with 0 cards |
| `list_dum_o0.html + .headers` | 200 OK | houses page 1 (TOP block) |
| `list_dum_o8160.html + .headers` | 200 OK | houses, second to last page |
| `detail_900000001.html + .headers` | 200 OK | `unavailable_after` already passed at fetch time, still 200 |
| `detail_900000014.html + .headers` | 200 OK | house with land, private seller (`RK nevolat`) |
| `detail_900000025.html + .headers` | 200 OK | flat, private seller (`Přímý majitel`) |
| `detail_900000025_wrongslug.html + .headers` | 404 Not Found | wrong slug: 404 that still renders the ad |
| `detail_410.html + .headers` | 410 Gone | nonexistent ID: category page, no `h1.nadpisdetail` |
| `detail_301.headers (headers only)` | 301 Moved Permanently | very old ID: `Location: https://reality.bazos.cz/inzeraty/x/` |

## Expected values: list pages

| File | Status | Header | Cards | TOP | First ID | First price | First PSČ / town | First date | Last ID |
|---|---|---|---|---|---|---|---|---|---|
| list_byt_o0.html | 200 OK | Zobrazeno 1-40 inzerátů z 9 144 | 40 | 40 | 900000038 | 12 840 000 | 190 00 Praha 9 | 2026-12-09 | 900000076 |
| list_byt_o4560.html | 200 OK | Zobrazeno 4561-4600 inzerátů z 9 145 | 40 | 2 | 900000077 | null ("Dohodou") | 702 00 Ostrava | 2026-11-18 | 900000116 |
| list_byt_o9120.html | 200 OK | Zobrazeno 9121-9146 inzerátů z 9 146 | 25 | 0 | 900000117 | 5 820 000 | 591 01 Žďár nad Sázavou | 2026-10-10 | 900000140 |
| list_byt_o9600.html | 404 Not Found | Zobrazeno 9185-9144 inzerátů z 9 144 | 0 | 0 | - | - | - | - | - |
| list_dum_o0.html | 200 OK | Zobrazeno 1-40 inzerátů z 8 231 | 40 | 40 | 900000141 | 4 010 000 | 790 84 Jeseník | 2026-12-09 | 900000179 |
| list_dum_o8160.html | 200 OK | Zobrazeno 8161-8200 inzerátů z 8 231 | 40 | 0 | 900000180 | null ("Nabídněte") | 691 55 Břeclav | 2026-10-11 | 900000219 |

## Expected values: detail pages

| File | Status | h1.nadpisdetail | Cena | Maps GPS | PSČ / okres | Jméno: user / phone / label | Last-Modified | X-Robots-Tag | Canonical (tail) |
|---|---|---|---|---|---|---|---|---|---|
| detail_900000001.html | 200 OK | prodej bytu v os. vl. 2+1 63 m2, s balkónem, Modelová ul. | 3 070 000 Kč | 49.853, 18.273 | 702 00 Ostrava | 99000069 / 98000070 / Prodejce | Tue, 01 Dec 2026 06:36:08 GMT | unavailable_after: Wed, 09 Dec 2026 00:51:42 GMT | 900000001/prodej-bytu-v-os-vl-2-1-63-m2-s-balkonem-modelova-ul.php |
| detail_900000014.html | 200 OK | Prodej domu 5+1 v Kunčicích pod Ondřejníkem | 3 910 000 Kč | 49.593, 18.363 | 739 11 Frýdek - Místek | 99000092 / 98000094 / Prodejce | Fri, 20 Nov 2026 16:21:25 GMT | unavailable_after: Wed, 13 Jan 2027 08:27:23 GMT | 900000014/prodej-domu-5-1-v-kuncicich-pod-ondrejnikem.php |
| detail_900000025.html | 200 OK | Prodám byt 3+1 v Třinci, testovací inzerát. | 4 020 000 Kč | 49.683, 18.653 | 739 61 Frýdek - Místek | 99000017 / 98000017 / Prodejce | Mon, 07 Dec 2026 05:15:07 GMT | unavailable_after: Fri, 05 Feb 2027 05:11:45 GMT | 900000025/prodam-byt-3-1-v-trinci-testovaci-inzerat.php |
| detail_900000025_wrongslug.html | 404 Not Found | as above | as above | as above | as above | as above | as above | as above | as above |
| detail_410.html | 410 Gone | - | - | - | - | - | - | - | 99999999/x.php |

- GPS is approximate (Google Maps link). Last-Modified = last edit; `unavailable_after` = posting/renewal + 60 days.
- `detail_900000025_wrongslug.html` is HTTP 404 but renders the full ad with `h1.nadpisdetail` and the canonical link:
  treat as live and take the URL from `<link rel="canonical">`.
- The stored URL is always `/inzerat/<id>/x.php`; the slug in the fixtures is the seller's title and is not used for matching.

## extraction-cases.tsv

`extraction-cases.tsv` (UTF-8, tab-separated, LF, header row): 42 synthetic cases (21 flats, 21 houses) for the
free-text extraction of disposition, floor area and land area from "title | snippet" (PLAN §10.4).

| Column | Meaning |
|---|---|
| `title`, `snippet` | synthetic card title and list snippet (snippets end with " ..." as on the site) |
| `expected_disposition` | canonical `N+kk` / `N+M` (`2+KK`, `2 + 1` normalise to `2+kk`, `2+1`); empty = none stated |
| `expected_area_m2` | floor area in m2, `.` as decimal separator; empty = none stated |
| `expected_land_m2` | land area in m2 (houses only); empty = none stated |
| `category` | `byt` (flat) or `dum` (house): land is only extracted for houses, and the land value is excluded from the floor-area candidates |

The rows keep the edge cases of the original set: dot and comma decimals, `㎡`, `m’`, `1000m2`, `2 + 1`, `2+KK`,
`4+2`, `6+2`, a six-digit agency number at the end of a title (must not become an area), a truncated
"s pozemkem 14" (must not become a land area), and an agency reference "ev.č." in the snippet.

## Land fixtures (PR A, probe 2026-12-15)

Built from three live responses (one request each; the category path `/prodam/pozemek/` takes no query) as
**synthetic pages in the site's markup**: PSČ and okres of every card kept, everything else invented or mapped: ad IDs
`9000010NN`, slug `ukazka.php`, titles and snippets invented (kind words and area kept), prices x 0.95 to 1.05 rounded to
10 000, plot areas x 0.97 to 1.03, the map link's point rounded to 2 decimals + 0.003, seller label `Prodejce` with
synthetic user and phone IDs, images `https://example.invalid/img/N.jpg`, no scripts.

| Fixture | Status | Notes |
|---|---|---|
| `list_pozemek_o0.html + .headers` | 200 OK | `/prodam/pozemek/`: "Zobrazeno 1-40 inzerátů z 13 629" (national), 40 cards, 2 in MSK: `900001040` (735 42, Karviná) "Prodej stavebního pozemku 1 022 m², Těrlicko", 1 930 000 Kč, and `900001022` (739 61, Frýdek - Místek) "Investiční pozemek 31 806 m² – Třinec", 4 700 000 Kč. The card has no area field: the area is in the title or snippet |
| `detail_land_stavebni.html + .headers` | 200 OK | `900001040`, breadcrumb Reality > Pozemky (`/prodam/pozemek/`), description "stavební pozemek o rozloze 1022 m²" |
| `detail_land_investicni.html + .headers` | 200 OK | `900001022`, 31 806 m², the title does not name the plot kind (subtype stays null) |

The detail breadcrumb category is `/prodam/pozemek/` (LAND).
