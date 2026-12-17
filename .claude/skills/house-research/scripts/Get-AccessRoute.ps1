# Get-AccessRoute.ps1 - how does the house reach a named public road, and over which cadastral parcels?
# OSM way network (Overpass) + RUIAN parcels (ags.cuzk.cz) -> <OutDir>\access.json (shape: references/design.md).
# Ownership is NOT available by script; own_or_public_only_connection stays null unless every route parcel is road-type and the chain has no gaps.
# Windows PowerShell 5.1 compatible. Saved as UTF-8 with BOM (Czech names in the code tables).
[CmdletBinding()]
param(
    [Parameter(Mandatory)][double]$Lat,
    [Parameter(Mandatory)][double]$Lon,
    [Parameter(Mandatory)][string]$OutDir,
    [string]$OverpassCache   # optional file: reuse the raw Overpass answer if it exists, else save it (development / reruns)
)
$ErrorActionPreference = 'Stop'
$ci = [Globalization.CultureInfo]::InvariantCulture
[Threading.Thread]::CurrentThread.CurrentCulture = $ci
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force
Add-Type -AssemblyName System.Web.Extensions

$LAT0 = $Lat; $LON0 = $Lon
$KX = 111320.0 * [Math]::Cos($LAT0 * [Math]::PI / 180.0); $KY = 110574.0
$MAX_ROUTE_M = 1500; $SEARCH_R = 1700; $START_R = 60; $GAP_R = 35; $AMBIG_M = 3.0; $STEP_M = 2.0; $MAX_ROUTES = 5
$RUIAN = 'https://ags.cuzk.cz/arcgis/rest/services/RUIAN/Prohlizeci_sluzba_nad_daty_RUIAN/MapServer/5/query'
$PUBLIC_CLASSES = 'residential', 'unclassified', 'living_street', 'tertiary', 'tertiary_link', 'secondary', 'secondary_link', 'primary', 'primary_link', 'trunk', 'trunk_link', 'motorway', 'motorway_link'
$FOOT_CLASSES = 'path', 'footway', 'cycleway', 'bridleway', 'steps', 'pedestrian'
$DRUH = @{ 2 = 'orná půda'; 3 = 'chmelnice'; 4 = 'vinice'; 5 = 'zahrada'; 6 = 'ovocný sad'; 7 = 'trvalý travní porost'; 10 = 'lesní pozemek'; 11 = 'vodní plocha'; 13 = 'zastavěná plocha a nádvoří'; 14 = 'ostatní plocha' }
$VYUZITI = @{ 3 = 'rybník'; 7 = 'koryto vodního toku'; 8 = 'koryto vodního toku umělé'; 13 = 'dálnice'; 14 = 'dráha'; 15 = 'silnice'; 16 = 'ostatní dopravní plocha'; 17 = 'ostatní komunikace'; 18 = 'ostatní dopravní plocha'; 19 = 'zeleň'; 20 = 'sportoviště a rekreační plocha'; 23 = 'manipulační plocha'; 26 = 'jiná plocha'; 27 = 'neplodná půda' }
$ROAD_USE = 13, 15, 16, 17
# Labels come from the layer's coded-value domains (as in Get-Cadastre); the tables above are only the fallback.
$script:Dom = $null
function Get-DomainLabel([string]$field, $code) {
    if ($null -eq $code) { return $null }
    if ($null -eq $script:Dom) {
        $script:Dom = @{}
        try {
            $j = Invoke-HrGet -Uri (($RUIAN -replace '/query$', '') + '?f=json')
            foreach ($f in $j.fields) { if ($f.domain -and $f.domain.codedValues) { $m = @{}; foreach ($c in $f.domain.codedValues) { $m[[string]$c.code] = $c.name }; $script:Dom[$f.name] = $m } }
        } catch { }
    }
    $m = $script:Dom[$field]
    if ($m -and $m.ContainsKey([string]$code)) { return $m[[string]$code] }
    return $null
}

function Proj($lat, $lon) { $p = ConvertTo-HrLocal -Lat $lat -Lon $lon -OriginLat $LAT0 -OriginLon $LON0; , @($p.x, $p.y) }
function Parse-Json([string]$txt) {
    $ser = New-Object System.Web.Script.Serialization.JavaScriptSerializer
    $ser.MaxJsonLength = [int]::MaxValue; $ser.RecursionLimit = 200
    return $ser.DeserializeObject($txt)
}
function Tg($w, $k) { if ($w.ContainsKey('tags') -and $w['tags'] -and $w['tags'].ContainsKey($k)) { return [string]$w['tags'][$k] }; return $null }
function Dist2($a, $b) { [Math]::Sqrt(($a[0] - $b[0]) * ($a[0] - $b[0]) + ($a[1] - $b[1]) * ($a[1] - $b[1])) }
function Round1($v) { [Math]::Round([double]$v, 1) }

# ---------- Overpass (single query, mirror fallback, non-JSON answers rejected) ----------
$endpoints = @('https://overpass-api.de/api/interpreter', 'https://overpass.private.coffee/api/interpreter', 'https://overpass.kumi.systems/api/interpreter')
function Invoke-Overpass([string]$ql) {
    $body = 'data=' + [Uri]::EscapeDataString($ql); $last = $null
    for ($round = 1; $round -le 3; $round++) {
        foreach ($ep in $endpoints) {
            try {
                # client timeout must exceed the query's server-side [timeout:120]; rounds below do the retrying
                $txt = Invoke-HrPost -Uri $ep -Body $body -Raw -TimeoutSec 150 -Retries 1
                if ($txt.TrimStart().StartsWith('{') -and $txt.Contains('"elements"')) { return $txt }
                $last = "non-JSON answer from $ep"
            } catch { $last = $_.Exception.Message }
        }
        Start-Sleep -Seconds (15 * $round)
    }
    throw "Overpass failed on all endpoints: $last"
}

# ---------- geometry ----------
function Simplify-Rdp($pts, $tol) {
    $n = $pts.Count; if ($n -le 2) { return , $pts }
    $keep = New-Object bool[] $n; $keep[0] = $true; $keep[$n - 1] = $true
    $st = New-Object Collections.Stack; $st.Push(@(0, ($n - 1)))
    while ($st.Count) {
        $r = $st.Pop(); $a = $r[0]; $b = $r[1]; if ($b - $a -lt 2) { continue }
        $ax = $pts[$a][0]; $ay = $pts[$a][1]; $dx = $pts[$b][0] - $ax; $dy = $pts[$b][1] - $ay
        $L = [Math]::Sqrt($dx * $dx + $dy * $dy); $md = -1; $mi = -1
        for ($i = $a + 1; $i -lt $b; $i++) {
            $px = $pts[$i][0] - $ax; $py = $pts[$i][1] - $ay
            if ($L -eq 0) { $d = [Math]::Sqrt($px * $px + $py * $py) } else { $d = [Math]::Abs($px * $dy - $py * $dx) / $L }
            if ($d -gt $md) { $md = $d; $mi = $i }
        }
        if ($md -gt $tol) { $keep[$mi] = $true; $st.Push(@($a, $mi)); $st.Push(@($mi, $b)) }
    }
    $o = New-Object Collections.ArrayList
    for ($i = 0; $i -lt $n; $i++) { if ($keep[$i]) { [void]$o.Add($pts[$i]) } }
    return , $o.ToArray()
}
function Test-PointInRing($x, $y, $ring) {
    $in = $false; $n = $ring.Count; $j = $n - 1
    for ($i = 0; $i -lt $n; $i++) {
        $xi = $ring[$i][0]; $yi = $ring[$i][1]; $xj = $ring[$j][0]; $yj = $ring[$j][1]
        if ((($yi -gt $y) -ne ($yj -gt $y)) -and ($x -lt ($xj - $xi) * ($y - $yi) / ($yj - $yi) + $xi)) { $in = -not $in }
        $j = $i
    }
    return $in
}
function Get-SegDist($px, $py, $ax, $ay, $bx, $by) {
    $dx = $bx - $ax; $dy = $by - $ay; $l = $dx * $dx + $dy * $dy; $t = 0.0
    if ($l -gt 0) { $t = (($px - $ax) * $dx + ($py - $ay) * $dy) / $l; if ($t -lt 0) { $t = 0.0 }; if ($t -gt 1) { $t = 1.0 } }
    $qx = $ax + $t * $dx; $qy = $ay + $t * $dy
    return [Math]::Sqrt(($px - $qx) * ($px - $qx) + ($py - $qy) * ($py - $qy))
}
function Get-RingDist($x, $y, $ring) {
    $m = 1e9
    for ($i = 0; $i -lt $ring.Count - 1; $i++) { $v = Get-SegDist $x $y $ring[$i][0] $ring[$i][1] $ring[$i + 1][0] $ring[$i + 1][1]; if ($v -lt $m) { $m = $v } }
    return $m
}
function Get-Densified($pts) {   # sample midpoints every ~STEP_M; each: x,y,cumulative-at-sample,length-of-sample
    $o = New-Object Collections.ArrayList; $cum = 0.0
    for ($i = 0; $i -lt $pts.Count - 1; $i++) {
        $ax = $pts[$i][0]; $ay = $pts[$i][1]; $bx = $pts[$i + 1][0]; $by = $pts[$i + 1][1]
        $L = [Math]::Sqrt(($bx - $ax) * ($bx - $ax) + ($by - $ay) * ($by - $ay))
        if ($L -eq 0) { continue }
        $n = [Math]::Max(1, [Math]::Ceiling($L / $STEP_M))
        for ($k = 0; $k -lt $n; $k++) { $t = ($k + 0.5) / $n; [void]$o.Add(@(($ax + $t * ($bx - $ax)), ($ay + $t * ($by - $ay)), ($cum + $t * $L), ($L / $n))) }
        $cum += $L
    }
    return , $o.ToArray()
}
function Get-Length($pts) { $s = 0.0; for ($i = 0; $i -lt $pts.Count - 1; $i++) { $s += Dist2 $pts[$i] $pts[$i + 1] }; return $s }
function ConvertTo-LonLat($p) { , @(($LON0 + $p[0] / $KX), ($LAT0 + $p[1] / $KY)) }

# ---------- RUIAN parcels ----------
function Get-RuianParcels($pathPts, [ref]$errors) {
    $simple = Simplify-Rdp $pathPts 2.0
    $paths = ($simple | ForEach-Object { $ll = ConvertTo-LonLat $_; '[' + $ll[0].ToString('0.0000000', $ci) + ',' + $ll[1].ToString('0.0000000', $ci) + ']' }) -join ','
    $geom = '{"paths":[[' + $paths + ']],"spatialReference":{"wkid":4326}}'
    $out = @(); $offset = 0
    while ($true) {
        $form = 'f=json&where=1%3D1&geometryType=esriGeometryPolyline&inSR=4326&spatialRel=esriSpatialRelIntersects&distance=8&units=esriSRUnit_Meter' +
        '&outFields=id%2Ckmenovecislo%2Cpoddelenicisla%2Cvymeraparcely%2Cdruhpozemkukod%2Czpusobyvyuzitipozemku&outSR=4326&returnGeometry=true' +
        '&resultOffset=' + $offset + '&resultRecordCount=500&geometry=' + [Uri]::EscapeDataString($geom)
        $r = Invoke-HrPost -Uri $RUIAN -Body $form
        if ($r.PSObject.Properties.Name -contains 'error') { $errors.Value += "RUIAN error: $($r.error.message)"; break }
        foreach ($f in @($r.features)) {
            $a = $f.attributes
            if (-not $f.geometry -or -not $f.geometry.rings) { continue }
            $ring = New-Object Collections.ArrayList
            foreach ($c in $f.geometry.rings[0]) { [void]$ring.Add((Proj ([double]$c[1]) ([double]$c[0]))) }
            $num = [string]$a.kmenovecislo; if ($null -ne $a.poddelenicisla) { $num += '/' + $a.poddelenicisla }
            $xs = $ring | ForEach-Object { $_[0] }; $ys = $ring | ForEach-Object { $_[1] }
            $out += , @{ id = [int64]$a.id; num = $num; area = [int]$a.vymeraparcely; druh = $a.druhpozemkukod; use = $a.zpusobyvyuzitipozemku; rg = $ring.ToArray()
                bb = @(($xs | Measure-Object -Minimum).Minimum, ($xs | Measure-Object -Maximum).Maximum, ($ys | Measure-Object -Minimum).Minimum, ($ys | Measure-Object -Maximum).Maximum) }
        }
        if ($r.PSObject.Properties.Name -contains 'exceededTransferLimit' -and $r.exceededTransferLimit) { $offset += 500 } else { break }
    }
    return , $out
}

function Get-RouteSegments($pts, $parcels) {
    $dp = Get-Densified $pts; $rows = @()
    foreach ($q in $dp) {
        $x = $q[0]; $y = $q[1]; $hit = $null; $hb = 0.0; $bestNear = $null; $bestD = 1e9
        foreach ($p in $parcels) {
            if ($x -lt $p.bb[0] - $AMBIG_M -or $x -gt $p.bb[1] + $AMBIG_M -or $y -lt $p.bb[2] - $AMBIG_M -or $y -gt $p.bb[3] + $AMBIG_M) { continue }
            $bd = Get-RingDist $x $y $p.rg
            if (Test-PointInRing $x $y $p.rg) { $hit = $p; $hb = $bd }
            elseif ($bd -lt $AMBIG_M -and $bd -lt $bestD) { $bestD = $bd; $bestNear = $p }
        }
        $amb = $false; $pick = $hit
        if ($hit) { if ($hb -lt $AMBIG_M) { $amb = $true } }
        elseif ($bestNear) { $pick = $bestNear; $amb = $true }   # sliver between parcels: nearest within 3 m
        $rows += , @{ p = $pick; len = $q[3]; amb = $amb }
    }
    $segs = @(); $cur = $null
    foreach ($r in $rows) {
        $key = if ($r.p) { $r.p.id } else { 0 }
        if ($cur -and $cur.key -eq $key) { $cur.len += $r.len; if ($r.amb) { $cur.ambLen += $r.len } }
        else {
            if ($cur) { $segs += , $cur }
            $cur = @{ key = $key; p = $r.p; len = $r.len; ambLen = $(if ($r.amb) { $r.len } else { 0.0 }) }
        }
    }
    if ($cur) { $segs += , $cur }
    return , $segs
}

function Test-RoadParcel($p) { return ($p.druh -eq 14 -and ($p.use -in $ROAD_USE)) }

# ---------- run ----------
$notes = New-Object Collections.ArrayList
$outRoutes = @(); $outParcels = @(); $own = $null
try {
    $ql = @"
[out:json][timeout:120];
way(around:$SEARCH_R,$($Lat.ToString('0.0000000', $ci)),$($Lon.ToString('0.0000000', $ci)))[highway~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|track|path|footway|cycleway|bridleway|steps|pedestrian)(_link)?$"];
out geom;
"@
    if ($OverpassCache -and (Test-Path -LiteralPath $OverpassCache)) { $rawOsm = [IO.File]::ReadAllText($OverpassCache, [Text.Encoding]::UTF8) } else { $rawOsm = Invoke-Overpass $ql
        if ($OverpassCache) {
            # The folder may not exist yet when Get-MapData failed before creating it; a failed cache write must not lose the routes.
            $cacheDir = Split-Path -Parent $OverpassCache
            if ($cacheDir -and -not (Test-Path -LiteralPath $cacheDir)) { New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null }
            [IO.File]::WriteAllText($OverpassCache, $rawOsm, (New-Object Text.UTF8Encoding($false))) } }
    $doc = Parse-Json $rawOsm
    # --- build graph ---
    $ways = New-Object Collections.ArrayList
    $nodeXY = @{}; $adj = @{}; $nodeWays = @{}
    foreach ($e in $doc['elements']) {
        if ($e['type'] -ne 'way' -or -not $e.ContainsKey('geometry') -or -not $e.ContainsKey('nodes')) { continue }
        $hw = Tg $e 'highway'; $name = Tg $e 'name'
        $isPublic = ($hw -in $PUBLIC_CLASSES) -and [bool]$name
        $wi = $ways.Count
        $nids = @($e['nodes']); $geo = @($e['geometry'])
        if ($nids.Count -ne $geo.Count) { continue }
        [void]$ways.Add(@{ id = $e['id']; hw = $hw; name = $name; public = $isPublic; tags = $e['tags']; nodes = $nids })
        for ($i = 0; $i -lt $nids.Count; $i++) {
            $nid = [string]$nids[$i]
            if (-not $nodeXY.ContainsKey($nid)) { $nodeXY[$nid] = Proj $geo[$i]['lat'] $geo[$i]['lon'] }
            if (-not $nodeWays.ContainsKey($nid)) { $nodeWays[$nid] = New-Object Collections.ArrayList }
            [void]$nodeWays[$nid].Add($wi)
            if ($i -gt 0) {
                $prev = [string]$nids[$i - 1]
                if (-not $adj.ContainsKey($nid)) { $adj[$nid] = New-Object Collections.ArrayList }
                if (-not $adj.ContainsKey($prev)) { $adj[$prev] = New-Object Collections.ArrayList }
                [void]$adj[$nid].Add(@($prev, $wi)); [void]$adj[$prev].Add(@($nid, $wi))
            }
        }
    }
    $isPublicNode = @{}
    foreach ($k in $nodeWays.Keys) { foreach ($wi in $nodeWays[$k]) { if ($ways[$wi].public) { $isPublicNode[$k] = $true; break } } }

    # --- start candidates: nearest vertex of each non-public way component within START_R ---
    $origin = @(0.0, 0.0)
    $comp = @{}; $compId = 0
    foreach ($k in $adj.Keys) {
        if ($comp.ContainsKey($k)) { continue }
        $compId++; $stack = New-Object Collections.Stack; $stack.Push($k); $comp[$k] = $compId
        while ($stack.Count) { $u = $stack.Pop(); foreach ($ed in $adj[$u]) { if (-not $comp.ContainsKey($ed[0])) { $comp[$ed[0]] = $compId; $stack.Push($ed[0]) } } }
    }
    $startByComp = @{}; $gapByComp = @{}
    foreach ($k in $nodeXY.Keys) {
        $d = Dist2 $origin $nodeXY[$k]
        if ($d -gt $START_R) { continue }
        $c = $comp[$k]
        $nonPublic = $false; foreach ($wi in $nodeWays[$k]) { if (-not $ways[$wi].public) { $nonPublic = $true } }
        if ($nonPublic) { if (-not $startByComp.ContainsKey($c) -or $d -lt $startByComp[$c].d) { $startByComp[$c] = @{ node = $k; d = $d } } }
        elseif ($d -le $GAP_R) { if (-not $gapByComp.ContainsKey($c) -or $d -lt $gapByComp[$c].d) { $gapByComp[$c] = @{ node = $k; d = $d } } }
    }

    # --- walk from each start (Dijkstra, stop at nodes of named public roads) ---
    $found = @{}   # road name -> route
    foreach ($c in $startByComp.Keys) {
        $s = $startByComp[$c]
        $dist = @{ $s.node = 0.0 }; $prevN = @{}; $done = @{}; $open = @{ $s.node = 0.0 }; $targets = @()
        while ($open.Count) {
            $u = $null; $ud = 1e18
            foreach ($k in $open.Keys) { if ($open[$k] -lt $ud) { $ud = $open[$k]; $u = $k } }
            $open.Remove($u); $done[$u] = $true
            if ($ud -gt $MAX_ROUTE_M) { break }
            if ($isPublicNode.ContainsKey($u)) { $targets += , @($u, $ud); continue }
            foreach ($ed in $adj[$u]) {
                $v = $ed[0]; if ($done.ContainsKey($v)) { continue }
                $nd = $ud + (Dist2 $nodeXY[$u] $nodeXY[$v])
                if (-not $dist.ContainsKey($v) -or $nd -lt $dist[$v]) { $dist[$v] = $nd; $prevN[$v] = @($u, $ed[1]); $open[$v] = $nd }
            }
        }
        foreach ($t in $targets) {
            $tn = $t[0]; $pub = $null
            foreach ($wi in $nodeWays[$tn]) { if ($ways[$wi].public) { $pub = $ways[$wi]; break } }
            $nameKey = $pub.name
            if ($found.ContainsKey($nameKey) -and $found[$nameKey].len -le $t[1]) { continue }
            $chain = New-Object Collections.ArrayList; $wayIdx = @{}; $cur = $tn
            while ($true) { [void]$chain.Add($nodeXY[$cur]); if ($cur -eq $s.node) { break }; $pv = $prevN[$cur]; $wayIdx[$pv[1]] = $true; $cur = $pv[0] }
            $chain.Reverse()
            $found[$nameKey] = @{ len = $t[1]; pts = $chain.ToArray(); pub = $pub; ways = @($wayIdx.Keys); gap = $s.d }
        }
    }
    $routeList = @($found.Keys | ForEach-Object { $found[$_] } | Sort-Object { $_.len } | Select-Object -First $MAX_ROUTES)

    # --- drivability + route objects (parcels attached below) ---
    $ids = 'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H'; $n = 0; $routes = @()
    foreach ($r in $routeList) {
        $veh = $true; $hws = @(); $acc = @()
        foreach ($wi in $r.ways) {
            $w = $ways[$wi]; $hws += $w.hw
            if ($w.hw -in $FOOT_CLASSES) { $veh = $false }
            foreach ($tk in 'vehicle', 'motor_vehicle', 'motorcar') { if ((Tg @{tags = $w.tags } $tk) -eq 'no') { $veh = $false; $acc += "$tk=no" } }
            $a = Tg @{tags = $w.tags } 'access'; if ($a -in 'no', 'private') { if ($a -eq 'no') { $veh = $false }; $acc += "access=$a" }
        }
        $xy = @(, $origin) + @($r.pts)
        $routes += , @{ id = $ids[$n]; to_name = $r.pub.name; to_class = $r.pub.hw; len = $r.len; veh = $veh; pts = @($r.pts); xy = $xy; hws = @($hws | Select-Object -Unique); acc = @($acc | Select-Object -Unique); gap = $r.gap }
        $n++
    }
    # components whose nearest public road is within GAP_R of the house but is not connected to a walkable start: report as a gap route
    foreach ($c in $gapByComp.Keys) {
        if ($startByComp.ContainsKey($c)) { continue }
        $g = $gapByComp[$c]; $pub = $null
        foreach ($wi in $nodeWays[$g.node]) { if ($ways[$wi].public) { $pub = $ways[$wi]; break } }
        if (-not $pub -or ($routes | Where-Object { $_.to_name -eq $pub.name })) { continue }
        if ($n -ge $ids.Count) { break }
        $routes += , @{ id = $ids[$n]; to_name = $pub.name; to_class = $pub.hw; len = [double]$g.d; veh = ($pub.hw -notin $FOOT_CLASSES); pts = @($origin, $nodeXY[$g.node]); xy = @($origin, $nodeXY[$g.node]); hws = @($pub.hw); acc = @(); gap = 0.0; gaponly = $true }
        [void]$notes.Add("Public road '$($pub.name)' ($($pub.hw)) ends $([Math]::Round($g.d)) m from the house but is not connected to it in OSM (route $($ids[$n]) is the straight-line gap, not a mapped way). Check on the ground and in the cadastre.")
        $n++
    }
    if ($routes.Count -eq 0) { [void]$notes.Add("No way from OSM leads from the house to a named public road within $MAX_ROUTE_M m.") }

    # --- parcels along the routes ---
    $parcelById = @{}; $ruianErr = @()
    foreach ($r in $routes) {
        try {
            $pp = Get-RuianParcels $r.pts ([ref]$ruianErr)
            foreach ($p in $pp) { if (-not $parcelById.ContainsKey($p.id)) { $parcelById[$p.id] = $p } }
        } catch { $ruianErr += "RUIAN query failed for route $($r.id): $($_.Exception.Message)" }
    }
    foreach ($e in $ruianErr) { [void]$notes.Add($e) }
    $allParcels = @($parcelById.Values)
    $usedIds = @{}; $onRoute = @{}
    foreach ($r in $routes) {
        $segs = @(); if ($allParcels.Count -gt 0) { $segs = Get-RouteSegments $r.pts $allParcels }
        $r.segs = @($segs | ForEach-Object {
                $p = $_.p; if ($p) { $usedIds[$p.id] = $true; if (-not $onRoute.ContainsKey($p.id)) { $onRoute[$p.id] = @{} }; $onRoute[$p.id][$r.id] = [double]$onRoute[$p.id][$r.id] + $_.len }
                [ordered]@{ parcel = $(if ($p) { $p.num } else { $null }); iskn_id = $(if ($p) { $p.id } else { $null }); length_m = (Round1 $_.len); ambiguous = [bool]($_.ambLen -ge ($_.len / 2)) }
            })
    }
    foreach ($id in $usedIds.Keys) {
        $p = $parcelById[$id]
        $dn = Get-DomainLabel 'druhpozemkukod' $p.druh; if (-not $dn) { $dn = $DRUH[[int]$p.druh] }; if (-not $dn) { $dn = "kod $($p.druh)" }
        $un = ''; if ($null -ne $p.use) { $un = Get-DomainLabel 'zpusobyvyuzitipozemku' $p.use; if (-not $un) { $un = $VYUZITI[[int]$p.use] }; if (-not $un) { $un = "kod $($p.use)" } }
        $rm = [ordered]@{}; foreach ($rk in ($onRoute[$id].Keys | Sort-Object)) { $rm[$rk] = Round1 $onRoute[$id][$rk] }
        $outParcels += , [ordered]@{ parcel = $p.num; iskn_id = $p.id; area_m2 = $p.area; druh = $dn; vyuziti = $un; druh_kod = $p.druh; vyuziti_kod = $p.use
            route_m = $rm; xy = @($p.rg | ForEach-Object { , @((Round1 $_[0]), (Round1 $_[1])) }) }
    }
    $outParcels = @($outParcels | Sort-Object { - ([double](($_.route_m.Values | Measure-Object -Sum).Sum)) })

    # --- ownership-free verdict: only if one whole route is road-type parcels without gaps ---
    foreach ($r in $routes) {
        if ($r.gaponly -or $r.segs.Count -eq 0) { continue }
        $allRoad = $true
        foreach ($sg in $r.segs) { if ($null -eq $sg.iskn_id -or -not (Test-RoadParcel $parcelById[[int64]$sg.iskn_id])) { $allRoad = $false } }
        if ($allRoad) {
            $own = $true
            [void]$notes.Add("Route $($r.id) to '$($r.to_name)' lies only on road-type parcels ($((($r.segs | ForEach-Object { $_.parcel } | Select-Object -Unique)) -join ', ')) without gaps. This is land-use type only: owner (public or private) still has to be read from the land registry.")
        }
    }
    if ($null -eq $own -and $routes.Count -gt 0) { [void]$notes.Add('No route consists only of road-type parcels; the owners of the parcels on each route must be read from the land registry (not available by script).') }

    foreach ($r in $routes) {
        $top = @($r.segs | Group-Object { [string]$_.parcel } | ForEach-Object { [pscustomobject]@{ p = $_.Name; m = [double](($_.Group | ForEach-Object { $_.length_m } | Measure-Object -Sum).Sum) } } | Sort-Object m -Descending | Select-Object -First 3)
        if ($top.Count) { [void]$notes.Add("Route $($r.id) to '$($r.to_name)' ($($r.to_class), $([Math]::Round($r.len)) m): mostly on " + (($top | ForEach-Object { "$($_.p) ($([Math]::Round($_.m)) m)" }) -join ', ') + "; highways: $($r.hws -join '/'); vehicle=$($r.veh)" + $(if ($r.acc.Count) { "; access tags: $($r.acc -join ', ')" } else { '' }) + '; surface not verified.') }
    }
    [void]$notes.Add('OSM line accuracy is a few metres; segments within 3 m of a parcel boundary are flagged ambiguous. Surface and legal right of way are not known from these sources.')
    $outRoutes = @($routes | ForEach-Object {
            [ordered]@{ id = $_.id; to_name = $_.to_name; to_class = $_.to_class; length_m = (Round1 $_.len); vehicle = $_.veh; door_gap_m = (Round1 $_.gap)
                xy = @($_.xy | ForEach-Object { , @((Round1 $_[0]), (Round1 $_[1])) }); segments = @($_.segs) }
        })
} catch {
    [void]$notes.Add("Access analysis failed: $($_.Exception.Message)")
    Write-Warning $_.Exception.Message
}

$result = [ordered]@{ routes = @($outRoutes); parcels = @($outParcels); own_or_public_only_connection = $own; notes = @($notes); query = [ordered]@{ osm = 'overpass way[highway] around ' + $SEARCH_R + ' m'; parcels = $RUIAN }; generated_at = (Get-Date).ToString('s') }
Write-HrJson -Object $result -Path (Join-Path $OutDir 'access.json')
"access.json: $(@($outRoutes).Count) routes, $(@($outParcels).Count) parcels; " + (($outRoutes | ForEach-Object { "$($_.id)=$($_.to_name) $($_.length_m) m" }) -join '; ')
