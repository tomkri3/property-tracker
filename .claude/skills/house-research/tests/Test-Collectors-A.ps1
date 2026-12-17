# Test-Collectors-A.ps1 - runs Get-Cadastre.ps1 and Get-Hazards.ps1 for two points and asserts key facts.
# Needs internet (public CUZK / CGS / VUV / MZCR services). Output goes to tests\out\fixture1|2.
# File is UTF-8 with BOM (Czech text in assertions).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$scripts = Join-Path $root 'scripts'
Import-Module (Join-Path $scripts 'lib\HouseResearch.psm1') -Force
$script:pass = 0; $script:fail = 0

function Assert-That([string]$Name, [bool]$Condition, [string]$Detail = '') {
    if ($Condition) { $script:pass++; Write-Host "  PASS  $Name" }
    else { $script:fail++; Write-Host "  FAIL  $Name  $Detail" -ForegroundColor Red }
}
function Run-Collectors([double]$lat, [double]$lon, [string]$dir) {
    foreach ($s in 'Get-Cadastre.ps1', 'Get-Hazards.ps1') {
        & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scripts $s) -Lat $lat -Lon $lon -OutDir $dir | Out-Host
    }
    return @{ c = (Read-HrJson (Join-Path $dir 'cadastre.json')); h = (Read-HrJson (Join-Path $dir 'hazards.json')) }
}
function Find-Parcel($c, [string]$number) { return @($c.parcels.data.items | Where-Object { $_.number -eq $number }) | Select-Object -First 1 }

# ---------------- Fixture 1: Ukázková 12, Vzorov - sample district ----------------
Write-Host "`n== Fixture 1 (50.0790, 14.4307) =="
$r = Run-Collectors 50.0790 14.4307 (Join-Path $PSScriptRoot 'out\fixture1')
$c = $r.c; $h = $r.h
foreach ($k in 'address_point', 'building', 'parcels', 'neighbours', 'mining', 'admin') { Assert-That "cadastre.$k status ok" ($c.$k.status -eq 'ok') $c.$k.error }
foreach ($k in 'undermined', 'mine_works', 'landslides', 'radon', 'flood', 'flash_flood', 'streams', 'noise', 'power_lines') { Assert-That "hazards.$k status ok" ($h.$k.status -eq 'ok') $h.$k.error }
Assert-That 'hazards.air is no-data' ($h.air.status -eq 'no-data')
Assert-That 'address text Ukázková 12' ($c.address_point.data.full_text -like 'Ukázková 12*')
Assert-That 'address within 5 m of input' ($c.address_point.data.distance_from_input_m -lt 5)
Assert-That 'k.u. code and name present' ([string]$c.admin.data.ku.name -ne '')
Assert-That 'obec and okres present' ([string]$c.admin.data.obec.name -ne '' -and [string]$c.admin.data.okres.name -ne '')
$b = $c.building.data
Assert-That 'building use = stavba pro rodinnou rekreaci' ($b.zpusob_vyuziti -eq 'stavba pro rodinnou rekreaci') $b.zpusob_vyuziti
Assert-That 'building completed 1970' ($b.dokonceni_rok -eq 1970) "$($b.dokonceni)"
Assert-That 'building built-up area 68 m2' ($b.zastavena_plocha_m2 -eq 68)
Assert-That 'sewer = zumpa, jimka, septik' ($b.kanalizace -like "*umpa, j$([char]0xED)mka, septik") $b.kanalizace
Assert-That 'building has footprint ring' (@($b.footprint_wgs84).Count -ge 4)
$expected = @{ '100/2' = 203; '100/3' = 168; '100/1' = 46; '101/2' = 58; '102' = 198; '103' = 2396; '104' = 6176 }
foreach ($n in $expected.Keys) {
    $p = Find-Parcel $c $n
    Assert-That "parcel $n present, $($expected[$n]) m2" ($p -and [int]$p.area_m2 -eq $expected[$n]) $(if ($p) { "area $($p.area_m2)" } else { 'missing' })
}
$hp = Find-Parcel $c '100/2'
Assert-That 'parcel 100/2 role = house, under building' ($hp -and $hp.role -eq 'house' -and $hp.under_building)
Assert-That 'parcel 100/3 role = candidate-own' ((Find-Parcel $c '100/3').role -eq 'candidate-own')
Assert-That 'parcel 104 role = forest' ((Find-Parcel $c '104').role -eq 'forest')
Assert-That 'parcel 101/2 role = stream' ((Find-Parcel $c '101/2').role -eq 'stream')
Assert-That 'parcel 100/2 has ISKN id 100000001' ($hp -and [int64]$hp.iskn_id -eq 100000001)
Assert-That 'parcels have geometry rings' (@($c.parcels.data.items | Where-Object { @($_.ring_wgs84).Count -ge 4 }).Count -eq $c.parcels.data.count)
Assert-That 'neighbour buildings found (>=2)' ($c.neighbours.data.count -ge 2)
Assert-That 'mining: inside DP and CHLU' ($c.mining.data.inside_dp -and $c.mining.data.inside_chlu)
Assert-That 'mining: DP list not empty' (@($c.mining.data.dobyvaci_prostor).Count -ge 1)
Assert-That 'undermined block reports inside flag' ($h.undermined.data.inside -eq $true) "id=$($h.undermined.data.id)"
Assert-That 'no designated flood zone within 600 m' (-not $h.flood.data.any_inside -and (($h.flood.data.q100.nearest_m -eq $null) -or ($h.flood.data.q100.nearest_m -gt 600)) -and (($h.flood.data.active_zone.nearest_m -eq $null) -or ($h.flood.data.active_zone.nearest_m -gt 600))) "q100 nearest $($h.flood.data.q100.nearest_m)"
Assert-That 'noise Lden 50 - 55 dB' ($h.noise.data.lden_band -eq '50 - 55 dB') $h.noise.data.lden_band
Assert-That 'radon 50k index 1' ($h.radon.data.map_50k.index -eq 1)
Assert-That 'stream within 100 m (registered watercourse)' ($h.streams.data.distance_m -lt 100) "$($h.streams.data.distance_m)"
Assert-That 'power line nearest within 200 m' ($h.power_lines.data.nearest.distance_m -lt 200)
Assert-That 'every block has query + at' ((@($c.PSObject.Properties | Where-Object { $_.Value -and $_.Value.PSObject.Properties['status'] } | Where-Object { -not $_.Value.query -or -not $_.Value.at }).Count) -eq 0)

# ---------------- Fixture 2: second run at the sample point, structural checks only ----------------
Write-Host "`n== Fixture 2 (same sample point; structural checks only) =="
$r = Run-Collectors 50.0790 14.4307 (Join-Path $PSScriptRoot 'out\fixture2')
$c = $r.c; $h = $r.h
Assert-That 'f2 address_point status ok' ($c.address_point.status -eq 'ok') $c.address_point.error
Assert-That 'f2 building found (status ok)' ($c.building.status -eq 'ok') $c.building.error
Assert-That 'f2 building type present' ($c.building.data.zpusob_vyuziti -eq "rodinn$([char]0xFD) d$([char]0x16F)m") $c.building.data.zpusob_vyuziti
Assert-That 'f2 parcels non-empty' (($c.parcels.status -eq 'ok') -and ($c.parcels.data.count -gt 0))
Assert-That 'f2 one house parcel' (@($c.parcels.data.items | Where-Object { $_.role -eq 'house' }).Count -eq 1)
Assert-That 'f2 admin okres present' ([string]$c.admin.data.okres.name -ne '') $c.admin.data.okres.name
Assert-That 'f2 mining block ok' ($c.mining.status -eq 'ok')
foreach ($k in 'undermined', 'mine_works', 'landslides', 'radon', 'flood', 'flash_flood', 'power_lines') { Assert-That "f2 hazards.$k status ok" ($h.$k.status -eq 'ok') $h.$k.error }
Assert-That 'f2 radon block has data' ($h.radon.data.map_50k -or $h.radon.data.map_500k)
Assert-That 'f2 hazards.json written without BOM' (([IO.File]::ReadAllBytes((Join-Path $PSScriptRoot 'out\fixture2\hazards.json'))[0]) -eq 0x7B)

Write-Host "`nResult: $($script:pass) passed, $($script:fail) failed"
if ($script:fail -gt 0) { exit 1 }
