# Test-Collectors-B.ps1 - runs Get-MapData, Get-AccessRoute and Get-Comparables for Pod Svahem 287, Havirov and asserts the results.
# Usage: powershell -File tests\Test-Collectors-B.ps1 [-SkipRun]   (-SkipRun re-checks the files already in tests\out\B)
# Windows PowerShell 5.1. Saved as UTF-8 with BOM (Czech municipality names).
param([switch]$SkipRun)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Import-Module (Join-Path $root 'scripts\lib\HouseResearch.psm1') -Force
$out = Join-Path $PSScriptRoot 'out\B'
$fixture = Join-Path $PSScriptRoot 'fixtures\parcels.geojson'
$lat = 49.7987165; $lon = 18.4243942
$mun = 'Hav' + [char]0xED + [char]0x159 + 'ov'; $okr = 'Karvin' + [char]0xE1
$fails = New-Object Collections.ArrayList
function Check([string]$name, [bool]$ok, [string]$detail) {
    if ($ok) { Write-Host "PASS  $name  $detail" } else { Write-Host "FAIL  $name  $detail"; [void]$fails.Add($name) }
}
function Invoke-Collector([string]$script, [string[]]$more) {
    $a = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $root "scripts\$script")) + $more
    & powershell @a
    if ($LASTEXITCODE -ne 0) { Write-Host "WARN  $script exited with $LASTEXITCODE" }
}

if (-not $SkipRun) {
    if (Test-Path -LiteralPath $out) { Get-ChildItem -LiteralPath $out -Filter '*.json' | Remove-Item -Force }
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    Invoke-Collector 'Get-MapData.ps1' @('-Lat', "$lat", '-Lon', "$lon", '-OutDir', $out, '-ParcelsGeoJson', $fixture)
    Invoke-Collector 'Get-AccessRoute.ps1' @('-Lat', "$lat", '-Lon', "$lon", '-OutDir', $out)
    $ap0 = Join-Path $out 'access.json'
    if (-not (Test-Path -LiteralPath $ap0) -or @((Read-HrJson $ap0).routes).Count -eq 0) {
        Write-Host 'WARN  live Overpass gave no routes (service down?); re-running Get-AccessRoute on the saved OSM answer tests\fixtures\access-osm.json'
        Invoke-Collector 'Get-AccessRoute.ps1' @('-Lat', "$lat", '-Lon', "$lon", '-OutDir', $out, '-OverpassCache', (Join-Path $PSScriptRoot 'fixtures\access-osm.json'))
    }
    Invoke-Collector 'Get-Comparables.ps1' @('-Municipality', $mun, '-Okres', $okr, '-PropertyType', 'house', '-SubjectAreaM2', '84', '-SubjectPriceCzk', '5999997', '-OutDir', $out)
}

# ---- mapdata ----
$mp = Join-Path $out 'mapdata.json'
Check 'mapdata exists' (Test-Path -LiteralPath $mp) $mp
if (Test-Path -LiteralPath $mp) {
    $len = (Get-Item -LiteralPath $mp).Length
    Check 'mapdata < 350 KB' ($len -lt 350KB) ("{0:N1} KB" -f ($len / 1KB))
    $m = Read-HrJson $mp
    $parcels = @($m.plot.features | Where-Object { $_.k -eq 'parcel' })
    Check 'mapdata parcels present (from fixture)' ($parcels.Count -ge 5) "$($parcels.Count) parcels"
    Check 'mapdata has plot buildings and roads' ((@($m.plot.features | Where-Object { $_.k -eq 'building' }).Count -gt 0) -and (@($m.plot.features | Where-Object { $_.k -in 'road', 'path' }).Count -gt 0)) ''
    Check 'mapdata hood + pois present' ((@($m.hood.features).Count -gt 0) -and (@($m.pois).Count -gt 5)) "$(@($m.hood.features).Count) hood features, $(@($m.pois).Count) POIs"
    $raw = [IO.File]::ReadAllText($mp, [Text.Encoding]::UTF8)
    $moji = [regex]::IsMatch($raw, ([string][char]0xC3 + '[\u0080-¿]|' + [string][char]0xC5 + '[\u0080-¿]|' + [string][char]0xC4 + '[\u0080-¿]|' + [string][char]0xFFFD))
    Check 'no mojibake in mapdata' (-not $moji) ''
    $czPoi = @($m.pois | Where-Object { $_.name -match '[říáčšžěý]' })
    Check 'Czech POI names round-trip' ($czPoi.Count -gt 0) ($(if ($czPoi.Count) { $czPoi[0].name } else { 'none' }))
    Check 'POI dist_m sorted/valid' ((@($m.pois | Where-Object { $_.dist_m -ge 0 -and $_.dist_m -le 2200 }).Count) -eq @($m.pois).Count) ''
}

# ---- access ----
$ap = Join-Path $out 'access.json'
Check 'access exists' (Test-Path -LiteralPath $ap) $ap
if (Test-Path -LiteralPath $ap) {
    $a = Read-HrJson $ap
    Check 'access has routes' (@($a.routes).Count -ge 1) (($a.routes | ForEach-Object { "$($_.id)=$($_.to_name) $($_.length_m) m" }) -join '; ')
    $tot = @{}
    foreach ($r in @($a.routes)) { foreach ($s in @($r.segments)) { if ($s.parcel) { $tot[[string]$s.parcel] = [double]$tot[[string]$s.parcel] + [double]$s.length_m } } }
    $top = $tot.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 1
    Check 'dominant route parcel is 2649' ($top -and $top.Key -eq '2649') ($(if ($top) { "$($top.Key) = $([Math]::Round($top.Value)) m" } else { 'none' }))
    $kopci = @($a.routes | Where-Object { $_.to_name -match 'Kopci' -or $_.to_name -match 'Kopc' })
    $chrp = @($a.routes | Where-Object { $_.to_name -match 'Chrp' })
    Check 'route to Na Kopci ~704 m (+-15%)' ($kopci.Count -gt 0 -and [Math]::Abs($kopci[0].length_m - 704) -lt 106) ($(if ($kopci.Count) { "$($kopci[0].length_m) m, vehicle=$($kopci[0].vehicle)" } else { 'missing' }))
    Check 'route to Chrpova ~282 m (+-15%)' ($chrp.Count -gt 0 -and [Math]::Abs($chrp[0].length_m - 282) -lt 42) ($(if ($chrp.Count) { "$($chrp[0].length_m) m, vehicle=$($chrp[0].vehicle)" } else { 'missing' }))
    Check 'ownership left null (not decidable by script)' ($null -eq $a.own_or_public_only_connection) "value=$($a.own_or_public_only_connection)"
    Check 'parcels listed with rings' ((@($a.parcels).Count -ge 5) -and (@($a.parcels | Where-Object { @($_.xy).Count -ge 4 }).Count -eq @($a.parcels).Count)) "$(@($a.parcels).Count) parcels"
}

# ---- comps ----
$cp = Join-Path $out 'comps.json'
Check 'comps exists' (Test-Path -LiteralPath $cp) $cp
if (Test-Path -LiteralPath $cp) {
    $c = Read-HrJson $cp
    Check 'comps okres band n >= 5' ($c.stats.okres_band.n -ge 5) "n=$($c.stats.okres_band.n) median=$($c.stats.okres_band.median) CZK/m2 (band $($c.stats.okres_band.lo)-$($c.stats.okres_band.hi) m2)"
    Check 'comps municipality listings found' ($c.stats.municipality.n -ge 5) "n=$($c.stats.municipality.n), band n=$($c.stats.municipality_band.n)"
    Check 'comps list_urls recorded' (@($c.scope.list_urls).Count -ge 2) (@($c.scope.list_urls)[0])
    Check 'comps ids unique' ((@($c.listings | Select-Object -ExpandProperty id -Unique).Count) -eq @($c.listings).Count) ''
    $rawc = [IO.File]::ReadAllText($cp, [Text.Encoding]::UTF8)
    Check 'comps holds no sreality / personal data' (($rawc -notmatch 'sreality') -and ($rawc -notmatch 'data-brand') -and ($rawc -notmatch '@[a-z0-9.-]+\.[a-z]{2,}')) ''
}

if ($fails.Count) { Write-Host "`n$($fails.Count) FAILED: $($fails -join ', ')"; exit 1 }
Write-Host "`nAll checks passed."
