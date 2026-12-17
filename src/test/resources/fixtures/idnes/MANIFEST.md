# idnes fixtures

Captured 2026-12-09 (feasibility and verification probes; sreality API 2026-12-09) and scrubbed
2026-12-10. For publication the listing IDs, slugs, street names, agency names and references, prices and
coordinates were replaced with synthetic values (see the mapping kept outside the repository). Status lines come from the saved response headers; none had
to be inferred. Bodies keep their original bytes (UTF-8) apart from the scrubbing listed below.
`<stem>.headers` holds the status line plus only Content-Type, Location, Last-Modified and X-Robots-Tag
(original header-name case, LF line endings).

**Scrubbing applied to every file**
- e-mail addresses -> `info@example.invalid` (also inside entity-encoded `mailto:` runs);
- `tel:` links and Czech/Slovak phone numbers -> `+420 000 000 0NN`; NN is consistent across all
  fixtures (the same real number always gets the same NN), including site service numbers;
- broker portrait URLs -> `/x.jpg`.

**idnes-specific scrubbing** (markup and classes unchanged)
- broker names (`.b-author__title`, avatar/sticky `alt` and `<strong>`, region-specialist block) -> `Makléř Anonym`;
  portraits of those brokers and the region-specialist photo -> `/x.jpg`;
- `data-brand`, `listing_brand` and `eventLabel` values that are a person's name -> `Makléř Anonym`; for mixed labels only
  the person part is replaced (e.g. `Makléř Anonym - <BRAND> REALITY`, `<BRAND> - Makléř Anonym`); company names are kept;
- every `account.<hex>` advertiser ID is mapped consistently to `acc0` + 20 hex digits (same real ID -> same fake in all
  idnes fixtures); the same hex inside `/makler/detail/...` links is mapped too;
- `/makler/detail/<slug>/<id>/` -> `/makler/detail/anonym/<fake id>/`;
- the site's sample phone in a form-validation message and the 404 page's service e-mail are replaced by the generic rules.

## Files

| Fixture | Status | Notes |
|---|---|---|---|
| `list_byty_p0.html + list_byty_p0.headers` | 200 OK |  |
| `list_byty_p70.html + list_byty_p70.headers` | 200 OK | last flats page |
| `list_byty_p71.headers (headers only)` (response 1 of the saved chain) | 302 Found | 302 past the end |
| `list_domy_p0.html + list_domy_p0.headers` | 200 OK |  |
| `list_domy_p57.html + list_domy_p57.headers` | 200 OK | last houses page |
| `detail_flat.html + detail_flat.headers` | 200 OK |  |
| `detail_flat_discount.html + detail_flat_discount.headers` | 200 OK | discounted |
| `detail_flat_reserved.html + detail_flat_reserved.headers` | 200 OK | reserved (H1 ends with "rezervováno") |
| `detail_house.html + detail_house.headers` | 200 OK |  |
| `detail_house_onrequest.html + detail_house_onrequest.headers` | 200 OK | price on request |
| `detail_inactive.html + detail_inactive.headers` | 200 OK | inactive page (200), from probe-idnes; a Praha listing (structure is the same) |
| `detail_404.html + detail_404.headers` | 404 Not Found | purged listing (404); identical to the fake-ID 404 |
| `detail_wrongslug.headers (headers only)` | 301 Moved Permanently | wrong slug -> 301 to the canonical URL |

`list_byty_p71.headers`: `Location: https://reality.idnes.cz/s/prodej/byty/moravskoslezsky-kraj/?page=70`.
`detail_wrongslug.headers`: `Location: https://reality.idnes.cz/detail/prodej/byt/ukazka-17/6af57d7baaaa000000000054/` (the probe asked for that ID with a wrong slug).

## Expected values: list pages (the anonymised files)

Cards are `div.c-products__item` blocks excluding `c-products__item-advertisment`. Position 0 is the "Tip regionu" card,
which repeats a regular listing. The header total is off by one against the real number of cards
(flats: 70 x 24 + 16 = 1,696 vs 1,697; houses: 57 x 24 + 8 = 1,376 vs 1,377).

| File | Header total | hasNext | Cards (incl. tip) | Tip regionu card | First regular ID | First regular price | Disposition / area / land | Last card ID | Price null | Badges | data-brand = Makléř Anonym | Distinct accounts |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| list_byty_p0.html | 1697 | True | 25 | 1 (pos 0) `6ae88741aaaa000000000055` | `6a449d8faaaa000000000056` | 2510000 | 2+1 / 52.0 / null | `6a9e5d11aaaa000000000079` | 0 | Nové 3, Zlevněno 10 | 3 | 17 |
| list_byty_p70.html | 1697 | False | 17 | 1 (pos 0) `6a831027aaaa000000000080` | `68baf874aaaa000000000081` | 5410000 | 3+1 / 136.0 / null | `6544cc8daaaa000000000094` | 1 | Rezervováno 2, Zlevněno 2 | 1 | 8 |
| list_domy_p0.html | 1377 | True | 25 | 1 (pos 0) `6a96ecf3aaaa000000000095` | `6a4e387daaaa000000000038` | null | null / 65.0 / 218.0 | `6b17c840aaaa000000000032` | 1 | Nové 1, Zlevněno 7 | 2 | 18 |
| list_domy_p57.html | 1377 | False | 9 | 1 (pos 0) `6ab26593aaaa000000000118` | `648ac1c9aaaa000000000119` | null | null / 99.0 / 1.0 | `60cdcd24aaaa000000000126` | 6 | Zlevněno 1 | 0 | 5 |

First regular card of `list_byty_p0.html` (positions counted from 0, so this is card 1):

```json
{
 "id": "6a449d8faaaa000000000056",
 "created": "2026-07-01",
 "url": "https://reality.idnes.cz/detail/prodej/byt/ukazka-19/6a449d8faaaa000000000056/",
 "title": "prodej bytu 2+1 52 m²",
 "disposition": "2+1",
 "area_m2": 52.0,
 "locality": "Smyšlená 54, Ostrava - Zábřeh",
 "price": 2510000,
 "agency": "Makléř Anonym",
 "account": "acc000000000000000000002",
 "badges": [],
 "tip": []
}
```

`data-brand` values on the four list pages in the anonymised fixtures (76 cards):
`Realitka Beta s.r.o.` x1, `Realitka Delta s.r.o.` x1, `Realitka Ro s.r.o.` x1, `Realitka My s.r.o.` x1, `Realitka Zeta s.r.o.` x8, `Realitka Omega s.r.o.` x5, `Realitka Eta s.r.o.` x1, `Realitka Alfa s.r.o.` x3, `Realitka Sigma s.r.o.` x2, `Realitka Ksi s.r.o.` x2, `Realitka Lambda s.r.o.` x5, `VZOROVÍ MAKLEŘI` x2, `Realitka Ypsilon s.r.o.` x1, `Realitka Pi s.r.o.` x1, `Realitka Alfa II s.r.o.` x1, `Realitka Fi s.r.o.` x3, `Realitka Epsilon s.r.o.` x6, `Makléř Anonym` x3, `Makléř Anonym - Realitka Chi s.r.o.` x1, `Realitka Kappa s.r.o.` x4, `Realitka Jota s.r.o.` x3, `Realitka Psi s.r.o. - Makléř Anonym` x2, `Realitka Beta II s.r.o.` x1, `Realitka Theta s.r.o.` x1, `Realitka Gama s.r.o.` x3, `Realitka Omikron s.r.o.` x7, `Realitka Gama II s.r.o.` x4, `Realitka Delta II s.r.o.` x2, `Realitka Ny s.r.o.` x1.

## Expected values: detail pages (the anonymised files)

| File | Status | dataLayer listing_id | listing_price | Old price (`del`) | listing_category | listing_lat, listing_lon | Číslo zakázky | Podlaží | Počet podlaží budovy | area / landArea | H1 | Inactive |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| detail_flat.html | 200 OK | `6b183270aaaa000000000001` | 6240000 | - | Byt/3+1 | 49.833, 18.293 | TST-0001 | 4. patro (5. NP) | 6 podlaží | 104 / null | Prodej bytu 3+1 104 m² | False |
| detail_flat_discount.html | 200 OK | `6ac4ab75aaaa000000000024` | 8910000 | 9 760 000 Kč | Byt/4+1 | 49.843, 18.293 | TST-0002 | 1. patro (2. NP) | 6 podlaží | 117 / null | Prodej bytu 4+1 117 m² | False |
| detail_flat_reserved.html | 200 OK | `677be443aaaa000000000029` | 5180000 | - | Byt/2+kk | 49.863, 18.103 | TST-0003 | 2. patro (3. NP) | 3 podlaží | 50 / null | Prodej bytu 2+kk 50 m² rezervováno | False |
| detail_house.html | 200 OK | `6b17c840aaaa000000000032` | 13640000 | - | Dům/Rodinný dům | 49.793, 18.223 | TST-0004 | - | - | 239 / 644 | Prodej domu 239 m² s pozemkem 644 m² | False |
| detail_house_onrequest.html | 200 OK | `6a4e387daaaa000000000038` | null | - | Dům/Chata nebo chalupa | 49.903, 18.193 | TST-0005 | - | - | 65 / 218 | Prodej chaty/chalupy 65 m² s pozemkem 218 m² | False |
| detail_inactive.html | 200 OK | `-` | - | - | - | - | - | - | - | - | Prodej bytu 3+kk, 71 m² + sklep. Ul. Testovací 51, Praha 1 | True, Ode dne 19.11.2026 |
| detail_404.html | 404 Not Found | `-` | - | - | - | - | - | - | - | - | Chyba 404 Stránka bohužel neexistuje | False |

- Floor convention: idnes gives both "patro" (from 0) and NP (from 1): `4. patro (5. NP)` -> `floorNp = 5`.
- `detail_inactive.html` has no `viewDetail` dataLayer and no price; it contains "Nabídka již není aktivní" and
  "Ode dne 19.11.2026 evidujeme nabídku jako neaktivní" -> `Inactive(since = 2026-11-19)`.
- `detail_404.html` H1 "Chyba 404 Stránka bohužel neexistuje" (HTTP 404) -> `NotFound(404)`.
- Price text contains U+200D and NBSP between digit groups (`6 240 000&zwj;&nbsp;Kč`).

## Land fixtures (PR A, probe 2026-12-15)

Built from three live responses (one request each) as **synthetic pages in the site's markup**: only the
structure, the municipality and district, and the kind words are kept. Everything else is invented or mapped
(see the anonymisation rules above): listing IDs `6b…bbbb0…NN` (the first 8 hex digits are a creation time, the
rest a counter), slugs `ukazka-N`, agencies `Realitka Parcela N s.r.o.` or `Makléř Anonym`, `Číslo zakázky`
`TST-02NN`, prices x 0.95 to 1.05 rounded to 10 000 (each on the same side of 2 M and 7 M Kč), plot areas x 0.97 to
1.03, coordinates rounded to 2 decimals + 0.003, images `https://example.invalid/img/N.jpg`, titles and
descriptions invented. No scripts except the two the adapter reads (the `viewDetail` dataLayer and the
`detailEstate` account call) and the cards' `stat.count`.

| Fixture | Status | Notes |
|---|---|---|
| `list_pozemky_stavebni_p0.html + .headers` | 200 OK | the building-plot category list (`/s/prodej/pozemky/stavebni-pozemek/moravskoslezsky-kraj/`, allowed by robots.txt): "1 008 inzerátů", 25 cards, next link, no "Tip regionu" |
| `list_pozemky_p0.html + .headers` | 200 OK | the all-kinds land list (not crawled): "2 002 inzerátů", 25 cards: 14 "stavebního pozemku", 3 zahrady, 3 pole, 1 louky, 1 lesa, 3 komerčního pozemku |
| `detail_land.html + .headers` | 200 OK | category `Pozemek/Stavební pozemek`, id `6b200581bbbb000000000002`, Vratimov (okres Ostrava-město), 1 112 m², 3 620 000 Kč, `listing_area` null, `listing_landArea` 1112, parameter "Plocha pozemku", `Číslo zakázky` `TST-0201` |

Expected values: first card `6b1ff097bbbb000000000001` "prodej stavebního pozemku 669 m²", Horní Město (okres
Bruntál), 750 000 Kč; `6b200581bbbb000000000002` "prodej stavebního pozemku 1 112 m²", Vratimov, 3 620 000 Kč.
Detail URL `https://reality.idnes.cz/detail/prodej/pozemek/<slug>/<id>/` (recognize: LAND).
