# bezrealitky fixtures

Captured as feasibility and verification probes, then anonymised for publication. Status lines come from the
saved response headers. `<stem>.headers` holds the status line plus only Content-Type, Location, Last-Modified
and X-Robots-Tag.

Each page is reduced to what the adapter reads: one `<script id="__NEXT_DATA__">` whose JSON keeps
`props.pageProps.apolloCache` (`ROOT_QUERY` with the list and detail queries, the `Advert:<id>` objects they
reference, and the `Region` objects of the region tree), plus `origAdvert` on detail pages. The rest of the
page markup, the other listings, images, scripts and tracking IDs are removed.

**Anonymisation**
- listing IDs, slugs, `uri` values and `Location` headers: synthetic IDs (`9000001`, `900001`, ...); file names follow the IDs;
- street names: invented names; municipality, district, region and PSČ are unchanged;
- GPS: rounded to 2 decimals, then +0.003 on both coordinates (still in the same municipality);
- prices: each advert multiplied by a factor between 0.95 and 1.05 and rounded to 10 000, with the same factor
  for its price and original price (the discount order is kept) and the same side of 7 000 000;
- descriptions: short invented Czech text that keeps the phrases the tests need (floor, heating, reconstruction);
- other-listing data, owner and contact fields, and image URLs: removed.

## Files

| Fixture | Status | Notes |
|---|---|---|
| `list_byt_msk_p1.html + list_byt_msk_p1.headers` | 200 OK | first flats page |
| `list_byt_msk_p4.html + list_byt_msk_p4.headers` | 200 OK | last flats page (54 = 3 x 15 + 9) |
| `list_byt_msk_p5.headers (headers only)` | 307 Temporary Redirect | 307 past the end |
| `list_dum_msk_p1.html + list_dum_msk_p1.headers` | 200 OK | first houses page |
| `list_dum_msk_p2.html + list_dum_msk_p2.headers` | 200 OK | last houses page (22 = 15 + 7) |
| `detail_9000033.html + detail_9000033.headers` | 200 OK | flat in Ostrava (3+1, 6th floor of 8) |
| `detail_9000036.html + detail_9000036.headers` | 200 OK | flat in Praha (2+kk, 1st floor = 2nd podlaží of 4); discounted |
| `detail_9000003.html + detail_9000003.headers` | 404 Not Found | removed / unknown ID: 404 "Inzerát nenalezen" |
| `detail_9000033_noslug.headers (headers only)` | 308 Permanent Redirect | bare ID -> 308 to the slug URL |

`list_byt_msk_p5.headers`: `Location: /vypis/nabidka-prodej/byt/moravskoslezsky-kraj?page=4` (relative).
`detail_9000033_noslug.headers`: `Location: /nemovitosti-byty-domy/9000033-nabidka-prodej-bytu-testovaci-ostrava` (relative).

## Expected values: list pages

Main query = the `ROOT_QUERY.listAdverts({...})` key without `discountedOnly`; adverts via `list[].__ref` -> `Advert:<id>`.

| File | totalCount | Adverts | offset | Teaser query (discountedOnly) | First ID | First price | disposition / surface / surfaceLand | First gps lat, lng | Last ID | Import types |
|---|---|---|---|---|---|---|---|---|---|---|
| list_byt_msk_p1.html | 54 | 15 | 0 | totalCount= 15 n= 0 | `9000033` | 4520000 | DISP_3_1 / 70 / null | 49.813, 18.233 | `9000023` | BZR_COMFORT, UNDEFINED |
| list_byt_msk_p4.html | 54 | 9 | 45 | totalCount= 15 n= 0 | `9000024` | 2160000 | DISP_3_1 / 64 / null | 49.993, 17.473 | `900001` | UNDEFINED |
| list_dum_msk_p1.html | 22 | 15 | 0 | totalCount= 2 n= 0 | `9000046` | 8470000 | DISP_4_KK / 204 / 4147 | 49.683, 18.263 | `9000018` | BZR_COMFORT, UNDEFINED |
| list_dum_msk_p2.html | 22 | 7 | 15 | totalCount= 2 n= 0 | `9000028` | 7600000 | DISP_6_1 / 191 / 387 | 49.823, 18.243 | `9000008` | UNDEFINED |

First advert of `list_byt_msk_p1.html`:

```json
{
 "id": "9000033",
 "uri": "9000033-nabidka-prodej-bytu-testovaci-ostrava",
 "estateType": "BYT",
 "offerType": "PRODEJ",
 "price": 4520000,
 "originalPrice": 4520000,
 "isDiscounted": false,
 "currency": "CZK",
 "surface": 70,
 "surfaceLand": null,
 "disposition": "DISP_3_1",
 "landType": "UNDEFINED",
 "gps": {"lat": 49.813, "lng": 18.233},
 "address": "Testovací, Ostrava - Zábřeh nad Odrou, Moravskoslezský kraj",
 "type": "UNDEFINED",
 "reserved": false,
 "project": null,
 "datePosted": null
}
```

## Expected values: detail pages

| File | Status | __NEXT_DATA__.page | id | price (original) | disposition / surface | etage | totalFloors | gps | datePosted (UTC) | State / title |
|---|---|---|---|---|---|---|---|---|---|---|
| detail_9000033.html | 200 OK | /detail/[slug] | `9000033` | 4520000 (4520000) | DISP_3_1 / 70 | 6 | 8 | 49.813, 18.233 | 2026-11-08T19:35:13+00:00 | active=True reserved=False |
| detail_9000036.html | 200 OK | /detail/[slug] | `9000036` | 8180000 (8470000) | DISP_2_KK / 69 | 2 | 4 | 50.033, 14.423 | 2026-11-08T22:48:43+00:00 | active=True reserved=False |
| detail_9000003.html | 404 Not Found | /_error | - | - | - | - | - | - | - | Inzerát nenalezen |

- `etage` is the floor as entered by the advertiser. `detail_9000033` has `etage=6`, `totalFloors=8` and the description says
  "v 6. patře", so etage looks like the "patro" count (ground floor = 0), not NP. Unconfirmed: only two samples.
- `datePosted` exists only on details and is a re-publish time.
- The 404 page has `__NEXT_DATA__.page = "/_error"` and `pageProps.statusCode = 404`; identical for removed and never-existing IDs.
