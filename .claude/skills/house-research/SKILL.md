---
name: house-research
description: Due-diligence research on one Czech property (house or flat) from a listing link or address. It produces a fixed-layout, bilingual EN/CS interactive dossier page with a map, a listing-vs-record check, red flags, a risk scorecard, legal and cadastre status, an energy calculator, price comparables, a saved checklist and seller questions. Use it whenever the user pastes a real-estate listing (sreality, idnes, bezrealitky, remax, bazos or any other inzerát) or an address and wants to know about the property or its surroundings, or asks to "check this house", "prověřit nemovitost", "find everything about this house", or wants a buying, renovation or risk assessment of a specific property, even if they don't say "dossier".
---

# House research

One listing link in, one published dossier page out. Scripts do the fixed data pulls. One researcher agent and one writer agent do the judgment work. The page is rendered from a formal data contract, so every dossier looks the same.

**Skill dir:** `.claude/skills/house-research` (below: `<skill>`)
**Run dir:** `houses/<slug>/` at the repo root. It is git-ignored because it can hold land-registry owner types.

Read `references/design.md` once per session for the architecture and file shapes. The other references are loaded only by the step that needs them.

## Ground rules (why they matter)

- **Shell:** PowerShell only, never Bash or Python. The scripts are Windows PowerShell 5.1 code, and the user works that way.
- **No personal data:** never store, print or publish a private person's name. That covers owners, sellers, brokers and neighbours, even when the user pastes them. Legal entities (city, state, companies, agencies) are fine. Owner names reach the validator only through `-ForbiddenNames` on the command line, never through a file.
- **Sreality:** never scrape it with scripts. Its terms and robots.txt forbid it (`docs/PLAN.md` §10.5). Reading one listing once in Chrome is fine. Comparables come from reality.idnes.cz, whose robots.txt allows it.
- **Questions:** ask through AskUserQuestion, not in chat prose. Explain every acronym the first time. This user wants questions up front, and again before the final draft.
- **CAPTCHAs:** never solve one or sign in for the user. The land registry's owner view is the user's step.
- **Subagents:** spawn them with `model: "sonnet"`. A run should cost about one researcher and one writer. Don't fan out extra agents unless the user asks for more research rounds.

## The run

### 0. Intake (AskUserQuestion, one call)
Ask only what the listing can't tell you:
- the purpose (buying, renting, renovating, own home), which sets the emphasis of the narrative
- anything already known (a viewing done, a price offer, specific worries)

Defaults that need no question: both languages, Facts view by default, all four interactive parts.

### 1. Listing → `data/listing.json` (main session, Chrome)
Follow `references/chrome-steps.md` step 1:
- read the page once
- run the structured-data probe
- write `listing.json`
- pick the slug (ASCII street-number-municipality, e.g. `pod-svahem-287-havirov`)

Optionally do the photo review (step 1b) into `data/photos.md`. It is cheap, and it found the missing-basement-photos flag last time.

### 2. Collectors and researcher, in parallel
Start the researcher first, because it takes longest. Fill `references/researcher-brief.md` (placeholders `{{…}}`) and spawn one Sonnet agent with it, in the background. It writes `data/research.md`.

Then run the collectors:
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File <skill>\scripts\Invoke-Collectors.ps1 -HouseDir houses\<slug>
```
This writes `cadastre.json`, `hazards.json`, `mapdata.json`, `access.json` and `comps.json`, and prints a status table. A failed step is recorded, not fatal.
- If Overpass is down, rerun later with `-OverpassCacheDir`.
- If idnes has no list for the municipality, the okres stats still work.

### 3. Land registry (main session + user)
1. **Public part:** run the snippet in `references/chrome-steps.md` step 4 on a Nahlížení do KN tab, using the ISKN ids from `cadastre.json` (house + touching parcels) and `access.json` (route parcels). This gives LV numbers and land types.
2. **Owner view:** ask the user with AskUserQuestion, giving the direct links. Offer two ways:
   - **They sign in to Nahlížení in Chrome themselves.** This is preferred. Then rerun the same snippet over all parcels: it returns owner types, the state-property manager and restriction types, never private names.
   - **They paste the signed-in view** of the house parcel (owner, *Omezení vlastnického práva*, *Jiné zápisy*, price-record proceeding) and of any access parcel whose owner is still unknown.
3. Write `data/registry.json`, types only. Keep any private names you saw (pastes, the listing's broker) in session memory for `-ForbiddenNames`.

Access matters more than it looks: last time every route crossed a company's parcel with no registered right of way. That became the top red flag.

### 4. Writer
When the researcher is done and steps 2–3 are in, fill `references/writer-brief.md` and spawn one Sonnet agent. It reads everything in `data/` plus the following:
- `references/legal-cz.md`
- `references/data-contract.md`
- `assets/checklist-base.json`
- `assets/questions-base.json`

It writes `narrative.json`, then runs the build and validator until they pass.

### 5. Build, check, publish
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File <skill>\scripts\Build-Dossier.ps1 -HouseDir houses\<slug> -Publishable -ForbiddenNames 'Surname1;Surname2'
```
Under `powershell -File`, separate the names with `;`: a comma list arrives as one string.
`-Publishable` strips private registry detail from the embedded data. The build runs `Test-Dossier.ps1` and must pass.

A publishable build that passes is also stored as HTML at `dossiers/<slug>/<yyyy-MM-dd>.html` plus `latest.html`. That gives a dated history per property, readable offline. `-NoArchive` skips it, and non-publishable builds, like the writer's draft iterations, never archive.

`dossiers/` is committed. The user chose on 2026-12-10 to keep dossiers in the repo even though it is **public on GitHub**. That is exactly why only `-Publishable` builds that passed the forbidden-names check land there.

Then publish:
1. Call the artifacts `guide` once per session (intent `other`, topic `pages`). The template already meets its page rules.
2. Call `publish_files` with `houses\<slug>\index.html` as `index.html`, title `<Street> <number> dossier` and icon `house`.
3. Call `declare_capabilities` with `{db:{}, user:{}}` so the checklist saves per person.
4. Save `{slug, version, url}` to `houses/<slug>/artifact.json`, so a rerun republishes the same artifact (`publish_files` with `slug` + `base_version`).

### 6. Review round, then final
Give the user the link and the top findings: open with the decisive ones, list the open items, and say what needs an office or an inspection.
- Ask for corrections and extra checks before calling it final.
- If they want more research, run another researcher round on the listed gaps only, then rerun the writer on the changed sections and rebuild.

When the user accepts the final draft:
1. Commit `dossiers/<slug>/`, on a branch when the repo is on `main`, with the message "Add dossier <slug> <date>".
2. Push it. The repo is public, so confirm the push in that same final question.

## Files

| Path | What it is |
|---|---|
| `references/design.md` | architecture, pipeline, rules, data-file shapes |
| `references/chrome-steps.md` | listing probe, `listing.json` shape, photo review, Nahlížení snippet, registry recording |
| `references/sources.md` | every public endpoint the collectors use, with failure modes and manual-check links |
| `references/data-contract.md` | `narrative.json` / `dossier.json` contract `house-dossier/1` |
| `references/legal-cz.md` | Czech purchase law and practice, with re-verify dates |
| `references/researcher-brief.md`, `writer-brief.md` | agent prompt templates |
| `assets/checklist-base.json`, `questions-base.json` | tagged checklist items and seller questions (stable ids keep ticks) |
| `assets/energy-defaults.json` | calculator defaults with sources; re-verify each January |
| `assets/template/` | the page renderer: `shell.html`, `app.js`, `styles.css` |
| `scripts/` | collectors, `Invoke-Collectors.ps1`, `Build-Dossier.ps1`, `Test-Dossier.ps1`, `lib/HouseResearch.psm1` |
| `examples/pod-svahem-287/` | worked example and regression fixture |
| `tests/` | `Test-Collectors-A.ps1`, `Test-Collectors-B.ps1`, `Test-Integration.ps1` |

## Maintenance

- **When a public service changes:** fix the collector, update `references/sources.md`, and rerun `tests/Test-Collectors-*.ps1`.
- **When the template changes:** bump the contract version only on breaking changes. Rebuild `examples/pod-svahem-287` and check it still passes Test-Dossier.
- **Every January**, and when a re-verify note in `legal-cz.md` falls due: refresh `assets/energy-defaults.json` and `legal-cz.md`.
