# Test-Integration.ps1 - end to end: listing.json -> Invoke-Collectors -> Build-Dossier (+ Test-Dossier) -> headless render.
# Usage: powershell -NoProfile -File tests\Test-Integration.ps1 [-SkipCollectors] [-SkipComparables] [-SkipRender]
# Windows PowerShell 5.1, ASCII only (Czech text is built from code points).
param([switch]$SkipCollectors, [switch]$SkipComparables, [switch]$SkipRender)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Import-Module (Join-Path $root 'scripts\lib\HouseResearch.psm1') -Force
Add-Type -AssemblyName System.Web.Extensions
$out = Join-Path $PSScriptRoot 'out\integration'
$data = Join-Path $out 'data'
$cache = Join-Path $out 'osm-cache'
$ex = Join-Path $root 'examples\sample-dossier'
if (-not (Test-Path -LiteralPath $ex)) { throw "Needs a locally built example dossier at $ex (kept out of the repo, see SKILL.md)." }
$fails = New-Object Collections.ArrayList
function Check([string]$name, [bool]$ok, [string]$detail) {
    if ($ok) { Write-Host "PASS  $name  $detail" } else { Write-Host "FAIL  $name  $detail"; [void]$fails.Add($name) }
}
function Invoke-Ps([string]$script, [string[]]$more) {
    $a = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $root "scripts\$script")) + $more
    & powershell @a | Out-Host
    return [int]$LASTEXITCODE
}
$mun = 'Vzorov'; $okr = 'Ukazkovy okres'; $part = 'Vzorov-sever'; $street = 'Uk' + [char]0xE1 + 'zkov' + [char]0xE1

New-Item -ItemType Directory -Force -Path $data | Out-Null
if (-not $SkipCollectors) {
    foreach ($n in 'cadastre', 'hazards', 'mapdata', 'access', 'comps') { $p = Join-Path $data "$n.json"; if (Test-Path -LiteralPath $p) { [IO.File]::Delete($p) } }
    # A cache left by an earlier offline fallback would silently replace the live Overpass data, so every run starts clean.
    if (Test-Path -LiteralPath $cache) { Remove-Item -LiteralPath $cache -Recurse -Force }
    $script:usedFallback = $false
    $listing = [ordered]@{
        source_url = 'https://example.invalid/listing'; portal = 'other'; captured_at = '2026-12-09T13:00:00'
        title = "$street 12"; price_czk = 4990000; property_type = 'house'; usable_m2 = 84; plot_m2 = 371
        address = [ordered]@{ street = $street; house_no = '12'; city = $mun; city_part = $part; okres = $okr }
        gps = [ordered]@{ lat = 50.0790; lon = 14.4307; precision = 'address'; from = 'test' }
        energy_label = 'G'; claims = @()
    }
    Write-HrJson -Object $listing -Path (Join-Path $data 'listing.json')
    $args1 = @('-HouseDir', $out, '-OverpassCacheDir', $cache)
    if ($SkipComparables) { $args1 += '-SkipComparables' }
    $code = Invoke-Ps 'Invoke-Collectors.ps1' $args1
    $ap = Join-Path $data 'access.json'
    if (-not (Test-Path -LiteralPath $ap) -or @((Read-HrJson $ap).routes).Count -eq 0) {
        $script:usedFallback = $true
        Write-Host 'WARN  live Overpass gave no routes; seeding the cache with tests\fixtures\access-osm.json and re-running Get-AccessRoute'
        New-Item -ItemType Directory -Force -Path $cache | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'fixtures\access-osm.json') -Destination (Join-Path $cache 'access.osm.json') -Force
        [void](Invoke-Ps 'Get-AccessRoute.ps1' @('-Lat', '50.0790', '-Lon', '14.4307', '-OutDir', $data, '-OverpassCache', (Join-Path $cache 'access.osm.json')))
    }
    if (-not (Test-Path -LiteralPath (Join-Path $data 'mapdata.json'))) {
        $script:usedFallback = $true
        Write-Host 'WARN  Overpass unavailable for Get-MapData; seeding EMPTY plot/hood caches so only the cadastre parcels are drawn (offline fallback)'
        New-Item -ItemType Directory -Force -Path $cache | Out-Null
        foreach ($cf in 'plot.osm.json', 'hood.osm.json') { [IO.File]::WriteAllText((Join-Path $cache $cf), '{"elements":[]}', (New-Object Text.UTF8Encoding($false))) }
        [void](Invoke-Ps 'Get-MapData.ps1' @('-Lat', '50.0790', '-Lon', '14.4307', '-OutDir', $data, '-OverpassCacheDir', $cache))
    }
}
foreach ($n in 'cadastre', 'hazards', 'mapdata', 'access') { Check "collector output $n.json" (Test-Path -LiteralPath (Join-Path $data "$n.json")) '' }
if (-not $SkipCollectors) {
    $md = Read-HrJson (Join-Path $data 'mapdata.json')
    $osmPlot = @($md.plot.features | Where-Object { $_.k -ne 'parcel' }).Count
    $poiCount = @($md.pois).Count
    if ($script:usedFallback) { Write-Host "WARN  offline fallback used: map has $osmPlot OSM plot features, $poiCount POIs (live map NOT tested)" }
    else { Check 'live map has OSM features and POIs' (($osmPlot -ge 20) -and ($poiCount -ge 20)) "plot OSM features=$osmPlot, POIs=$poiCount" }
}
if (-not $SkipComparables) { Check 'collector output comps.json' (Test-Path -LiteralPath (Join-Path $data 'comps.json')) '' }

# parcels with roles reach mapdata from cadastre.json alone
$m = Read-HrJson (Join-Path $data 'mapdata.json')
$par = @($m.plot.features | Where-Object { $_.k -eq 'parcel' })
$roles = @($par | Where-Object { $_.c } | ForEach-Object { $_.c } | Sort-Object -Unique)
Check 'mapdata has parcels with roles (from cadastre.json)' ($par.Count -ge 5 -and $roles -contains 'house') "$($par.Count) parcels; roles: $($roles -join ',')"
Check 'no raw candidate-own role in mapdata' ($roles -notcontains 'candidate-own') ''

# the writer's inputs
# The example narrative names two listing ids from its own day; point them at listings of the fresh comps.json
# (the writer does the same on a real run: readComparables must be ids of the current comps.json).
$nar = [IO.File]::ReadAllText((Join-Path $ex 'narrative.json'), [Text.Encoding]::UTF8)
$cpath = Join-Path $data 'comps.json'
if (Test-Path -LiteralPath $cpath) {
    $fresh = @((Read-HrJson $cpath).listings | Select-Object -First 2 | ForEach-Object { [string]$_.id })
    $old = @([regex]::Matches($nar, '"readComparables"\s*:\s*\[(.*?)\]\s*,\s*"(?:context|contextTitle|an)"', 'Singleline') | ForEach-Object { $_.Groups[1].Value })
    $ids = @([regex]::Matches(($old -join ' '), '"id"\s*:\s*"(\d+)"') | ForEach-Object { $_.Groups[1].Value })
    for ($i = 0; $i -lt [Math]::Min($ids.Count, $fresh.Count); $i++) { $nar = $nar.Replace('"' + $ids[$i] + '"', '"' + $fresh[$i] + '"') }
}
[IO.File]::WriteAllText((Join-Path $out 'narrative.json'), $nar, (New-Object Text.UTF8Encoding($false)))
Copy-Item -LiteralPath (Join-Path $ex 'data\registry.json') -Destination (Join-Path $data 'registry.json') -Force
$bc = Invoke-Ps 'Build-Dossier.ps1' @('-HouseDir', $out, '-ForbiddenNames', 'Zzz Testname;Qqq Othername', '-NoArchive')
Check 'Build-Dossier (incl. Test-Dossier) exit code 0' ($bc -eq 0) "exit $bc"
$tc = Invoke-Ps 'Test-Dossier.ps1' @('-HouseDir', $out)
Check 'Test-Dossier exit code 0' ($tc -eq 0) "exit $tc"

# index.html embeds the FRESH data
$html = [IO.File]::ReadAllText((Join-Path $out 'index.html'), [Text.Encoding]::UTF8)
$mm = [regex]::Match($html, '<script type="application/json" id="dossier">(.*?)</script>', 'Singleline')
Check 'dossier JSON found in index.html' $mm.Success ''
if ($mm.Success) {
    $ser = New-Object Web.Script.Serialization.JavaScriptSerializer; $ser.MaxJsonLength = [int]::MaxValue; $ser.RecursionLimit = 200
    $d = $ser.DeserializeObject($mm.Groups[1].Value)
    $acc = Read-HrJson (Join-Path $data 'access.json')
    Check 'embedded access routes == fresh access.json' (@($d['data']['access']['routes']).Count -eq @($acc.routes).Count -and [double]$d['data']['access']['routes'][0]['length_m'] -eq [double]$acc.routes[0].length_m) "$(@($acc.routes).Count) routes, first $($acc.routes[0].length_m) m"
    Check 'embedded mapdata == fresh mapdata.json' (@($d['data']['map']['plot']['features']).Count -eq @($m.plot.features).Count -and @($d['data']['map']['pois']).Count -eq @($m.pois).Count) "$(@($m.plot.features).Count) plot features"
    Check 'embedded registry present' ($null -ne $d['data']['registry']) ''
    $cp = Join-Path $data 'comps.json'
    if (Test-Path -LiteralPath $cp) {
        $cj = Read-HrJson $cp
        Check 'embedded comps == fresh comps.json' (@($d['data']['comps']['listings']).Count -eq @($cj.listings).Count -and [string]$d['data']['comps']['fetched_at'] -eq [string]$cj.fetched_at) "$(@($cj.listings).Count) listings, fetched $($cj.fetched_at)"
        Check 'comps has subject.id and stats.*.median_price' ((@($cj.subject.PSObject.Properties.Name) -contains 'id') -and $null -ne $cj.stats.municipality.median_price) "median_price $($cj.stats.municipality.median_price)"
        Check 'comps listings have url' (@($cj.listings | Where-Object { $_.url }).Count -eq @($cj.listings).Count) ''
    }
    Check 'dossier carries no forbidden test name' ($html -notmatch 'Zzz Testname') ''
}

# render in headless Chrome: console errors and sideways scroll at 400 px
if (-not $SkipRender) {
    $browser = @('C:\Program Files\Google\Chrome\Application\chrome.exe', 'C:\Program Files (x86)\Google\Chrome\Application\chrome.exe', 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe') | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (-not $browser) { Check 'headless render' $false 'no Chrome/Edge found' }
    else {
        $probe = @'
<script>
window.__errs=[];window.addEventListener('error',function(e){window.__errs.push(String(e.message))});
var __ce=console.error;console.error=function(){window.__errs.push([].slice.call(arguments).join(' '));__ce.apply(console,arguments)};
window.addEventListener('load',function(){setTimeout(function(){var de=document.documentElement;var o=document.createElement('pre');o.id='probe';
o.textContent=JSON.stringify({errors:window.__errs,sw:de.scrollWidth,iw:window.innerWidth,cw:de.clientWidth});document.body.appendChild(o)},1500)});
</script>
'@
        $pagePath = Join-Path $out 'probe.html'
        [IO.File]::WriteAllText($pagePath, $html.Replace('<head>', '<head>' + $probe), (New-Object Text.UTF8Encoding($false)))
        $harness = Join-Path $out 'harness.html'
        $hv = '<!DOCTYPE html><html><body style="margin:0"><iframe id="f" src="probe.html" style="width:400px;height:900px;border:0"></iframe><script>window.addEventListener("load",function(){setTimeout(function(){var d=document.getElementById("f").contentDocument;var p=d&&d.getElementById("probe");var o=document.createElement("pre");o.id="probe";o.textContent=p?p.textContent:"";document.body.appendChild(o)},4000)})</script></body></html>'
        [IO.File]::WriteAllText($harness, $hv, (New-Object Text.UTF8Encoding($false)))
        foreach ($w in 400, 1200) {
            $prof = Join-Path $out "chrome-profile-$w"
            # 400 px: probe.html runs inside a 400 px wide iframe (a headless window cannot go below about 500 px)
            $target = if ($w -eq 400) { $harness } else { $pagePath }
            $dom = & $browser --headless=new --disable-gpu --no-first-run --allow-file-access-from-files "--user-data-dir=$prof" "--window-size=1000,900" --virtual-time-budget=9000 --dump-dom ("file:///" + ($target -replace '\\', '/')) 2>$null | Out-String
            $pm = [regex]::Match($dom, '<pre id="probe">(.*?)</pre>', 'Singleline')
            if (-not $pm.Success -or -not $pm.Groups[1].Value.Trim()) { Check "render $w px" $false 'probe not found in DOM (page did not load or script crashed)'; continue }
            $r = [System.Net.WebUtility]::HtmlDecode($pm.Groups[1].Value) | ConvertFrom-Json
            Check "render $w px: 0 console errors" (@($r.errors).Count -eq 0) (@($r.errors) -join ' | ')
            Check "render $w px: no sideways scroll" ($r.sw -le $r.cw) "scrollWidth $($r.sw), clientWidth $($r.cw), innerWidth $($r.iw)"
        }
        if (Test-Path -LiteralPath $harness) { [IO.File]::Delete($harness) }        if (Test-Path -LiteralPath $pagePath) { [IO.File]::Delete($pagePath) }
    }
}
Write-Host ''
if ($fails.Count -gt 0) { Write-Host "FAILED: $($fails -join '; ')"; exit 1 }
Write-Host 'All integration checks passed.'; exit 0
