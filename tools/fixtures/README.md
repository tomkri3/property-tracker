# Parser-test fixtures: how they were made

`src/test/resources/fixtures/<source>/` holds saved responses from the 2026-12-09 feasibility and
verification probes, scrubbed of personal data, for the parser tests of the source adapters
(`idnes`, `bezrealitky`, `remax`, `bazos`, `sreality`) and the robots.txt tests (`robots`).

- Each `<stem>.html|json|txt` has a sidecar `<stem>.headers`: the HTTP status line plus only
  `Content-Type`, `Location`, `Last-Modified` and `X-Robots-Tag` (LF line endings). Redirects are
  headers-only fixtures.
- Each source folder has a `MANIFEST.md`: provenance, what was scrubbed, and the expected values
  for parser tests. Those values were computed by running the probes' prototype parsers on the
  **scrubbed** files; the prototypes themselves are not in this repo.
- `bazos/extraction-cases.tsv`: hand-checked cases for the bazos free-text extraction.
- Fixture files are committed as `-text` (see `.gitattributes`): their bytes are never converted.
- Never commit cookies, cookie jars, request logs, `*.jsonl`, sreality web HTML, sitemaps or PDFs.
  `scrub.py` refuses such paths.

`src/main/resources/geo/zv_cobce_psc.csv` is the Česká pošta "obce a PSČ" table
(`csv_cobce_psc.zip`, downloaded 2026-12-09), copied byte for byte: cp1250, `;`-separated.

## Tools (stdlib Python, run with `python -I`)

```
python -I tools/fixtures/scrub.py --src <probe scratchpad> --out src/test/resources/fixtures --manifest <file outside the repo> --report <file outside the repo>
python -I tools/fixtures/check_pii.py src/test/resources/fixtures --denylist <file outside the repo> [--suspects]
```

- **`scrub.py`** copies the responses listed in its `--manifest` file (kept outside the repo; `load_manifest` documents the format) and scrubs them. All rules are
  generic; no real name is written in the script. Personal names are found from page structure
  (broker blocks, seller links, JSON user blocks) and then replaced wherever they occur.
  - every file: e-mail addresses -> `info@example.invalid` (also in entity-encoded `mailto:`
    runs); `tel:` links and Czech/Slovak phone numbers -> `+420 000 000 0NN`, the same real
    number always getting the same `NN`; broker portrait URLs -> `/x.jpg`;
  - idnes: broker names -> `Makléř Anonym` (`.b-author*`, avatars, region specialist), person
    names in `data-brand` / `listing_brand` -> `Makléř Anonym` (company names kept),
    `account.<hex>` -> a consistent fake hex, `/makler/detail/<slug>/` -> `/makler/detail/anonym/`;
  - RE/MAX: the agent sidebar (`.pd-sidebar__agent-info*`): name, photo, agent slug in links;
  - bazos: the 4th argument of `odeslatakci('rating',...)` -> `Prodejce`, `user_id` and
    `phone_id` mapped consistently to fake numbers (`99000NNN`, `98000NNN`) so seller grouping
    still works, the "Jméno:" row -> `Prodejce`, a seller's own name inside their ad text -> `Prodejce`;
  - bezrealitky: values of name/phone/e-mail/owner/contact keys inside `__NEXT_DATA__` (none
    present in these pages; the JSON stays valid and byte-identical);
  - sreality: lists trimmed to 40 items with `pagination.total` = 40, every `user_id` -> 0, the
    detail's `user` block replaced; the premise (company) name and IČ are kept.
  `--report` lists every replacement **with the real values**; keep it outside the repo.
- **`check_pii.py`** scans the fixtures (raw, entity-decoded, URL-decoded and JSON-decoded text)
  for e-mail addresses and phone numbers other than the placeholders, for every value of a
  denylist, and checks that bazos seller labels are `Prodejce` and sreality `user_id`s are 0. It
  exits 1 on any finding. `--suspects` also lists capitalised name pairs near broker/seller words
  for a manual review (they are not findings).
  - The denylist holds the real values collected from the original pages, one per line as
    `<type><TAB><value>` with type `name`, `surname`, `email`, `phone`, `slug` or `id`. It must
    never be committed.
- **`FixturePrivacyTest`** (`src/test/java/cz/propertytracker/fixtures/`) runs the generic part of
  the check (e-mails, phones, bazos sellers, sreality user IDs) in every build.

## Adding a fixture

1. Add the saved response to your `--manifest` file (outside the repo) and rerun `scrub.py`.
2. Run `check_pii.py` with a denylist built from the new originals, plus `--suspects`, and read
   the suspects by hand.
3. Run the build: `FixturePrivacyTest` must pass.
4. Record provenance and expected values in the source's `MANIFEST.md`.
