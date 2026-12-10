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

# ---------------- Fixture 1: Pod Svahem 287/7, Havirov - Dolni Sucha ----------------
Write-Host "`n== Fixture 1 (49.7987165, 18.4243942) =="
$r = Run-Collectors 49.7987165 18.4243942 (Join-Path $PSScriptRoot 'out\fixture1')
$c = $r.c; $h = $r.h
foreach ($k in 'address_point', 'building', 'parcels', 'neighbours', 'mining', 'admin') { Assert-That "cadastre.$k status ok" ($c.$k.status -eq 'ok') $c.$k.error }
foreach ($k in 'undermined', 'mine_works', 'landslides', 'radon', 'flood', 'flash_flood', 'streams', 'noise', 'power_lines') { Assert-That "hazards.$k status ok" ($h.$k.status -eq 'ok') $h.$k.error }
Assert-That 'hazards.air is no-data' ($h.air.status -eq 'no-data')
Assert-That 'address text Pod Svahem 287/7' ($c.address_point.data.full_text -like 'Pod Svahem 287/7*')
Assert-That 'address within 5 m of input' ($c.address_point.data.distance_from_input_m -lt 5)
Assert-That 'k.u. Dolni Susa 637777' (($c.admin.data.ku.code -eq 637777) -and ($c.admin.data.ku.name -eq "Doln$([char]0xED) Such$([char]0xE1)"))
Assert-That 'obec Havirov, okres Karvina' (($c.admin.data.obec.name -eq "Hav$([char]0xED)$([char]0x159)ov") -and ($c.admin.data.okres.name -eq "Karvin$([char]0xE1)"))
$b = $c.building.data
Assert-That 'building use = stavba pro rodinnou rekreaci' ($b.zpusob_vyuziti -eq 'stavba pro rodinnou rekreaci') $b.zpusob_vyuziti
Assert-That 'building completed 1970' ($b.dokonceni_rok -eq 1970) "$($b.dokonceni)"
Assert-That 'building built-up area 68 m2' ($b.zastavena_plocha_m2 -eq 68)
Assert-That 'sewer = zumpa, jimka, septik' ($b.kanalizace -like "*umpa, j$([char]0xED)mka, septik") $b.kanalizace
Assert-That 'building has footprint ring' (@($b.footprint_wgs84).Count -ge 4)
$expected = @{ '2613/2' = 203; '2613/3' = 168; '2613/1' = 46; '2614/2' = 58; '2620' = 198; '2649' = 2396; '2587' = 6176 }
foreach ($n in $expected.Keys) {
    $p = Find-Parcel $c $n
    Assert-That "parcel $n present, $($expected[$n]) m2" ($p -and [int]$p.area_m2 -eq $expected[$n]) $(if ($p) { "area $($p.area_m2)" } else { 'missing' })
}
$hp = Find-Parcel $c '2613/2'
Assert-That 'parcel 2613/2 role = house, under building' ($hp -and $hp.role -eq 'house' -and $hp.under_building)
Assert-That 'parcel 2613/3 role = candidate-own' ((Find-Parcel $c '2613/3').role -eq 'candidate-own')
Assert-That 'parcel 2587 role = forest' ((Find-Parcel $c '2587').role -eq 'forest')
Assert-That 'parcel 2614/2 role = stream' ((Find-Parcel $c '2614/2').role -eq 'stream')
Assert-That 'parcel 2613/2 has ISKN id 783247833' ($hp -and [int64]$hp.iskn_id -eq 783247833)
Assert-That 'parcels have geometry rings' (@($c.parcels.data.items | Where-Object { @($_.ring_wgs84).Count -ge 4 }).Count -eq $c.parcels.data.count)
Assert-That 'neighbour buildings found (>=2)' ($c.neighbours.data.count -ge 2)
Assert-That 'mining: inside DP and CHLU' ($c.mining.data.inside_dp -and $c.mining.data.inside_chlu)
Assert-That 'mining: DP name Dolni Sucha' (@($c.mining.data.dobyvaci_prostor | Where-Object { $_.name -eq "Doln$([char]0xED) Such$([char]0xE1)" }).Count -eq 1)
Assert-That 'undermined inside, id 4575' (($h.undermined.data.inside -eq $true) -and ($h.undermined.data.id -eq 4575)) "id=$($h.undermined.data.id)"
Assert-That 'no designated flood zone within 600 m' (-not $h.flood.data.any_inside -and (($h.flood.data.q100.nearest_m -eq $null) -or ($h.flood.data.q100.nearest_m -gt 600)) -and (($h.flood.data.active_zone.nearest_m -eq $null) -or ($h.flood.data.active_zone.nearest_m -gt 600))) "q100 nearest $($h.flood.data.q100.nearest_m)"
Assert-That 'noise Lden 50 - 55 dB' ($h.noise.data.lden_band -eq '50 - 55 dB') $h.noise.data.lden_band
Assert-That 'radon 50k index 1' ($h.radon.data.map_50k.index -eq 1)
Assert-That 'stream within 100 m (registered watercourse)' ($h.streams.data.distance_m -lt 100) "$($h.streams.data.distance_m)"
Assert-That 'power line nearest within 200 m' ($h.power_lines.data.nearest.distance_m -lt 200)
Assert-That 'every block has query + at' ((@($c.PSObject.Properties | Where-Object { $_.Value -and $_.Value.PSObject.Properties['status'] } | Where-Object { -not $_.Value.query -or -not $_.Value.at }).Count) -eq 0)

# ---------------- Fixture 2: family house in Opava (non-mining), structural checks only ----------------
Write-Host "`n== Fixture 2 (49.9169394, 17.9089917; Opava - Kylesovice) =="
$r = Run-Collectors 49.9169394 17.9089917 (Join-Path $PSScriptRoot 'out\fixture2')
$c = $r.c; $h = $r.h
Assert-That 'f2 address_point status ok' ($c.address_point.status -eq 'ok') $c.address_point.error
Assert-That 'f2 building found (status ok)' ($c.building.status -eq 'ok') $c.building.error
Assert-That 'f2 building is a rodinny dum' ($c.building.data.zpusob_vyuziti -eq "rodinn$([char]0xFD) d$([char]0x16F)m") $c.building.data.zpusob_vyuziti
Assert-That 'f2 parcels non-empty' (($c.parcels.status -eq 'ok') -and ($c.parcels.data.count -gt 0))
Assert-That 'f2 one house parcel' (@($c.parcels.data.items | Where-Object { $_.role -eq 'house' }).Count -eq 1)
Assert-That 'f2 admin okres Opava' ($c.admin.data.okres.name -eq 'Opava') $c.admin.data.okres.name
Assert-That 'f2 mining block ok' ($c.mining.status -eq 'ok')
foreach ($k in 'undermined', 'mine_works', 'landslides', 'radon', 'flood', 'flash_flood', 'power_lines') { Assert-That "f2 hazards.$k status ok" ($h.$k.status -eq 'ok') $h.$k.error }
Assert-That 'f2 radon block has data' ($h.radon.data.map_50k -or $h.radon.data.map_500k)
Assert-That 'f2 hazards.json written without BOM' (([IO.File]::ReadAllBytes((Join-Path $PSScriptRoot 'out\fixture2\hazards.json'))[0]) -eq 0x7B)

Write-Host "`nResult: $($script:pass) passed, $($script:fail) failed"
if ($script:fail -gt 0) { exit 1 }
