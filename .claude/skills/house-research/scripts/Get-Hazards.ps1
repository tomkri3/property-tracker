# Get-Hazards.ps1 - natural / technical hazards for one GPS point (public Czech services only).
# Windows PowerShell 5.1, ASCII only. Output: <OutDir>\hazards.json (each block via New-HrResult).
# Endpoint details: references\sources.md
param(
    [Parameter(Mandatory)][double]$Lat,
    [Parameter(Mandatory)][double]$Lon,
    [Parameter(Mandatory)][string]$OutDir
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force

$GEO  = 'https://mapy.geology.cz/arcgis/rest/services'
$VUV  = 'https://ags.vuv.cz/arcgis/rest/services'
$AGRI = 'https://agrigis.gov.cz/public/rest/services/ISVS_Voda/sprava_vodnich_toku/MapServer/6'
$ZAB  = 'https://ags.cuzk.cz/arcgis/rest/services/ZABAGED_POLOHOPIS/MapServer'
$NOISE = 'https://geoportal.mzcr.cz/server/rest/services/SHM2022'
$script:Urls = New-Object System.Collections.ArrayList
$cosLat = [math]::Cos($Lat * [math]::PI / 180.0)

# ---------- helpers ----------
function ConvertTo-QS([hashtable]$q) {
    '?' + ((@($q.Keys) | ForEach-Object { [Uri]::EscapeDataString([string]$_) + '=' + [Uri]::EscapeDataString([string]$q[$_]) }) -join '&')
}

# Layer query around the point. -Distance 0 = point-in-polygon only.
function Invoke-Layer {
    param([string]$LayerUrl, [double]$Distance = 0, [string]$Where = '1=1', [string]$OutFields = '*', [switch]$Geom)
    $q = [ordered]@{ f = 'json'; where = $Where; geometry = ([string]$Lon + ',' + [string]$Lat); geometryType = 'esriGeometryPoint'
        inSR = '4326'; outSR = '4326'; spatialRel = 'esriSpatialRelIntersects'; outFields = $OutFields
        returnGeometry = $(if ($Geom) { 'true' } else { 'false' }) }
    if ($Distance -gt 0) { $q['distance'] = $Distance; $q['units'] = 'esriSRUnit_Meter' }
    if ($Geom) { $q['geometryPrecision'] = 6; $q['maxAllowableOffset'] = 0.00002 }
    $url = $LayerUrl + '/query' + (ConvertTo-QS $q)
    [void]$script:Urls.Add($url)
    $r = Invoke-HrGet -Uri $url
    if ($r.PSObject.Properties['error'] -and $r.error) { throw "service error $($r.error.code): $($r.error.message)" }
    return @($r.features)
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

# Metres from the input point to an Esri geometry (WGS84). Polygons: 0 when inside.
function Get-GeomDistance($g) {
    $best = [double]::MaxValue
    $loc = { param($pt) @((($pt[0] - $Lon) * 111320.0 * $cosLat), (($pt[1] - $Lat) * 110574.0)) }
    if ($g.PSObject.Properties['x'] -and $null -ne $g.x) {
        $p = & $loc @($g.x, $g.y); return [math]::Round([math]::Sqrt($p[0] * $p[0] + $p[1] * $p[1]), 1)
    }
    $parts = $null; $isPoly = $false
    if ($g.PSObject.Properties['rings']) { $parts = $g.rings; $isPoly = $true }
    elseif ($g.PSObject.Properties['paths']) { $parts = $g.paths }
    elseif ($g.PSObject.Properties['points']) {
        foreach ($pt in $g.points) { $p = & $loc $pt; $d = [math]::Sqrt($p[0] * $p[0] + $p[1] * $p[1]); if ($d -lt $best) { $best = $d } }
        return [math]::Round($best, 1)
    }
    $inside = $false
    foreach ($part in $parts) {
        $pts = @($part | ForEach-Object { , (& $loc $_) })
        for ($i = 0; $i -lt $pts.Count - 1; $i++) {
            $a = $pts[$i]; $b = $pts[$i + 1]
            $d = Get-SegDist 0 0 $a[0] $a[1] $b[0] $b[1]
            if ($d -lt $best) { $best = $d }
            if ($isPoly -and (($a[1] -gt 0) -ne ($b[1] -gt 0))) {
                $xint = $a[0] + (0 - $a[1]) * ($b[0] - $a[0]) / ($b[1] - $a[1])
                if ($xint -gt 0) { $inside = -not $inside }
            }
        }
    }
    if ($inside) { return 0.0 }
    return [math]::Round($best, 1)
}

# Nearest feature of a query (with geometry): returns @{count; nearest; distance_m}
function Get-Nearest($features) {
    $feats = @($features | Where-Object { $_ })
    $nearest = $null; $nd = [double]::MaxValue
    foreach ($f in $feats) {
        $d = Get-GeomDistance $f.geometry
        if ($d -lt $nd) { $nd = $d; $nearest = $f }
    }
    return @{ count = $feats.Count; nearest = $nearest; distance_m = $(if ($nearest) { $nd } else { $null }) }
}

function Get-Attr($feature, [string[]]$names) {
    $o = [ordered]@{}
    foreach ($n in $names) { $o[$n] = $feature.attributes.$n }
    return $o
}

# Runs a scriptblock that returns @{ status; data; error } and wraps it. Never throws.
function Invoke-Block([string]$Name, [scriptblock]$Body) {
    $script:Urls.Clear()
    try {
        $r = & $Body
        $status = if ($r.status) { $r.status } else { 'ok' }
        $res = New-HrResult -Status $status -Query (@($script:Urls) -join ' | ') -Data $r.data -ErrorText $r.error
    } catch {
        $res = New-HrResult -Status 'failed' -Query (@($script:Urls) -join ' | ') -ErrorText $_.Exception.Message
    }
    Write-Host ("  {0,-14} {1}{2}" -f $Name, $res.status, $(if ($res.error) { '  (' + $res.error + ')' } else { '' }))
    return $res
}

$pt = [ordered]@{ lat = $Lat; lon = $Lon }
$out = [ordered]@{ point = $pt; generated = (Get-Date).ToString('s') }
Write-Host "Get-Hazards $Lat,$Lon"

# ---------- undermined area ----------
$out.undermined = Invoke-Block 'undermined' {
    $url = "$GEO/Dulni_Dila/poddolovana_uzemi/MapServer/1"
    $hit = @(Invoke-Layer $url 0)
    $flds = 'id_sur_pod', 'nazev', 'surovina', 'stari', 'projevy', 'rozsah', 'presnost', 'dokument', 'verohodno', 'signatury', 'rok'
    if ($hit.Count -gt 0) {
        $d = Get-Attr $hit[0] $flds
        return @{ data = [ordered]@{ inside = $true; id = $d.id_sur_pod; name = $d.nazev; mineral = $d.surovina; period = $d.stari
                manifestations = $d.projevy; extent = $d.rozsah; accuracy = $d.presnost; documentation = $d.dokument; reliability = $d.verohodno
                signature = $d.signatury; record_year = $d.rok; count_inside = $hit.Count; nearest_m = 0 } }
    }
    $near = Get-Nearest (Invoke-Layer $url 1000 '1=1' ($flds -join ',') -Geom)
    $nd = $null
    if ($near.nearest) { $nd = [ordered]@{ id = $near.nearest.attributes.id_sur_pod; name = $near.nearest.attributes.nazev; mineral = $near.nearest.attributes.surovina } }
    return @{ data = [ordered]@{ inside = $false; nearest_m = $near.distance_m; nearest = $nd; search_radius_m = 1000 } }
}

# ---------- old mine workings ----------
$out.mine_works = Invoke-Block 'mine_works' {
    $sets = @(@('dulni_dila', "$GEO/Dulni_Dila/dulni_dila/MapServer/0"), @('oznamena_dulni_dila', "$GEO/Dulni_Dila/Oznamena_dulni_dila/MapServer/0"))
    $all = @(); $count = 0; $nearest = $null; $nd = [double]::MaxValue; $perLayer = [ordered]@{}
    foreach ($s in $sets) {
        $n = Get-Nearest (Invoke-Layer $s[1] 1000 '1=1' 'nazev_dila,kategorie_dila,druh_dila,surovina,hloubka_delka_dila,ukonceni_provozu,katastr_nazev' -Geom)
        $perLayer[$s[0]] = $n.count; $count += $n.count
        if ($n.nearest -and $n.distance_m -lt $nd) { $nd = $n.distance_m; $nearest = $n.nearest }
    }
    $nr = $null
    if ($nearest) { $a = $nearest.attributes
        $nr = [ordered]@{ name = $a.nazev_dila; category = $a.kategorie_dila; type = $a.druh_dila; mineral = $a.surovina; depth_length = $a.hloubka_delka_dila; closed = $a.ukonceni_provozu; cadastre = $a.katastr_nazev; distance_m = $nd } }
    return @{ data = [ordered]@{ radius_m = 1000; count = $count; per_layer = $perLayer; nearest = $nr } }
}

# ---------- landslides ----------
$out.landslides = Invoke-Block 'landslides' {
    $sets = @(
        @('sesuvy_point', "$GEO/Geohazardy/sesuvy_Geofond/MapServer/0", 'klic_ses,lokalita,klas,sakt,stav'),
        @('sesuvy_area', "$GEO/Geohazardy/sesuvy_Geofond/MapServer/1", 'klic_ses,lokalita,klas,sakt,stav'),
        @('deformace_point', "$GEO/Geohazardy/svahove_nestability/MapServer/0", 'nazev,aktivita,skupina,podskupina'),
        @('deformace_area', "$GEO/Geohazardy/svahove_nestability/MapServer/1", 'nazev,aktivita,skupina,podskupina'))
    $count = 0; $nearest = $null; $nd = [double]::MaxValue; $per = [ordered]@{}; $nl = ''
    foreach ($s in $sets) {
        $n = Get-Nearest (Invoke-Layer $s[1] 1000 '1=1' $s[2] -Geom)
        $per[$s[0]] = $n.count; $count += $n.count
        if ($n.nearest -and $n.distance_m -lt $nd) { $nd = $n.distance_m; $nearest = $n.nearest; $nl = $s[0] }
    }
    $nr = $null
    if ($nearest) { $nr = [ordered]@{ layer = $nl; attributes = $nearest.attributes; distance_m = $nd } }
    return @{ data = [ordered]@{ radius_m = 1000; count = $count; per_layer = $per; nearest = $nr } }
}

$out.landslide_susceptibility = Invoke-Block 'susceptibility' {
    $hit = @(Invoke-Layer "$GEO/Geohazardy/sesuvna_nachylnost/MapServer/0" 0 '1=1' 'struktura')
    if ($hit.Count -eq 0) { return @{ status = 'no-data'; data = $null; error = 'point not covered by the susceptibility map' } }
    $t = [string]$hit[0].attributes.struktura
    $cls = 'unknown'
    if ($t -match 'n.zk') { $cls = 'low' } elseif ($t -match 'st.ed') { $cls = 'medium' } elseif ($t -match 'vysok') { $cls = 'high' }
    return @{ data = [ordered]@{ class = $cls; text = $t } }
}

# ---------- radon ----------
$out.radon = Invoke-Block 'radon' {
    $idxLabel = @{ 1 = 'low'; 2 = 'medium'; 3 = 'high' }
    $a = @(Invoke-Layer "$GEO/Geohazardy/radon50/MapServer/1" 0 '1=1' 'radon_idx,radon_popis,hornina,typ_horniny,mapid')
    $b = @(Invoke-Layer "$GEO/Geohazardy/radon500/MapServer/0" 0 '1=1' 'radon_inde,hodnoty_rn,horniny,radon')
    $d = [ordered]@{ map_50k = $null; map_500k = $null }
    if ($a.Count -gt 0) { $x = $a[0].attributes
        $d.map_50k = [ordered]@{ index = $x.radon_idx; category = $idxLabel[[int]$x.radon_idx]; text = $x.radon_popis; rock = $x.hornina; rock_type = $x.typ_horniny; sheet = $x.mapid } }
    if ($b.Count -gt 0) { $x = $b[0].attributes
        $d.map_500k = [ordered]@{ index = $x.radon; category_cs = $x.radon_inde; category = $idxLabel[[int]$x.radon]; values = $x.hodnoty_rn; rock = $x.horniny } }
    if (-not $d.map_50k -and -not $d.map_500k) { return @{ status = 'no-data'; data = $d; error = 'no radon polygon at point' } }
    return @{ data = $d }
}

# ---------- waste / storage sites within 2 km ----------
$out.waste = Invoke-Block 'waste' {
    $sets = @(@('IUM_uloziste', "$GEO/Odpady/IUM/MapServer/0"), @('RROUM_uloziste', "$GEO/Odpady/RROUM/MapServer/0"))
    $count = 0; $nearest = $null; $nd = [double]::MaxValue; $per = [ordered]@{}; $nl = ''
    foreach ($s in $sets) {
        $n = Get-Nearest (Invoke-Layer $s[1] 2000 '1=1' '*' -Geom)
        $per[$s[0]] = $n.count; $count += $n.count
        if ($n.nearest -and $n.distance_m -lt $nd) { $nd = $n.distance_m; $nearest = $n.nearest; $nl = $s[0] }
    }
    $nr = $null
    if ($nearest) { $nr = [ordered]@{ layer = $nl; attributes = $nearest.attributes; distance_m = $nd } }
    return @{ data = [ordered]@{ radius_m = 2000; count = $count; per_layer = $per; nearest = $nr } }
}

# ---------- designated flood zones (VUV) ----------
$out.flood = Invoke-Block 'flood' {
    $layers = [ordered]@{ q5 = 15; q20 = 14; q100 = 13; q500 = 12; active_zone = 11 }
    $radius = 2000; $d = [ordered]@{ search_radius_m = $radius }; $any = $false; $errs = @()
    foreach ($k in $layers.Keys) {
        $url = "$VUV/isvs_voda/isvs_voda/MapServer/$($layers[$k])"
        try {
            $near = Get-Nearest (Invoke-Layer $url $radius '1=1' 'NAZ_TOK,IDVT,REC_NAZ' -Geom)
            $inside = ($near.nearest -and $near.distance_m -eq 0)
            if ($inside) { $any = $true }
            $d[$k] = [ordered]@{ inside = [bool]$inside; nearest_m = $near.distance_m
                watercourse = $(if ($near.nearest) { $near.nearest.attributes.NAZ_TOK } else { $null })
                idvt = $(if ($near.nearest) { $near.nearest.attributes.IDVT } else { $null }) }
        } catch { $d[$k] = [ordered]@{ inside = $null; nearest_m = $null; error = $_.Exception.Message }; $errs += "$k : $($_.Exception.Message)" }
    }
    $d.any_inside = $any
    if ($errs.Count -eq $layers.Count) { throw ('all flood layers failed: ' + ($errs -join '; ')) }
    $st = if ($errs.Count -gt 0) { 'ok' } else { 'ok' }
    return @{ status = $st; data = $d; error = $(if ($errs.Count) { 'partial: ' + ($errs -join '; ') } else { $null }) }
}

# ---------- flash flood (VUV strategie) ----------
$out.flash_flood = Invoke-Block 'flash_flood' {
    $d = [ordered]@{}
    $kb = Get-Nearest (Invoke-Layer "$VUV/strategie/navrhy_opatreni_kriticke_body/MapServer/0" 500 '1=1' 'Nazev,kategorie,Vyznamnost,ID_KB' -Geom)
    $d.critical_points = [ordered]@{ radius_m = 500; count = $kb.count; nearest_m = $kb.distance_m
        nearest = $(if ($kb.nearest) { $kb.nearest.attributes } else { $null }) }
    $z = @(Invoke-Layer "$VUV/strategie/navrhy_opatreni_kriticke_body/MapServer/7" 0 '1=1' 'ID_Zona,Nazev_VU,KATEGORIE,Zon_Povodn,Zon_Eroze,Zon_Morfol,Popis')
    $d.zonation = $(if ($z.Count -gt 0) { $a = $z[0].attributes
            [ordered]@{ sub_catchment = $a.Nazev_VU; zone_id = $a.ID_Zona; flood_category = $a.Zon_Povodn; erosion_category = $a.Zon_Eroze; morphology_category = $a.Zon_Morfol; text = $a.Popis } } else { $null })
    $rl = Get-Nearest (Invoke-Layer "$VUV/strategie/odtokove_pomery/MapServer/1" 100 '1=1' 'id' -Geom)
    $d.runoff_lines = [ordered]@{ radius_m = 100; count = $rl.count; nearest_m = $rl.distance_m; nearest_id = $(if ($rl.nearest) { $rl.nearest.attributes.id } else { $null }) }
    if ($kb.count -eq 0 -and -not $d.zonation -and $rl.count -eq 0) { return @{ status = 'no-data'; data = $d } }
    return @{ data = $d }
}

# ---------- registered watercourse ----------
$out.streams = Invoke-Block 'streams' {
    $near = Get-Nearest (Invoke-Layer $AGRI 500 '1=1' 'IDVT,TOK_NAZ,JEV_NAZEV,NAZEV_SPR,KOD_SPR,POVODI,URCENI' -Geom)
    if (-not $near.nearest) { return @{ status = 'no-data'; data = [ordered]@{ radius_m = 500; count = 0 }; error = 'no registered watercourse within 500 m' } }
    $a = $near.nearest.attributes
    $nm = if ($a.TOK_NAZ) { $a.TOK_NAZ } elseif ($a.JEV_NAZEV) { $a.JEV_NAZEV } else { 'unnamed' }
    return @{ data = [ordered]@{ radius_m = 500; count = $near.count; name = $nm; idvt = $a.IDVT; manager = $a.NAZEV_SPR; manager_code = $a.KOD_SPR
            basin = $a.POVODI; purpose = $a.URCENI; distance_m = $near.distance_m } }
}

# ---------- strategic noise map ----------
$out.noise = Invoke-Block 'noise' {
    $geom = '{"x":' + $Lon.ToString([Globalization.CultureInfo]::InvariantCulture) + ',"y":' + $Lat.ToString([Globalization.CultureInfo]::InvariantCulture) + ',"spatialReference":{"wkid":4326}}'
    $one = {
        param($svc)
        $base = "$NOISE/$svc/ImageServer"
        $q = [ordered]@{ f = 'json'; geometry = $geom; geometryType = 'esriGeometryPoint'; returnGeometry = 'false' }
        $u = $base + '/identify' + (ConvertTo-QS $q); [void]$script:Urls.Add($u)
        $i = Invoke-HrGet -Uri $u
        $v = [string]$i.value
        if ($v -eq 'NoData' -or $v -eq '') { return [ordered]@{ source = $svc; value = $null; band = $null } }
        $ru = $base + '/rasterAttributeTable?f=json'; [void]$script:Urls.Add($ru)
        $rat = Invoke-HrGet -Uri $ru
        $row = @($rat.features | Where-Object { [string]$_.attributes.Value -eq $v }) | Select-Object -First 1
        $band = if ($row) { $row.attributes.ClassName } else { 'below lowest mapped class' }
        $year = if ($row) { $row.attributes.Year } else { $null }
        return [ordered]@{ source = $svc; value = [int]$v; band = $band; year = $year }
    }
    $d = [ordered]@{ map = 'MZCR strategic noise map'; sources = [ordered]@{} }
    $errs = @()
    foreach ($svc in 'Aglomerace_Celek_Ldvn', 'Aglomerace_Celek_Ln', 'Silnice_Ldvn', 'Silnice_Ln', 'Zeleznice_Ldvn', 'Zeleznice_Ln', 'Letiste_Ldvn', 'Letiste_Ln') {
        try { $d.sources[$svc] = & $one $svc } catch { $errs += "$svc : $($_.Exception.Message)" }
    }
    $s = $d.sources
    $d.lden_band = $null; $d.ln_band = $null; $d.year = $null
    if ($s.Contains('Aglomerace_Celek_Ldvn') -and $s['Aglomerace_Celek_Ldvn'].band) { $d.lden_band = $s['Aglomerace_Celek_Ldvn'].band; $d.year = $s['Aglomerace_Celek_Ldvn'].year }
    if ($s.Contains('Aglomerace_Celek_Ln') -and $s['Aglomerace_Celek_Ln'].value) { $d.ln_band = $s['Aglomerace_Celek_Ln'].band }
    elseif ($s.Contains('Aglomerace_Celek_Ln') -and $s['Aglomerace_Celek_Ln'].band -eq $null -and $d.lden_band) { $d.ln_band = $null }
    # outside agglomerations: highest band among single-source maps
    if (-not $d.lden_band) {
        $best = $null
        foreach ($k in 'Silnice_Ldvn', 'Zeleznice_Ldvn', 'Letiste_Ldvn') { if ($s.Contains($k) -and $s[$k].value -and (-not $best -or $s[$k].value -gt $best.value)) { $best = $s[$k] } }
        if ($best) { $d.lden_band = $best.band + ' (' + $best.source + ')'; $d.year = $best.year }
    }
    if (-not $d.ln_band) {
        $best = $null
        foreach ($k in 'Silnice_Ln', 'Zeleznice_Ln', 'Letiste_Ln') { if ($s.Contains($k) -and $s[$k].value -and (-not $best -or $s[$k].value -gt $best.value)) { $best = $s[$k] } }
        if ($best) { $d.ln_band = $best.band + ' (' + $best.source + ')' }
    }
    $d.note = 'Modelled strategic map (roads >3M veh/yr, railways, airports, agglomerations); NoData means below the mapped threshold, not silence.'
    if ($errs.Count -eq 8) { throw ('all noise services failed: ' + ($errs -join '; ')) }
    if (-not $d.lden_band -and -not $d.ln_band) { return @{ status = 'no-data'; data = $d; error = $(if ($errs.Count) { 'partial: ' + ($errs -join '; ') } else { 'NoData in every noise raster at this point' }) } }
    return @{ data = $d; error = $(if ($errs.Count) { 'partial: ' + ($errs -join '; ') } else { $null }) }
}

# ---------- power lines (ZABAGED) ----------
$out.power_lines = Invoke-Block 'power_lines' {
    $url = "$ZAB/88"
    $near = Get-Nearest (Invoke-Layer $url 1500 '1=1' 'fid_zbg,nazev,napeti' -Geom)
    $hv = Get-Nearest (Invoke-Layer $url 10000 "napeti LIKE '110%' OR napeti LIKE '220%' OR napeti LIKE '400%'" 'fid_zbg,nazev,napeti' -Geom)
    $pyl = Get-Nearest (Invoke-Layer "$ZAB/87" 500 '1=1' 'fid_zbg' -Geom)
    $n = $null; if ($near.nearest) { $a = $near.nearest.attributes; $n = [ordered]@{ fid = $a.fid_zbg; name = $a.nazev; voltage_kv = $a.napeti; voltage_recorded = [bool]$a.napeti; distance_m = $near.distance_m } }
    $h = $null; if ($hv.nearest) { $a = $hv.nearest.attributes; $h = [ordered]@{ fid = $a.fid_zbg; name = $a.nazev; voltage_kv = $a.napeti; distance_m = $hv.distance_m } }
    $d = [ordered]@{ radius_m = 1500; segments_in_radius = $near.count; nearest = $n; nearest_110kv_plus = $h; pylons_within_500m = $pyl.count; nearest_pylon_m = $pyl.distance_m
        note = 'ZABAGED often has no voltage for medium/low voltage lines; empty voltage means not recorded, not zero.' }
    if (-not $n -and -not $h) { return @{ status = 'no-data'; data = $d } }
    return @{ data = $d }
}

# ---------- air (not point-queryable) ----------
$out.air = New-HrResult -Status 'no-data' -Query 'n/a' -Data ([ordered]@{ note = 'CHMU station values are not queryable by point. See references/sources.md (section Air) for the yearbook table URLs; the researcher/writer handles air quality.' }) -ErrorText 'not point-queryable'
Write-Host ("  {0,-14} {1}" -f 'air', 'no-data (by design)')

Write-HrJson -Object $out -Path (Join-Path $OutDir 'hazards.json') -Depth 30
Write-Host "Wrote $(Join-Path $OutDir 'hazards.json')"
