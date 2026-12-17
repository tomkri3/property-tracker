# Get-Cadastre.ps1 - RUIAN (CUZK ArcGIS REST) facts for one GPS point: address point, building, parcels,
# neighbour buildings, mining areas, administrative units. Public service only.
# Windows PowerShell 5.1, ASCII only. Output: <OutDir>\cadastre.json (each block via New-HrResult).
# Endpoint details: references\sources.md
param(
    [Parameter(Mandatory)][double]$Lat,
    [Parameter(Mandatory)][double]$Lon,
    [Parameter(Mandatory)][string]$OutDir,
    [string]$Address
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force

$RUIAN = 'https://ags.cuzk.cz/arcgis/rest/services/RUIAN/MapServer'
$CGS_DP = 'https://mapy.geology.cz/arcgis/rest/services/Dulni_Dila/Udaje_o_uzemi/MapServer'
$script:Urls = New-Object System.Collections.ArrayList
$cosLat = [math]::Cos($Lat * [math]::PI / 180.0)
$ci = [Globalization.CultureInfo]::InvariantCulture

# ---------- helpers ----------
function ConvertTo-QS([hashtable]$q) {
    '?' + ((@($q.Keys) | ForEach-Object { [Uri]::EscapeDataString([string]$_) + '=' + [Uri]::EscapeDataString([string]$q[$_]) }) -join '&')
}

# Query a layer. $Geometry/$GeometryType default to the input point. Returns features (array, maybe empty).
function Invoke-Layer {
    param([string]$LayerUrl, [double]$Distance = 0, [string]$Where = '1=1', [string]$OutFields = '*', [switch]$Geom,
          [string]$Geometry, [string]$GeometryType = 'esriGeometryPoint', [switch]$NoSpatial)
    if (-not $Geometry) { $Geometry = [string]$Lon + ',' + [string]$Lat }
    $q = [ordered]@{ f = 'json'; where = $Where; geometry = $Geometry; geometryType = $GeometryType
        inSR = '4326'; outSR = '4326'; spatialRel = 'esriSpatialRelIntersects'; outFields = $OutFields
        returnGeometry = $(if ($Geom) { 'true' } else { 'false' }) }
    if ($NoSpatial) { foreach ($k in 'geometry', 'geometryType', 'inSR', 'spatialRel') { $q.Remove($k) } }
    elseif ($Distance -gt 0) { $q['distance'] = $Distance; $q['units'] = 'esriSRUnit_Meter' }
    if ($Geom) { $q['geometryPrecision'] = 7 }
    $url = $LayerUrl + '/query' + (ConvertTo-QS $q)
    [void]$script:Urls.Add($url)
    $r = Invoke-HrGet -Uri $url
    if ($r.PSObject.Properties['error'] -and $r.error) { throw "service error $($r.error.code): $($r.error.message)" }
    return @($r.features | Where-Object { $_ })
}

function Get-SegDist([double]$px, [double]$py, [double]$ax, [double]$ay, [double]$bx, [double]$by) {
    $dx = $bx - $ax; $dy = $by - $ay
    $l2 = $dx * $dx + $dy * $dy
    if ($l2 -eq 0) { return [math]::Sqrt(($px - $ax) * ($px - $ax) + ($py - $ay) * ($py - $ay)) }
    $t = (($px - $ax) * $dx + ($py - $ay) * $dy) / $l2
    if ($t -lt 0) { $t = 0 } elseif ($t -gt 1) { $t = 1 }
    $cx = $ax + $t * $dx; $cy = $ay + $t * $dy
    return [math]::Sqrt(($px - $cx) * ($px - $cx) + ($py - $cy) * ($py - $cy))
}

# WGS84 [lon,lat] ring -> array of local metre pairs around the input point
function ConvertTo-LocalRing($ring) {
    return @($ring | ForEach-Object { , @((([double]$_[0] - $Lon) * 111320.0 * $cosLat), (([double]$_[1] - $Lat) * 110574.0)) })
}

function Test-PointInRing([double]$x, [double]$y, $pts) {
    $inside = $false
    for ($i = 0; $i -lt $pts.Count - 1; $i++) {
        $a = $pts[$i]; $b = $pts[$i + 1]
        if ((($a[1] -gt $y) -ne ($b[1] -gt $y))) {
            $xint = $a[0] + ($y - $a[1]) * ($b[0] - $a[0]) / ($b[1] - $a[1])
            if ($xint -gt $x) { $inside = -not $inside }
        }
    }
    return $inside
}

# Minimum distance (m) from point to a local ring (0 if inside)
function Get-PointRingDist([double]$x, [double]$y, $pts) {
    if (Test-PointInRing $x $y $pts) { return 0.0 }
    $best = [double]::MaxValue
    for ($i = 0; $i -lt $pts.Count - 1; $i++) { $d = Get-SegDist $x $y $pts[$i][0] $pts[$i][1] $pts[$i + 1][0] $pts[$i + 1][1]; if ($d -lt $best) { $best = $d } }
    return $best
}

# Minimum distance between two local rings (0 if they overlap or one contains the other)
function Get-RingRingDist($a, $b) {
    $best = [double]::MaxValue
    foreach ($p in $a) { $d = Get-PointRingDist $p[0] $p[1] $b; if ($d -lt $best) { $best = $d }; if ($best -eq 0) { return 0.0 } }
    foreach ($p in $b) { $d = Get-PointRingDist $p[0] $p[1] $a; if ($d -lt $best) { $best = $d }; if ($best -eq 0) { return 0.0 } }
    return $best
}

function ConvertFrom-EpochMs($ms) {
    if ($null -eq $ms) { return $null }
    return [DateTimeOffset]::FromUnixTimeMilliseconds([int64]$ms).UtcDateTime.ToString('yyyy-MM-dd')
}

function Invoke-Block([string]$Name, [scriptblock]$Body) {
    $script:Urls.Clear()
    try {
        $r = & $Body
        $status = if ($r.status) { $r.status } else { 'ok' }
        $res = New-HrResult -Status $status -Query (@($script:Urls) -join ' | ') -Data $r.data -ErrorText $r.error
    } catch {
        $res = New-HrResult -Status 'failed' -Query (@($script:Urls) -join ' | ') -ErrorText $_.Exception.Message
    }
    Write-Host ("  {0,-12} {1}{2}" -f $Name, $res.status, $(if ($res.error) { '  (' + $res.error + ')' } else { '' }))
    return $res
}

# Code lists (coded-value domains) are read from the layer metadata, so labels are never hard-coded.
$script:Dom = @{}
function Get-DomainLabel([int]$layer, [string]$field, $code) {
    if ($null -eq $code) { return $null }
    $key = "$layer"
    if (-not $script:Dom.ContainsKey($key)) {
        $map = @{}
        try {
            $j = Invoke-HrGet -Uri "$RUIAN/$layer`?f=json"
            foreach ($f in $j.fields) { if ($f.domain -and $f.domain.codedValues) { $m = @{}; foreach ($c in $f.domain.codedValues) { $m[[string]$c.code] = $c.name }; $map[$f.name] = $m } }
        } catch { }
        $script:Dom[$key] = $map
    }
    $m = $script:Dom[$key][$field]
    if ($m -and $m.ContainsKey([string]$code)) { return $m[[string]$code] }
    return $null
}

$script:addr = $null; $script:bld = $null; $script:bldRing = $null
$out = [ordered]@{ point = [ordered]@{ lat = $Lat; lon = $Lon }; input_address = $Address; generated = (Get-Date).ToString('s') }
Write-Host "Get-Cadastre $Lat,$Lon"

# ---------- address point ----------
$out.address_point = Invoke-Block 'address' {
    $cand = @()
    foreach ($r in 60, 250) {
        $cand = @(Invoke-Layer "$RUIAN/1" $r "nespravny IS NULL" 'kod,cislodomovni,cisloorientacni,cisloorientacnipismeno,psc,stavebniobjekt,ulice,adresa' -Geom)
        if ($cand.Count -gt 0) { break }
    }
    if ($cand.Count -eq 0) { return @{ status = 'no-data'; data = $null; error = 'no RUIAN address point within 250 m' } }
    $best = $null; $bd = [double]::MaxValue
    foreach ($c in $cand) { $d = Get-HrDistance -Lat1 $Lat -Lon1 $Lon -Lat2 $c.geometry.y -Lon2 $c.geometry.x; if ($d -lt $bd) { $bd = $d; $best = $c } }
    $a = $best.attributes
    $street = $null
    if ($a.ulice) { $st = @(Invoke-Layer "$RUIAN/4" 0 "kod=$($a.ulice)" 'nazev' -NoSpatial); if ($st.Count) { $street = $st[0].attributes.nazev } }
    $script:addr = $best
    $co = if ($null -ne $a.cisloorientacni) { [string]$a.cisloorientacni + $a.cisloorientacnipismeno } else { $null }
    # address text format: "<street> <cp>/<co>, <cast obce>, <psc> <obec>"
    $parts = @(([string]$a.adresa).Split(','))
    $obec = if ($parts.Count -ge 2) { ($parts[$parts.Count - 1].Trim() -replace '^\d+\s*', '') } else { $null }
    $part = if ($parts.Count -ge 3) { $parts[1].Trim() } else { $null }
    return @{ data = [ordered]@{ kod = $a.kod; full_text = $a.adresa; cislo_domovni = $a.cislodomovni; cislo_orientacni = $co
            street = $street; psc = $a.psc; obec = $obec; cast_obce = $part; stavebni_objekt_kod = $a.stavebniobjekt
            lat = [math]::Round($best.geometry.y, 7); lon = [math]::Round($best.geometry.x, 7); distance_from_input_m = $bd
            candidates_in_radius = $cand.Count } }
}

# ---------- building ----------
$out.building = Invoke-Block 'building' {
    $flds = 'kod,cisladomovni,identifikacniparcela,typstavebnihoobjektukod,zpusobvyuzitikod,castobce,dokonceni,druhkonstrukcekod,obestavenyprostor,pocetbytu,pocetpodlazi,podlahovaplocha,pripojenikanalizacekod,pripojeniplynkod,pripojenivodovodkod,vybavenivytahemkod,zastavenaplocha,zpusobvytapenikod,isknbudovaid'
    $feat = $null; $how = ''
    if ($script:addr -and $script:addr.attributes.stavebniobjekt) {
        $f = @(Invoke-Layer "$RUIAN/3" 0 "kod=$($script:addr.attributes.stavebniobjekt)" $flds -Geom -NoSpatial)
        if ($f.Count) { $feat = $f[0]; $how = 'address-point' }
    }
    if (-not $feat) {
        $f = @(Invoke-Layer "$RUIAN/3" 25 '1=1' $flds -Geom)
        $bd = [double]::MaxValue
        foreach ($c in $f) { $lr = ConvertTo-LocalRing $c.geometry.rings[0]; $d = Get-PointRingDist 0 0 $lr; if ($d -lt $bd) { $bd = $d; $feat = $c } }
        if ($feat) { $how = 'nearest-building-within-25m' }
    }
    if (-not $feat) { return @{ status = 'no-data'; data = $null; error = 'no RUIAN building found for the point' } }
    $a = $feat.attributes
    $script:bld = $feat
    $script:bldRing = ConvertTo-LocalRing $feat.geometry.rings[0]
    $done = ConvertFrom-EpochMs $a.dokonceni
    $typ = Get-DomainLabel 3 'typstavebnihoobjektukod' $a.typstavebnihoobjektukod
    $cast = $null
    if ($a.castobce) { $c = @(Invoke-Layer "$RUIAN/11" 0 "kod=$($a.castobce)" 'kod,nazev' -NoSpatial); if ($c.Count) { $cast = $c[0].attributes.nazev } }
    $num = if ($a.typstavebnihoobjektukod -eq 2) { 'c.ev.' } else { 'c.p.' }
    $d = [ordered]@{ kod = $a.kod; matched_by = $how; cislo_domovni = $a.cisladomovni; cislo_type = $num
        druh_stavby = $typ; druh_stavby_kod = $a.typstavebnihoobjektukod
        zpusob_vyuziti = (Get-DomainLabel 3 'zpusobvyuzitikod' $a.zpusobvyuzitikod); zpusob_vyuziti_kod = $a.zpusobvyuzitikod
        dokonceni = $done; dokonceni_rok = $(if ($done) { [int]$done.Substring(0, 4) } else { $null })
        zastavena_plocha_m2 = $a.zastavenaplocha; obestaveny_prostor_m3 = $a.obestavenyprostor; podlahova_plocha_m2 = $a.podlahovaplocha
        pocet_podlazi = $a.pocetpodlazi; pocet_bytu = $a.pocetbytu
        druh_konstrukce = (Get-DomainLabel 3 'druhkonstrukcekod' $a.druhkonstrukcekod)
        kanalizace = (Get-DomainLabel 3 'pripojenikanalizacekod' $a.pripojenikanalizacekod)
        vodovod = (Get-DomainLabel 3 'pripojenivodovodkod' $a.pripojenivodovodkod)
        plyn = (Get-DomainLabel 3 'pripojeniplynkod' $a.pripojeniplynkod)
        zpusob_vytapeni = (Get-DomainLabel 3 'zpusobvytapenikod' $a.zpusobvytapenikod)
        vytah = (Get-DomainLabel 3 'vybavenivytahemkod' $a.vybavenivytahemkod)
        cast_obce = $cast; identifikacni_parcela_id = $a.identifikacniparcela; iskn_budova_id = $a.isknbudovaid
        centroid_distance_from_input_m = $null
        footprint_wgs84 = @($feat.geometry.rings[0] | ForEach-Object { , @([math]::Round($_[0], 7), [math]::Round($_[1], 7)) }) }
    $d.centroid_distance_from_input_m = [math]::Round((Get-PointRingDist 0 0 $script:bldRing), 1)
    return @{ data = $d }
}

# ---------- parcels ----------
$out.parcels = Invoke-Block 'parcels' {
    if (-not $script:bld) { return @{ status = 'no-data'; data = $null; error = 'no building, so no building-centred parcel search' } }
    $ring = $script:bld.geometry.rings[0]
    $poly = '{"rings":[[' + ((@($ring | ForEach-Object { '[' + ([double]$_[0]).ToString('R', $ci) + ',' + ([double]$_[1]).ToString('R', $ci) + ']' })) -join ',') + ']],"spatialReference":{"wkid":4326}}'
    $flds = 'id,kmenovecislo,poddelenicisla,cisloparcely,druhcislovanikod,vymeraparcely,druhpozemkukod,zpusobyvyuzitipozemku,katastralniuzemi'
    $feats = @(Invoke-Layer "$RUIAN/5" 30 "nespravny IS NULL" $flds -Geom -Geometry $poly -GeometryType 'esriGeometryPolygon')
    if ($feats.Count -eq 0) { return @{ status = 'no-data'; data = $null; error = 'no parcels within 30 m of the building' } }
    $houseId = [double]$script:bld.attributes.identifikacniparcela
    $rows = @()
    foreach ($f in $feats) { $rows += , @($f, (ConvertTo-LocalRing $f.geometry.rings[0])) }
    $houseRing = $null
    foreach ($r in $rows) { if ([double]$r[0].attributes.id -eq $houseId) { $houseRing = $r[1] } }
    $list = @()
    foreach ($r in $rows) {
        $f = $r[0]; $lr = $r[1]; $a = $f.attributes
        $isHouse = ([double]$a.id -eq $houseId)
        $dB = if ($isHouse) { 0.0 } else { [math]::Round((Get-RingRingDist $script:bldRing $lr), 1) }
        $dH = if ($isHouse) { 0.0 } elseif ($houseRing) { [math]::Round((Get-RingRingDist $houseRing $lr), 1) } else { $null }
        $druh = Get-DomainLabel 5 'druhpozemkukod' $a.druhpozemkukod
        $vyu = Get-DomainLabel 5 'zpusobyvyuzitipozemku' $a.zpusobyvyuzitipozemku
        $dk = [int]$a.druhpozemkukod; $vk = if ($null -ne $a.zpusobyvyuzitipozemku) { [int]$a.zpusobyvyuzitipozemku } else { 0 }
        $touchHouse = ($null -ne $dH -and $dH -le 0.5)
        $role = 'neighbour'; $why = 'other plot nearby'
        if ($isHouse) { $role = 'house'; $why = 'carries the building (identifikacni parcela)' }
        elseif ($dk -eq 11 -or $vk -eq 7 -or $vk -eq 8) { $role = 'stream'; $why = 'water plot / watercourse bed' }
        elseif ($dk -eq 10) { $role = 'forest'; $why = 'forest land' }
        elseif ($vk -in 14, 15, 16, 17, 18) { $role = 'road'; $why = 'road / traffic area' }
        elseif ($touchHouse -and $dk -in 2, 5, 6, 7, 8, 14) { $role = 'candidate-own'; $why = 'touches the house parcel; ownership NOT known (check LV)' }
        $kmen = $a.kmenovecislo; $pod = $a.poddelenicisla
        $list += [ordered]@{ iskn_id = [int64]$a.id; number = $a.cisloparcely; kmenove = $kmen; poddeleni = $pod
            numbering = (Get-DomainLabel 5 'druhcislovanikod' $a.druhcislovanikod)
            area_m2 = $a.vymeraparcely; druh_pozemku = $druh; druh_pozemku_kod = $a.druhpozemkukod
            zpusob_vyuziti = $vyu; zpusob_vyuziti_kod = $a.zpusobyvyuzitipozemku
            role = $role; role_reason = $why; under_building = $isHouse
            touches_building = ((-not $isHouse) -and $dB -le 0.5); touches_house_parcel = ($touchHouse -and -not $isHouse)
            distance_to_building_m = $dB; distance_to_house_parcel_m = $dH
            ring_wgs84 = @($f.geometry.rings[0] | ForEach-Object { , @([math]::Round($_[0], 7), [math]::Round($_[1], 7)) }) }
    }
    $list = @($list | Sort-Object { $_.distance_to_building_m }, { $_.iskn_id })
    $ku = $feats[0].attributes.katastralniuzemi
    $hp = @($list | Where-Object { $_.under_building })
    return @{ data = [ordered]@{ search = 'parcels within 30 m of the building outline'; count = $list.Count
            house_parcel = $(if ($hp.Count) { $hp[0].number } else { $null }); katastralni_uzemi_kod = $ku
            note = 'role is a guess from geometry and land type only; candidate-own does not mean owned (ownership needs the LV)'
            items = $list } }
}

# ---------- neighbour buildings ----------
$out.neighbours = Invoke-Block 'neighbours' {
    $flds = 'kod,cisladomovni,typstavebnihoobjektukod,zpusobvyuzitikod,dokonceni,zastavenaplocha,pocetpodlazi'
    $feats = @(Invoke-Layer "$RUIAN/3" 60 "nespravny IS NULL" $flds -Geom)
    $ownKod = if ($script:bld) { $script:bld.attributes.kod } else { 0 }
    $adr = @{}
    foreach ($a in @(Invoke-Layer "$RUIAN/1" 80 "nespravny IS NULL" 'stavebniobjekt,adresa')) { if ($a.attributes.stavebniobjekt) { $adr[[string]$a.attributes.stavebniobjekt] = $a.attributes.adresa } }
    $list = @()
    foreach ($f in $feats) {
        $a = $f.attributes
        if ($a.kod -eq $ownKod) { continue }
        $lr = ConvertTo-LocalRing $f.geometry.rings[0]
        $done = ConvertFrom-EpochMs $a.dokonceni
        $list += [ordered]@{ kod = $a.kod; address = $adr[[string]$a.kod]; cislo_domovni = $a.cisladomovni
            druh_stavby = (Get-DomainLabel 3 'zpusobvyuzitikod' $a.zpusobvyuzitikod); typ = (Get-DomainLabel 3 'typstavebnihoobjektukod' $a.typstavebnihoobjektukod)
            dokonceni = $done; zastavena_plocha_m2 = $a.zastavenaplocha; pocet_podlazi = $a.pocetpodlazi
            distance_m = [math]::Round((Get-PointRingDist 0 0 $lr), 1)
            footprint_wgs84 = @($f.geometry.rings[0] | ForEach-Object { , @([math]::Round($_[0], 7), [math]::Round($_[1], 7)) }) }
    }
    $list = @($list | Sort-Object { $_.distance_m })
    return @{ status = $(if ($list.Count) { 'ok' } else { 'no-data' }); data = [ordered]@{ radius_m = 60; count = $list.Count; items = $list } }
}

# ---------- mining areas (DP, CHLU) ----------
$out.mining = Invoke-Block 'mining' {
    $fl = 'kod,externiid,nazev,cislo,nerost,skupinanerostukod,odkaz,datumvzniku'
    $dp = @(Invoke-Layer "$RUIAN/22" 0 "nespravny IS NULL" $fl)
    $ch = @(Invoke-Layer "$RUIAN/24" 0 "nespravny IS NULL" $fl)
    # enrichment with CGS layers (organisation, status of use) - optional
    $cg = @()
    foreach ($l in 14, 15) { try { $cg += @(Invoke-Layer "$CGS_DP/$l" 0 '1=1' 'klic,nazev_dp,surovina,stav_vyuz,organizace,ico') } catch { } }
    $dpo = @(); foreach ($f in $dp) { $a = $f.attributes
        $m = @($cg | Where-Object { $_.attributes.nazev_dp -eq $a.nazev }) | Select-Object -First 1
        $dpo += [ordered]@{ id = $a.cislo; name = $a.nazev; organisation = $(if ($m) { $m.attributes.organizace } else { $null }); mineral = $a.nerost
            status = $(if ($m) { $m.attributes.stav_vyuz } else { $null }); register_link = $a.odkaz; ruian_kod = $a.kod } }
    $cho = @(); foreach ($f in $ch) { $a = $f.attributes
        $cho += [ordered]@{ id = $a.cislo; name = $a.nazev; organisation = $null; mineral = $a.nerost; status = 'protected deposit area (CHLU)'; ruian_kod = $a.kod } }
    $d = [ordered]@{ dobyvaci_prostor = $dpo; chranena_loziskova_uzemi = $cho; inside_dp = ($dpo.Count -gt 0); inside_chlu = ($cho.Count -gt 0) }
    return @{ data = $d }
}

# ---------- administrative units ----------
$out.admin = Invoke-Block 'admin' {
    $d = [ordered]@{ ku = $null; obec = $null; okres = $null; kraj = $null; cast_obce = $null }
    $k = @(Invoke-Layer "$RUIAN/7" 0 '1=1' 'kod,nazev,obec')
    if ($k.Count) { $d.ku = [ordered]@{ name = $k[0].attributes.nazev; code = $k[0].attributes.kod } }
    $o = @(Invoke-Layer "$RUIAN/12" 0 '1=1' 'kod,nazev,okres')
    if ($o.Count) { $d.obec = [ordered]@{ name = $o[0].attributes.nazev; code = $o[0].attributes.kod } }
    $ok = @(Invoke-Layer "$RUIAN/15" 0 '1=1' 'kod,nazev,vusc')
    if ($ok.Count) { $d.okres = [ordered]@{ name = $ok[0].attributes.nazev; code = $ok[0].attributes.kod } }
    $kr = @(Invoke-Layer "$RUIAN/17" 0 '1=1' 'kod,nazev')
    if ($kr.Count) { $d.kraj = [ordered]@{ name = $kr[0].attributes.nazev; code = $kr[0].attributes.kod } }
    if ($script:bld -and $script:bld.attributes.castobce) {
        $c = @(Invoke-Layer "$RUIAN/11" 0 "kod=$($script:bld.attributes.castobce)" 'kod,nazev' -NoSpatial)
        if ($c.Count) { $d.cast_obce = [ordered]@{ name = $c[0].attributes.nazev; code = $c[0].attributes.kod } }
    }
    if (-not $d.ku -and -not $d.obec) { return @{ status = 'no-data'; data = $d; error = 'point is outside every RUIAN polygon (abroad?)' } }
    return @{ data = $d }
}

Write-HrJson -Object $out -Path (Join-Path $OutDir 'cadastre.json') -Depth 30
Write-Host "Wrote $(Join-Path $OutDir 'cadastre.json')"
