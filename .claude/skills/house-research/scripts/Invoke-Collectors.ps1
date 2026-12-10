# Invoke-Collectors.ps1 - runs every collector for one house, in order, from <HouseDir>\data\listing.json.
# Order: Get-Cadastre, Get-Hazards, Get-MapData (with the cadastre parcels), Get-AccessRoute, Get-Comparables.
# Each step is isolated: a failure is recorded and the next step still runs. Windows PowerShell 5.1, ASCII only.
# Usage: powershell -NoProfile -File Invoke-Collectors.ps1 -HouseDir houses\<slug> [-SkipComparables] [-OverpassCacheDir <dir>]
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$HouseDir,
    [switch]$SkipComparables,
    [string]$OverpassCacheDir   # optional: reuse/save raw Overpass answers (plot.osm.json, hood.osm.json, access.osm.json)
)
$ErrorActionPreference = 'Stop'
$ci = [Globalization.CultureInfo]::InvariantCulture
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force
$HouseDir = (Resolve-Path -LiteralPath $HouseDir).Path
$data = Join-Path $HouseDir 'data'
$lp = Join-Path $data 'listing.json'
if (-not (Test-Path -LiteralPath $lp)) { throw "listing.json not found: $lp" }
$L = Read-HrJson $lp
function Has($o, [string]$n) { return ($null -ne $o) -and ($o.PSObject.Properties.Name -contains $n) -and ($null -ne $o.$n) -and ("$($o.$n)" -ne '') }

$rows = New-Object Collections.ArrayList
function Invoke-Step([string]$name, [string]$file, [scriptblock]$body) {
    $t0 = Get-Date; $status = 'ok'; $note = ''
    $fp = Join-Path $data $file
    $before = if (Test-Path -LiteralPath $fp) { (Get-Item -LiteralPath $fp).LastWriteTime } else { $null }
    try { & $body | Out-Host } catch { $status = 'FAILED'; $note = $_.Exception.Message }
    $size = ''
    if (Test-Path -LiteralPath $fp) {
        $it = Get-Item -LiteralPath $fp
        $size = '{0:N1} KB' -f ($it.Length / 1KB)
        if ($status -eq 'ok' -and $before -and $it.LastWriteTime -le $before) { $status = 'STALE'; $note = 'output not rewritten' }
    } elseif ($status -eq 'ok') { $status = 'FAILED'; $note = 'no output file' }
    [void]$rows.Add([pscustomobject]@{ step = $name; status = $status; seconds = [int]((Get-Date) - $t0).TotalSeconds; output = $file; size = $size; note = $note })
}
function Skip-Step([string]$name, [string]$file, [string]$why) {
    [void]$rows.Add([pscustomobject]@{ step = $name; status = 'skipped'; seconds = 0; output = $file; size = ''; note = $why })
}

# ---- GPS: listing first; else resolve the address in RUIAN (address points, layer 1) ----
$lat = $null; $lon = $null; $addrText = ''
if (Has $L 'address') {
    $a = $L.address
    $addrText = (@((@($a.street, $a.house_no) | Where-Object { $_ }) -join ' '), $a.city_part, $a.city | Where-Object { $_ }) -join ', '
}
if ((Has $L 'gps') -and (Has $L.gps 'lat') -and (Has $L.gps 'lon')) { $lat = [double]$L.gps.lat; $lon = [double]$L.gps.lon }
elseif (Has $L 'address') {
    Write-Host "No GPS in listing.json; resolving address in RUIAN: $addrText"
    try {
        $a = $L.address
        $w = "nespravny IS NULL AND cislodomovni=$([int]$a.house_no)"
        if ($a.street) { $w += " AND adresa LIKE '%" + ([string]$a.street).Replace("'", "''") + "%'" }
        if ($a.city) { $w += " AND adresa LIKE '%" + ([string]$a.city).Replace("'", "''") + "%'" }
        $q = @{ f = 'json'; where = $w; outFields = 'kod,adresa'; returnGeometry = 'true'; outSR = '4326'; resultRecordCount = '5' }
        $r = Invoke-HrGet -Uri 'https://ags.cuzk.cz/arcgis/rest/services/RUIAN/MapServer/1/query' -Query $q
        $hit = @($r.features)
        if ($hit.Count -ge 1) { $lat = [double]$hit[0].geometry.y; $lon = [double]$hit[0].geometry.x; Write-Host "RUIAN address point: $lat, $lon ($($hit[0].attributes.adresa); $($hit.Count) hit(s))" }
    } catch { Write-Host "Address lookup failed: $($_.Exception.Message)" }
}
if ($null -eq $lat) { throw 'No GPS in listing.json and the address could not be resolved. Ask the user to confirm the address or GPS.' }
$latS = $lat.ToString($ci); $lonS = $lon.ToString($ci)

# ---- steps ----
Invoke-Step 'Get-Cadastre' 'cadastre.json' { & (Join-Path $PSScriptRoot 'Get-Cadastre.ps1') -Lat $lat -Lon $lon -OutDir $data -Address $addrText }
Invoke-Step 'Get-Hazards' 'hazards.json' { & (Join-Path $PSScriptRoot 'Get-Hazards.ps1') -Lat $lat -Lon $lon -OutDir $data }
Invoke-Step 'Get-MapData' 'mapdata.json' {
    $p = @{ Lat = $lat; Lon = $lon; OutDir = $data }
    if ($OverpassCacheDir) { $p.OverpassCacheDir = $OverpassCacheDir }
    & (Join-Path $PSScriptRoot 'Get-MapData.ps1') @p   # reads <data>\cadastre.json parcels (roles included)
}
Invoke-Step 'Get-AccessRoute' 'access.json' {
    $p = @{ Lat = $lat; Lon = $lon; OutDir = $data }
    if ($OverpassCacheDir) { $p.OverpassCache = (Join-Path $OverpassCacheDir 'access.osm.json') }
    & (Join-Path $PSScriptRoot 'Get-AccessRoute.ps1') @p
}
$area = $null; $price = $null; $mun = $null; $okr = $null
if (Has $L 'usable_m2') { $area = [double]$L.usable_m2 }
if (Has $L 'price_czk') { $price = [double]$L.price_czk }
if (Has $L 'address') { if (Has $L.address 'city') { $mun = [string]$L.address.city }; if (Has $L.address 'okres') { $okr = [string]$L.address.okres } }
$ptype = 'house'; if ((Has $L 'property_type') -and $L.property_type -eq 'flat') { $ptype = 'flat' }
if ($SkipComparables) { Skip-Step 'Get-Comparables' 'comps.json' '-SkipComparables' }
elseif (-not $area -or -not $price) { Skip-Step 'Get-Comparables' 'comps.json' 'price or usable_m2 missing in listing.json' }
elseif (-not $mun -or -not $okr) { Skip-Step 'Get-Comparables' 'comps.json' 'address.city or address.okres missing in listing.json' }
else {
    Invoke-Step 'Get-Comparables' 'comps.json' {
        & (Join-Path $PSScriptRoot 'Get-Comparables.ps1') -Municipality $mun -Okres $okr -PropertyType $ptype -SubjectAreaM2 $area -SubjectPriceCzk $price -OutDir $data
    }
}

Write-Host ''
Write-Host "Collectors for $HouseDir (GPS $latS, $lonS)"
$rows | Format-Table step, status, seconds, output, size, note -AutoSize | Out-String -Width 200 | Write-Host
if (@($rows | Where-Object { $_.status -in 'FAILED', 'STALE' }).Count -gt 0) { exit 1 }
exit 0