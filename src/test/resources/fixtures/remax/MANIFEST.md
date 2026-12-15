# RE/MAX fixtures

Captured 2026-12-09 (feasibility and verification probes; sreality API 2026-12-09) and scrubbed
2026-12-10 with `tools/fixtures/scrub.py`. Status lines come from the saved response headers; none had
to be inferred. Bodies keep their original bytes (UTF-8) apart from the scrubbing listed below.
`<stem>.headers` holds the status line plus only Content-Type, Location, Last-Modified and X-Robots-Tag
(original header-name case, LF line endings).

**Scrubbing applied to every file**
- e-mail addresses -> `info@example.invalid` (also inside entity-encoded `mailto:` runs);
- `tel:` links and Czech/Slovak phone numbers -> `+420 000 000 0NN`; NN is consistent across all
  fixtures (the same real number always gets the same NN), including site service numbers;
- broker portrait URLs -> `/x.jpg`.

**RE/MAX-specific scrubbing**: in the agent sidebar (`.pd-sidebar__agent-info*`, incl. the print block) the agent name ->
`Makléř Anonym`, agent photo URLs (`/uzivatele/...`) -> `/x.jpg`, agent slugs in links `/reality/<office>/<agent>/` ->
`/reality/<office>/anonym/`. Office name and address are kept. List pages contain no agent data and are unchanged.

## Files

| Fixture | Original (probe scratchpad) | Status | Notes |
|---|---|---|---|
| `msk-flats-p1.html + msk-flats-p1.headers` | `verify-msk/remax/data/msk-flats-p1.html` | 200 OK |  |
| `msk-flats-p5.html + msk-flats-p5.headers` | `verify-msk/remax/data/msk-flats-p5.html` | 200 OK | flats p5: last actives, all 13 reserved, first sold |
| `msk-flats-noreserved-p5.html + msk-flats-noreserved-p5.headers` | `verify-msk/remax/data/msk-flats-noreserved-p5.html` | 200 OK | `?reserved=1` (hides reserved), page 5 |
| `msk-flats-p7.html + msk-flats-p7.headers` | `verify-msk/remax/data/msk-flats-p7.html` | 200 OK | last flats page (all sold) |
| `msk-houses-p1.html + msk-houses-p1.headers` | `verify-msk/remax/data/msk-houses-p1.html` | 200 OK |  |
| `msk-houses-p5.html + msk-houses-p5.headers` | `verify-msk/remax/data/msk-houses-p5.html` | 200 OK | last houses page |
| `detail-active-900124.html + detail-active-900124.headers` | `verify-msk/remax/data/detail-active-900124.html` | 200 OK |  |
| `detail-reserved-900112.html + detail-reserved-900112.headers` | `verify-msk/remax/data/detail-reserved-900112.html` | 200 OK | reserved |
| `detail-sold-900103.html + detail-sold-900103.headers` | `verify-msk/remax/data/detail-sold-900103.html` | 200 OK | sold: price hidden |
| `detail-dropped-900063.html + detail-dropped-900063.headers` | `verify-msk/remax/data/detail-dropped-900063.html` | 410 Gone | withdrawn -> 410 Gone |
| `detail-gap-900109.html + detail-gap-900109.headers` | `verify-msk/remax/data/detail-gap-900109.html` | 404 Not Found | unused ID -> 404 |

## Expected values: list pages (`remax_parse.py`)

Cards are `div.pl-items__item`; header total from "z celkem <span>N</span>"; 21 cards per page.

| File | Header total | Cards | Sold cards | First ID / ref | First price | Disposition / area | First GPS (DMS -> deg) | Last ID / ref | Cards without numeric price |
|---|---|---|---|---|---|---|---|---|---|
| msk-flats-p1.html | 144 | 21 | 0 | `900124` 923-NP00023 | 3580000 | 4+1 / 81 | 49.993, 17.463 | `900095` 999-NP00099 | 0 |
| msk-flats-p5.html | 144 | 21 | 2 | `900012` 938-NP00038 | 5540000 | 2+kk / 57 | 49.753, 18.133 | `900083` 991-NP00091 | 8 |
| msk-flats-noreserved-p5.html | 131 | 21 | 15 | `900011` 937-NP00037 | 5470000 | 2+kk / 59 | 49.753, 18.133 | `900042` 942-NP00042 | 15 |
| msk-flats-p7.html | 144 | 18 | 18 | `900032` 940-NP00040 | Prodáno | 4+1 / 113 | 49.923, 17.973 | `900007` 935-NP00035 | 18 |
| msk-houses-p1.html | 100 | 21 | 0 | `900121` 959-NP00059 | 9790000 | null / 105 | 49.853, 18.313 | `900067` 953-NP00053 | 1 |
| msk-houses-p5.html | 100 | 16 | 13 | `900037` 911-NP00011 | Cena na vyžádání v kanceláři | null / 92 | 49.613, 18.153 | `900004` 919-NP00019 | 15 |

- Reserved IDs are not marked on cards. Set difference `msk-flats-p5` minus `msk-flats-noreserved-p5` =
  13 IDs: `900001`, `900033`, `900034`, `900040`, `900041`, `900048`, `900049`, `900052`, `900057`, `900058`, `900080`, `900100`, `900112` (MSK flats had 13 reserved on 2026-12-09).
  `msk-flats-p5` also holds 2 sold card(s): `900083`, `900103`.
- `noreserved` total is 131 = 144 - 13.
- First card of `msk-flats-p1.html`: id `900124`, ref `923-NP00023`, title "Prodej bytu 4+1 v družstevním vlastnictví 81 m², Bruntál", data-gps `49°59'34.80"N,17°27'46.80"E`
  -> lat 49.993, lon 17.463, price 3580000 ("3 580 000 Kč ( za nemovitost)"), address "Testovací , Bruntál , Moravskoslezský kraj".
- First sold card of `msk-flats-p7.html`: id `900032`, class `pl-items__item pl-items__item--sold`, `data-price` "Prodáno",
  tags [('tags__item--exclusive', 'Exkluzivně'), ('tags__item--sold', 'Prodáno')].

## Expected values: detail pages (`remax_detail.py` param table + main tag block)

| File | Status | <title> | `.pd-header__price` | Main tags (`div.tags.mb-4`) | Číslo zakázky | Dispozice | Číslo podlaží | Počet podlaží v objektu | Užitná plocha | Param pairs |
|---|---|---|---|---|---|---|---|---|---|---|
| detail-active-900124.html | 200 OK | Prodej bytu 4+1 v družstevním vlastnictví 81 m², Bruntál \| Reality REMAX | 3 580 000 Kč | exclusive "Exkluzivně" | ID 923-NP00023 | 4+1 | 4 | 8 | 81 m² | 21 |
| detail-reserved-900112.html | 200 OK | Prodej bytu 3+kk v osobním vlastnictví 67 m², Havířov \| Reality REMAX | 4 420 000 Kč | exclusive "Exkluzivně", reserved "Rezervace" | ID 994-NP00094 | 3+kk | 3 | - | 67 m² | 9 |
| detail-sold-900103.html | 200 OK | Prodej bytu 3+1 v družstevním vlastnictví 73 m², Havířov \| Reality REMAX | Prodáno | exclusive "Exkluzivně", sold "Prodáno" | ID 993-NP00093 | 3+1 | 7 | - | 73 m² | 19 |
| detail-dropped-900063.html | 410 Gone | Prodej domů Brno \| Reality REMAX | - | - | - | - | - | - | - | 0 |
| detail-gap-900109.html | 404 Not Found | Stránka nebyla nalezena \| Reality REMAX | - | - | - | - | - | - | - | 0 |

- The listing's own badges are in the first `div.tags.mb-4`. Later `div.tags` blocks belong to related-listing cards: the
  reserved page also contains "Prodáno" tags there, so do not scan the whole page for `tags__item--sold`.
- Floor convention: "Číslo podlaží" counts like NP (ground floor = 1). Evidence: `detail-reserved-900112` says "ve 3. podlaží"
  (Číslo podlaží 3), `detail-sold-900103` "v 7. podlaží" (7), and a probe sample not committed here says "v 5.NP" with
  Číslo podlaží 5 of 5. "Počet podlaží v objektu" is missing on 2 of 3 details here.
- Price: `.pd-header__price` (and `.pd-table__value--price`). The reserved page still shows its price; the sold page shows
  "Prodáno" instead of a price, so the last asking price must come from history. The energy class letter follows the price text.
- Agency reference: "Číslo zakázky" `ID 923-NP00023` -> normalised `923-NP00023` (same as the card's "(ID ...)").
- `detail-dropped-900063.html` (410) renders "Nemovitost nenalezena"; `detail-gap-900109.html` (404) "Stránka nebyla nalezena".

## Land fixtures (PR A, probe 2026-12-15)

Built from three live responses (one request each) as **synthetic pages in the site's markup**: structure,
municipality and okres kept, everything else invented or mapped: listing IDs `9002NN`, slugs from the invented
title, agency references `TST-02NN`, office `Realitka Parcela N s.r.o.` (`/reality/realitka-parcela-N/anonym/`), agent
`Makléř Anonym`, prices x 0.95 to 1.05 rounded to 10 000, plot areas x 0.97 to 1.03, `data-gps` rounded to 2 decimals
+ 0.003, images `https://example.invalid/img/N.jpg`, no street or house number, descriptions invented, no scripts.

| Fixture | Status | Notes |
|---|---|---|
| `msk-land-p1.html + .headers` | 200 OK | `/reality/pozemky/prodej/moravskoslezky-kraj/` (the site's spelling): "Zobrazujeme výsledky 1-21 z celkem 97", 21 cards, paginator `?stranka=N`; no building-plot sub-path is linked and no card names a plot kind ("Prodej pozemku <m²> m², <city>") |
| `detail-land-a.html + .headers` | 200 OK | id `900205`, "Prodej pozemku 920 m², Ostrava", "Cena na vyžádání v kanceláři", "Druh pozemku: Pro bydlení", "Celková plocha: 920 m²", breadcrumb `/reality/pozemky/` |
| `detail-land-b.html + .headers` | 200 OK | id `900211`, "Prodej pozemku 3971 m², Ostravice", 4 170 000 Kč, "Druh pozemku: Pro bydlení", "Celková plocha: 3 971 m²" |

First card `900201`: "Prodej pozemku 2514 m², Dolní Lutyně", 2 360 000 Kč. Plot area is in the title and in "Celková
plocha" (or "Plocha pozemku"); the kind is only on the detail ("Druh pozemku"). A plot detail's breadcrumb starts with
`/reality/pozemky/`.
