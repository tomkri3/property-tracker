# robots.txt fixtures (used by the crawl framework tests)

Saved as public site policies, rules unchanged. The only change: `Sitemap:` lines were removed (they are
not needed by the tests). Sidecars as for the other fixtures.

| Fixture | Status | Notes |
|---|---|---|
| `idnes.txt + idnes.headers` | 200 OK | reality.idnes.cz (Content-Type is text/html as served) |
| `bezrealitky.txt + bezrealitky.headers` | 200 OK | www.bezrealitky.cz |
| `remax.txt + remax.headers` | 200 OK | www.remax-czech.cz |
| `bazos.txt + bazos.headers` | 200 OK | reality.bazos.cz |
| `sreality.txt + sreality.headers` | 200 OK | www.sreality.cz: `User-agent: *` -> `Disallow: /`; named search bots have their own groups |
