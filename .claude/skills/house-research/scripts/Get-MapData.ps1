# Get-MapData.ps1 - OSM map data around a house (Overpass) -> <OutDir>\mapdata.json (shape: references/design.md).
# Plot view: 250 m with buildings, ways, water, landuse, power, fences. Hood view: 2 km with major roads, rail, streams, big landuse, POIs.
# Optional parcels (k="parcel") from -ParcelsGeoJson or <OutDir>\cadastre.json. Windows PowerShell 5.1 compatible. ASCII only.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][double]$Lat,
    [Parameter(Mandatory)][double]$Lon,
    [Parameter(Mandatory)][string]$OutDir,
    [string]$ParcelsGeoJson,
    [string]$OverpassCacheDir   # optional folder: reuse plot.osm.json / hood.osm.json if present, else save the raw answers there (reruns, development)
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force
Add-Type -AssemblyName System.Web.Extensions
$ci = [Globalization.CultureInfo]::InvariantCulture
[Threading.Thread]::CurrentThread.CurrentCulture = $ci
$LAT0 = $Lat; $LON0 = $Lon
$PLOT_EXT = 250; $HOOD_EXT = 2000

function Proj($lat, $lon) { $p = ConvertTo-HrLocal -Lat $lat -Lon $lon -OriginLat $LAT0 -OriginLon $LON0; , @($p.x, $p.y) }
function Parse-Json([string]$txt) {
    $ser = New-Object System.Web.Script.Serialization.JavaScriptSerializer
    $ser.MaxJsonLength = [int]::MaxValue; $ser.RecursionLimit = 200
    return $ser.DeserializeObject($txt)
}
function Fmt([double]$v) { return $v.ToString('0.###', $ci) }
function FmtGeo([double]$v) { return $v.ToString('0.#######', $ci) }

# ---------- Overpass (2 logical queries; backoff + mirror fallback) ----------
$endpoints = @('https://overpass-api.de/api/interpreter', 'https://overpass.private.coffee/api/interpreter', 'https://overpass.kumi.systems/api/interpreter')
function Invoke-Overpass([string]$ql) {
    $body = 'data=' + [Uri]::EscapeDataString($ql)
    $last = $null
    for ($round = 1; $round -le 3; $round++) {
        foreach ($ep in $endpoints) {
            try {
                # client timeout must exceed the query's server-side [timeout:180]; rounds below do the retrying
                $txt = Invoke-HrPost -Uri $ep -Body $body -Raw -TimeoutSec 200 -Retries 1
                # an overloaded mirror answers 200 with an HTML/XML error page; only accept a JSON document with elements
                if ($txt.TrimStart().StartsWith('{') -and $txt.Contains('"elements"')) { return @{ text = $txt; endpoint = $ep } }
                $last = "non-JSON answer from $ep"
            } catch { $last = $_.Exception.Message }
        }
        Start-Sleep -Seconds (15 * $round)
    }
    throw "Overpass failed on all endpoints: $last"
}
function Get-OverpassCached([string]$ql, [string]$file) {
    if ($OverpassCacheDir) {
        $cp = Join-Path $OverpassCacheDir $file
        if (Test-Path -LiteralPath $cp) { return @{ text = [IO.File]::ReadAllText($cp, [Text.Encoding]::UTF8); endpoint = "cache:$cp" } }
    }
    $r = Invoke-Overpass $ql
    if ($OverpassCacheDir) {
        if (-not (Test-Path -LiteralPath $OverpassCacheDir)) { New-Item -ItemType Directory -Force -Path $OverpassCacheDir | Out-Null }
        [IO.File]::WriteAllText((Join-Path $OverpassCacheDir $file), $r.text, (New-Object Text.UTF8Encoding($false)))
    }
    return $r
}
$la = FmtGeo $Lat; $lo = FmtGeo $Lon
$plotR = 360; $hoodR = 2300
$plotQl = @"
[out:json][timeout:120];
(
 way(around:$plotR,$la,$lo)[building];
 way(around:$plotR,$la,$lo)[highway];
 way(around:$plotR,$la,$lo)[waterway];
 way(around:$plotR,$la,$lo)[natural~"^(water|wood|scrub|wetland)$"];
 way(around:$plotR,$la,$lo)[landuse];
 way(around:$plotR,$la,$lo)[leisure~"^(park|garden|playground|pitch)$"];
 way(around:$plotR,$la,$lo)[power];
 way(around:$plotR,$la,$lo)[barrier~"^(fence|wall|hedge|retaining_wall)$"];
 rel(around:$plotR,$la,$lo)[landuse];
 rel(around:$plotR,$la,$lo)[natural~"^(water|wood)$"];
);
out geom;
node(around:$plotR,$la,$lo)[power];
out;
"@
$hoodQl = @"
[out:json][timeout:180];
(
 way(around:$hoodR,$la,$lo)[highway~"^(motorway|trunk|primary|secondary|tertiary)(_link)?$"];
 way(around:$hoodR,$la,$lo)[railway~"^(rail|light_rail|disused|abandoned)$"];
 way(around:$hoodR,$la,$lo)[waterway][name];
 way(around:$hoodR,$la,$lo)[natural~"^(water|wood)$"];
 way(around:$hoodR,$la,$lo)[landuse~"^(forest|residential|industrial|commercial|retail|farmland|allotments|cemetery|meadow)$"];
 way(around:$hoodR,$la,$lo)[leisure=park];
 rel(around:$hoodR,$la,$lo)[landuse~"^(forest|residential|industrial|commercial|retail|farmland|allotments|cemetery|meadow)$"];
 rel(around:$hoodR,$la,$lo)[natural~"^(water|wood)$"];
);
out geom qt;
(
 node(around:$hoodR,$la,$lo)[highway=bus_stop];
 node(around:$hoodR,$la,$lo)[railway~"^(station|halt)$"];
 nwr(around:$hoodR,$la,$lo)[amenity~"^(school|kindergarten|doctors|clinic|dentist|pharmacy|hospital|post_office)$"];
 nwr(around:$hoodR,$la,$lo)[shop~"^(supermarket|convenience)$"];
 nwr(around:$hoodR,$la,$lo)[leisure~"^(playground|park)$"];
);
out center;
"@

# ---------- geometry helpers ----------
function Thin($pts, $min) {
    if ($pts.Count -le 2) { return , $pts }
    $o = New-Object Collections.ArrayList; [void]$o.Add($pts[0]); $last = $pts[0]
    for ($i = 1; $i -lt $pts.Count - 1; $i++) {
        $dx = $pts[$i][0] - $last[0]; $dy = $pts[$i][1] - $last[1]
        if (($dx * $dx + $dy * $dy) -ge ($min * $min)) { [void]$o.Add($pts[$i]); $last = $pts[$i] }
    }
    [void]$o.Add($pts[$pts.Count - 1]); return , $o.ToArray()
}
function Rdp($pts, $tol) {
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
function Clip-Line($pts, $E) {
    $res = New-Object Collections.ArrayList; $cur = $null
    for ($i = 0; $i -lt $pts.Count - 1; $i++) {
        $x0 = $pts[$i][0]; $y0 = $pts[$i][1]; $x1 = $pts[$i + 1][0]; $y1 = $pts[$i + 1][1]
        $dx = $x1 - $x0; $dy = $y1 - $y0; $t0 = 0.0; $t1 = 1.0; $ok = $true
        foreach ($pq in @(@(-$dx, ($x0 + $E)), @($dx, ($E - $x0)), @(-$dy, ($y0 + $E)), @($dy, ($E - $y0)))) {
            $p = $pq[0]; $q = $pq[1]
            if ($p -eq 0) { if ($q -lt 0) { $ok = $false; break } }
            else {
                $r = $q / $p
                if ($p -lt 0) { if ($r -gt $t1) { $ok = $false; break } elseif ($r -gt $t0) { $t0 = $r } }
                else { if ($r -lt $t0) { $ok = $false; break } elseif ($r -lt $t1) { $t1 = $r } }
            }
        }
        if (-not $ok) { if ($cur) { [void]$res.Add($cur.ToArray()); $cur = $null }; continue }
        $a = @(($x0 + $t0 * $dx), ($y0 + $t0 * $dy)); $b = @(($x0 + $t1 * $dx), ($y0 + $t1 * $dy))
        if (-not $cur) { $cur = New-Object Collections.ArrayList; [void]$cur.Add($a) }
        [void]$cur.Add($b)
        if ($t1 -lt 1.0) { [void]$res.Add($cur.ToArray()); $cur = $null }
    }
    if ($cur) { [void]$res.Add($cur.ToArray()) }
    return , $res.ToArray()
}
function Clip-Poly($pts, $E) {
    $out = New-Object Collections.ArrayList; foreach ($p in $pts) { [void]$out.Add($p) }
    for ($edge = 0; $edge -lt 4; $edge++) {
        if ($out.Count -eq 0) { break }
        $in = $out.ToArray(); $out = New-Object Collections.ArrayList
        for ($i = 0; $i -lt $in.Count; $i++) {
            $c = $in[$i]; $p = $in[($i + $in.Count - 1) % $in.Count]
            switch ($edge) {
                0 { $cin = $c[0] -ge -$E; $pin = $p[0] -ge -$E }
                1 { $cin = $c[0] -le $E; $pin = $p[0] -le $E }
                2 { $cin = $c[1] -ge -$E; $pin = $p[1] -ge -$E }
                3 { $cin = $c[1] -le $E; $pin = $p[1] -le $E }
            }
            if ($cin -ne $pin) {
                $dx = $c[0] - $p[0]; $dy = $c[1] - $p[1]
                switch ($edge) {
                    0 { $t = (-$E - $p[0]) / $dx }
                    1 { $t = ($E - $p[0]) / $dx }
                    2 { $t = (-$E - $p[1]) / $dy }
                    3 { $t = ($E - $p[1]) / $dy }
                }
                [void]$out.Add(@(($p[0] + $t * $dx), ($p[1] + $t * $dy)))
            }
            if ($cin) { [void]$out.Add($c) }
        }
    }
    return , $out.ToArray()
}
function Area($pts) { $a = 0.0; for ($i = 0; $i -lt $pts.Count; $i++) { $j = ($i + 1) % $pts.Count; $a += $pts[$i][0] * $pts[$j][1] - $pts[$j][0] * $pts[$i][1] }; [Math]::Abs($a / 2) }
function Same($a, $b) { ($a[0] -eq $b[0]) -and ($a[1] -eq $b[1]) }
function Join-Rings($ways) {
    $rings = @(); $pool = New-Object Collections.ArrayList; foreach ($w in $ways) { [void]$pool.Add($w) }
    while ($pool.Count) {
        $cur = New-Object Collections.ArrayList; foreach ($p in $pool[0]) { [void]$cur.Add($p) }; $pool.RemoveAt(0)
        $guard = 0
        while (-not (Same $cur[0] $cur[$cur.Count - 1]) -and $pool.Count -and $guard -lt 500) {
            $guard++; $found = $false
            for ($i = 0; $i -lt $pool.Count; $i++) {
                $w = $pool[$i]; $end = $cur[$cur.Count - 1]
                if (Same $w[0] $end) { for ($k = 1; $k -lt $w.Count; $k++) { [void]$cur.Add($w[$k]) }; $pool.RemoveAt($i); $found = $true; break }
                if (Same $w[$w.Count - 1] $end) { for ($k = $w.Count - 2; $k -ge 0; $k--) { [void]$cur.Add($w[$k]) }; $pool.RemoveAt($i); $found = $true; break }
            }
            if (-not $found) { break }
        }
        if (Same $cur[0] $cur[$cur.Count - 1]) { $rings += , $cur.ToArray() }
    }
    return , $rings
}

# ---------- classification ----------
function Tg($e, $k) {
    if ($e.ContainsKey('tags') -and $e['tags'] -and $e['tags'].ContainsKey($k)) { return [string]$e['tags'][$k] }
    return $null
}
function Classify($e) {
    if (-not ($e.ContainsKey('tags') -and $e['tags'])) { return $null }
    $name = Tg $e 'name'
    if (Tg $e 'building') { return @{k = 'building'; n = $name } }
    $h = Tg $e 'highway'
    if ($h) {
        if ($h -in 'bus_stop', 'crossing', 'street_lamp', 'traffic_signals', 'turning_circle', 'give_way', 'stop', 'platform') { return $null }
        $kind = 'road'
        if ($h -in 'path', 'footway', 'cycleway', 'bridleway', 'steps', 'pedestrian') { $kind = 'path' }
        return @{k = $kind; n = $name; c = $h }
    }
    $r = Tg $e 'railway'
    if ($r -and $r -in 'rail', 'light_rail', 'disused', 'abandoned') { return @{k = 'rail'; n = $name; c = $r } }
    $w = Tg $e 'waterway'
    if ($w) { return @{k = 'stream'; n = $name; c = $w } }
    switch (Tg $e 'natural') { 'water' { return @{k = 'water'; n = $name } } 'wood' { return @{k = 'forest'; n = $name } } 'scrub' { return @{k = 'scrub'; n = $name } } 'wetland' { return @{k = 'wetland'; n = $name } } }
    $l = Tg $e 'landuse'
    if ($l) {
        switch ($l) {
            'forest' { return @{k = 'forest'; n = $name } }
            'residential' { return @{k = 'residential'; n = $name } }
            'industrial' { return @{k = 'industrial'; n = $name } }
            'commercial' { return @{k = 'industrial'; n = $name; c = 'commercial' } }
            'retail' { return @{k = 'industrial'; n = $name; c = 'retail' } }
            { $_ -in 'farmland', 'farmyard', 'orchard', 'vineyard' } { return @{k = 'farmland'; n = $name; c = $l } }
            'allotments' { return @{k = 'allotments'; n = $name } }
            'cemetery' { return @{k = 'cemetery'; n = $name } }
            { $_ -in 'meadow', 'grass', 'greenfield' } { return @{k = 'meadow'; n = $name } }
            default { return @{k = 'landuse'; n = $name; c = $l } }
        }
    }
    $lei = Tg $e 'leisure'
    if ($lei -and $lei -in 'park', 'garden', 'playground', 'pitch') { return @{k = 'park'; n = $name; c = $lei } }
    $pw = Tg $e 'power'
    if ($pw) {
        if ($pw -in 'tower', 'pole') { return @{k = 'power_tower'; c = $pw } }
        return @{k = 'power'; n = $name; c = $pw }
    }
    $bar = Tg $e 'barrier'
    if ($bar) { return @{k = 'fence'; c = $bar } }
    return $null
}
function Poi-Cat($e) {
    if (-not ($e.ContainsKey('tags') -and $e['tags'])) { return $null }
    if ((Tg $e 'highway') -eq 'bus_stop') { return 'bus_stop' }
    if ((Tg $e 'railway') -in 'station', 'halt') { return 'rail' }
    switch (Tg $e 'amenity') { 'school' { return 'school' } 'kindergarten' { return 'kindergarten' } 'doctors' { return 'doctors' } 'clinic' { return 'doctors' } 'dentist' { return 'doctors' } 'pharmacy' { return 'pharmacy' } 'hospital' { return 'hospital' } 'post_office' { return 'post' } }
    $shop = Tg $e 'shop'
    if ($shop -eq 'supermarket') { return 'supermarket' }
    if ($shop -eq 'convenience') { return 'shop' }
    $lei = Tg $e 'leisure'
    if ($lei -eq 'playground') { return 'playground' }
    if ($lei -eq 'park') { return 'park' }
    return $null
}

# ---------- feature building ----------
function New-Feat($cls, $g, $pts, $extra) {
    $f = [ordered]@{ k = $cls.k }
    if ($cls.n) { $f.n = $cls.n }
    if ($cls.c) { $f.c = $cls.c }
    if ($extra) { foreach ($kk in $extra.Keys) { $f[$kk] = $extra[$kk] } }
    $f.g = $g; $f.p = $pts; return $f
}
function Round-Pts($pts, $d) { $o = New-Object Collections.ArrayList; foreach ($p in $pts) { [void]$o.Add(@([Math]::Round($p[0], $d), [Math]::Round($p[1], $d))) }; , $o.ToArray() }
function Process-Geom($cls, $isArea, $ptsM, $E, $thin, $rdpTol, $dec, $minArea, $feats) {
    if ($isArea) {
        $c = Clip-Poly $ptsM $E; if ($c.Count -lt 3) { return }
        if ((Area $c) -lt $minArea) { return }
        if ($thin -gt 0) { $c = Thin $c $thin }
        if ($rdpTol -gt 0) { $c = Rdp $c $rdpTol }
        if ($c.Count -lt 3) { return }
        [void]$feats.Add((New-Feat $cls 'poly' (Round-Pts $c $dec) $null))
    } else {
        foreach ($seg in (Clip-Line $ptsM $E)) {
            if ($seg.Count -lt 2) { continue }
            $c = $seg; if ($thin -gt 0) { $c = Thin $c $thin }; if ($rdpTol -gt 0) { $c = Rdp $c $rdpTol }
            if ($c.Count -lt 2) { continue }
            [void]$feats.Add((New-Feat $cls 'line' (Round-Pts $c $dec) $null))
        }
    }
}
function Way-Pts($geom) { $o = New-Object Collections.ArrayList; foreach ($g in $geom) { [void]$o.Add((Proj $g['lat'] $g['lon'])) }; , $o.ToArray() }
function Is-Closed($geom) { $geom.Count -ge 4 -and $geom[0]['lat'] -eq $geom[$geom.Count - 1]['lat'] -and $geom[0]['lon'] -eq $geom[$geom.Count - 1]['lon'] }

$AREA_KINDS = 'building', 'water', 'forest', 'scrub', 'wetland', 'residential', 'industrial', 'farmland', 'allotments', 'cemetery', 'meadow', 'landuse', 'park'
function Build-View($elements, $EXT, $view) {
    $feats = New-Object Collections.ArrayList
    if ($view -eq 'plot') { $thin = 1.0; $dec = 1 } else { $thin = 0; $dec = 0 }
    foreach ($e in $elements) {
        $type = $e['type']
        if ($type -eq 'node') {
            if ($view -eq 'plot' -and (Tg $e 'power')) {
                $pw = Tg $e 'power'
                if ($pw -in 'tower', 'pole') {
                    $p = Proj $e['lat'] $e['lon']
                    if ([Math]::Abs($p[0]) -le $EXT -and [Math]::Abs($p[1]) -le $EXT) {
                        $pp = Round-Pts @(, $p) $dec
                        [void]$feats.Add((New-Feat @{k = 'power_tower'; c = $pw } 'point' $pp $null))
                    }
                }
            }
            continue
        }
        $cls = Classify $e; if (-not $cls) { continue }
        if ($view -eq 'hood') {
            if ($cls.k -in 'building', 'fence', 'power', 'power_tower', 'path') { continue }
            if ($cls.k -eq 'road' -and $cls.c -notmatch '^(motorway|trunk|primary|secondary|tertiary)') { continue }
            if ($cls.k -eq 'stream' -and -not $cls.n) { continue }
            if ($cls.k -eq 'park' -and $cls.c -in 'pitch', 'garden', 'playground') { continue }
        }
        $isAreaKind = $cls.k -in $AREA_KINDS
        if ($view -eq 'hood') { $tol = if ($isAreaKind) { 20 } else { 8 } } else { $tol = 0 }
        $minA = if ($view -eq 'hood' -and $isAreaKind) { 20000 } else { 0 }
        if ($type -eq 'way') {
            if (-not $e.ContainsKey('geometry')) { continue }
            $pts = Way-Pts $e['geometry']
            $area = $isAreaKind -and (Is-Closed $e['geometry'])
            if ($isAreaKind -and -not $area) { continue }
            if ($area) { $pts = $pts[0..($pts.Count - 2)] }
            Process-Geom $cls $area $pts $EXT $thin $tol $dec $minA $feats
        }
        elseif ($type -eq 'relation' -and $isAreaKind) {
            $ows = @(); foreach ($m in $e['members']) { if ($m['type'] -eq 'way' -and $m['role'] -eq 'outer' -and $m.ContainsKey('geometry')) { $ows += , (Way-Pts $m['geometry']) } }
            foreach ($ring in (Join-Rings $ows)) { Process-Geom $cls $true ($ring[0..($ring.Count - 2)]) $EXT $thin $tol $dec $minA $feats }
        }
    }
    return , $feats
}

function Build-Pois($elements) {
    $out = New-Object Collections.ArrayList
    foreach ($e in $elements) {
        $cat = Poi-Cat $e; if (-not $cat) { continue }
        $type = $e['type']
        if ($type -eq 'node') { $pla = $e['lat']; $plo = $e['lon'] }
        elseif ($e.ContainsKey('center')) { $pla = $e['center']['lat']; $plo = $e['center']['lon'] }
        elseif ($e.ContainsKey('bounds')) { $b = $e['bounds']; $pla = ($b['minlat'] + $b['maxlat']) / 2; $plo = ($b['minlon'] + $b['maxlon']) / 2 }
        else { continue }
        $name = Tg $e 'name'
        if ($cat -eq 'park' -and -not $name) { continue }
        if (-not $name) { $name = Tg $e 'operator'; if (-not $name) { $name = Tg $e 'brand' } }
        if (-not $name) { $name = '' }
        $d = Get-HrDistance -Lat1 $LAT0 -Lon1 $LON0 -Lat2 $pla -Lon2 $plo
        if ($d -gt 2200) { continue }
        $dup = $false
        foreach ($o in $out) { if ($o.cat -eq $cat -and $o.name -eq $name -and ([Math]::Abs($o.lat - $pla) * 110574 + [Math]::Abs($o.lon - $plo) * 71000) -lt 60) { $dup = $true; break } }
        if ($dup) { continue }
        $p = Proj $pla $plo
        [void]$out.Add([ordered]@{ name = $name; cat = $cat; x = $p[0]; y = $p[1]; dist_m = [int][Math]::Round($d); lat = $pla; lon = $plo })
    }
    return @($out | Sort-Object { $_.dist_m })
}

# ---------- parcels ----------
function Read-ParcelInput {
    $src = $null
    if ($ParcelsGeoJson -and (Test-Path -LiteralPath $ParcelsGeoJson)) { $src = $ParcelsGeoJson }
    elseif (Test-Path -LiteralPath (Join-Path $OutDir 'cadastre.json')) { $src = Join-Path $OutDir 'cadastre.json' }
    if (-not $src) { return @() }
    $obj = Parse-Json ([IO.File]::ReadAllText($src, [Text.Encoding]::UTF8).TrimStart([char]0xFEFF))
    $res = @()
    $items = @()
    if ($obj.ContainsKey('features')) { $items = @($obj['features']) }
    else {
        # cadastre.json: look for a parcels array (top level or under data / ruian)
        foreach ($cand in @($obj, $obj['data'], $obj['ruian'])) {
            if ($cand -and $cand -is [Collections.IDictionary] -and $cand.ContainsKey('parcels')) { $pr = $cand['parcels']; if ($pr -is [Collections.IDictionary] -and $pr.ContainsKey('data')) { $pr = $pr['data'] }; if ($pr -is [Collections.IDictionary] -and $pr.ContainsKey('parcels')) { $pr = $pr['parcels'] }; if ($pr -is [Collections.IDictionary] -and $pr.ContainsKey('items')) { $pr = $pr['items'] }; $items = @($pr); break }
        }
    }
    foreach ($f in $items) {
        if (-not ($f -is [Collections.IDictionary])) { continue }
        $pr = $f; $ring = $null
        if ($f.ContainsKey('properties')) { $pr = $f['properties'] }
        if ($f.ContainsKey('geometry') -and $f['geometry'] -is [Collections.IDictionary]) {
            $g = $f['geometry']
            if ($g.ContainsKey('coordinates')) { $ring = $g['coordinates'][0] } elseif ($g.ContainsKey('rings')) { $ring = $g['rings'][0] }
        }
        foreach ($rk in 'ring_wgs84', 'ring', 'rings', 'wgs84_ring', 'coordinates') { if (-not $ring -and $f.ContainsKey($rk)) { $ring = $f[$rk]; if ($ring[0][0] -is [Collections.IEnumerable] -and -not ($ring[0][0] -is [string])) { $ring = $ring[0] } } }
        if ($ring -and $ring.Count -gt 0 -and ($ring[0] -is [string])) { $conv = @(); foreach ($s in $ring) { $q = ([string]$s).Trim() -split '\s+'; if ($q.Count -ge 2) { $conv += , @([double]::Parse($q[0], [Globalization.CultureInfo]::InvariantCulture), [double]::Parse($q[1], [Globalization.CultureInfo]::InvariantCulture)) } }; $ring = $conv }
        if (-not $ring -or $ring.Count -lt 4) { continue }
        $num = $null
        if ($pr.ContainsKey('kmenovecislo')) { $num = [string]$pr['kmenovecislo']; if ($pr['poddelenicisla']) { $num += '/' + $pr['poddelenicisla'] } }
        elseif ($pr.ContainsKey('parcel')) { $num = [string]$pr['parcel'] }
        elseif ($pr.ContainsKey('number')) { $num = [string]$pr['number'] }
        elseif ($pr.ContainsKey('cislo')) { $num = [string]$pr['cislo'] }
        function Pv($names) { foreach ($n in $names) { if ($pr.ContainsKey($n) -and $null -ne $pr[$n]) { return $pr[$n] } }; return $null }
        $res += , @{ num = $num; area = (Pv 'vymeraparcely', 'area_m2', 'area'); druh = (Pv 'druhpozemkukod', 'druh_pozemku_kod', 'druh_kod', 'druh'); vyuziti = (Pv 'zpusobyvyuzitipozemku', 'zpusob_vyuziti_kod', 'vyuziti_kod', 'vyuziti'); role = (Pv 'role', 'c'); ring = $ring }
    }
    return $res
}
function Get-ParcelRole($p, $ptsM) {
    if ($p.role) { if ([string]$p.role -eq 'candidate-own') { return 'own-other' }; return [string]$p.role }
    if (Test-PointInRing 0 0 $ptsM) { return 'house' }
    $druh = [int]($p.druh -as [int]); $use = [int]($p.vyuziti -as [int])
    $cx = ($ptsM | ForEach-Object { $_[0] } | Measure-Object -Average).Average; $cy = ($ptsM | ForEach-Object { $_[1] } | Measure-Object -Average).Average
    $near = [Math]::Sqrt($cx * $cx + $cy * $cy) -lt 40
    switch ($druh) {
        11 { return 'stream' }
        10 { return 'forest' }
        5 { if ($near) { return 'garden' } else { return 'neighbour' } }
        13 { if ($near) { return 'house' } else { return 'neighbour' } }
        14 { if ($use -in 13, 15, 16, 17) { return 'road' } else { return 'neighbour' } }
        default { return 'neighbour' }
    }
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

# ---------- serialize (compact, invariant culture) ----------
function Js([string]$v) { return ($v -replace '\\', '\\' -replace '"', '\"' -replace "[\r\n\t]", ' ') }
function Feat-Json($f) {
    $parts = @('"k":"' + (Js $f.k) + '"')
    if ($f.Contains('n') -and $f.n) { $parts += '"n":"' + (Js ([string]$f.n)) + '"' }
    if ($f.Contains('c') -and $f.c) { $parts += '"c":"' + (Js ([string]$f.c)) + '"' }
    if ($f.Contains('a')) { $parts += '"a":' + (Fmt $f.a) }
    $parts += '"g":"' + $f.g + '"'
    $pp = ($f.p | ForEach-Object { '[' + (Fmt $_[0]) + ',' + (Fmt $_[1]) + ']' }) -join ','
    $parts += '"p":[' + $pp + ']'
    return '{' + ($parts -join ',') + '}'
}

# ---------- run ----------
$notes = @()
$plotRes = Get-OverpassCached $plotQl 'plot.osm.json'
$plotEl = (Parse-Json $plotRes.text)['elements']
$hoodRes = Get-OverpassCached $hoodQl 'hood.osm.json'
$hoodDoc = Parse-Json $hoodRes.text
$hoodEl = $hoodDoc['elements']

$pf = Build-View $plotEl $PLOT_EXT 'plot'
$hf = Build-View $hoodEl $HOOD_EXT 'hood'
$pois = Build-Pois $hoodEl

$parcelCount = 0
$parcels = @(Read-ParcelInput)
foreach ($p in $parcels) {
    $pts = New-Object Collections.ArrayList
    foreach ($c in $p.ring) { [void]$pts.Add((Proj $c[1] $c[0])) }
    $pts = $pts.ToArray()
    if ($pts.Count -gt 1 -and (Same $pts[0] $pts[$pts.Count - 1])) { $pts = $pts[0..($pts.Count - 2)] }
    $role = Get-ParcelRole $p $pts
    $c2 = Clip-Poly $pts $PLOT_EXT; if ($c2.Count -lt 3) { continue }
    $feat = [ordered]@{ k = 'parcel'; n = $p.num; c = $role }
    if ($null -ne $p.area) { $feat.a = [int]$p.area }
    $feat.g = 'poly'; $feat.p = (Round-Pts $c2 1)
    [void]$pf.Add($feat); $parcelCount++
}

$plotJ = ($pf | ForEach-Object { Feat-Json $_ }) -join ",`n"
$hoodJ = ($hf | ForEach-Object { Feat-Json $_ }) -join ",`n"
$poiJ = ($pois | ForEach-Object { '{"name":"' + (Js ([string]$_.name)) + '","cat":"' + $_.cat + '","x":' + (Fmt $_.x) + ',"y":' + (Fmt $_.y) + ',"dist_m":' + $_.dist_m + '}' }) -join ",`n"
$attr = [string][char]0xA9 + ' OpenStreetMap contributors (ODbL)'
if ($parcelCount) { $attr += '; parcels ' + [char]0xA9 + ' ' + [char]0x10C + [char]0xDA + 'ZK' }
$json = '{"origin":{"lat":' + (FmtGeo $Lat) + ',"lon":' + (FmtGeo $Lon) + "},`n" +
    '"plot":{"extent_m":' + $PLOT_EXT + ',"features":[' + "`n$plotJ`n]},`n" +
    '"hood":{"extent_m":' + $HOOD_EXT + ',"features":[' + "`n$hoodJ`n]},`n" +
    '"pois":[' + "`n$poiJ`n],`n" + '"attribution":"' + (Js $attr) + '"}'
if (-not (Test-Path -LiteralPath $OutDir)) { New-Item -ItemType Directory -Force -Path $OutDir | Out-Null }
$outPath = Join-Path $OutDir 'mapdata.json'
[IO.File]::WriteAllText($outPath, $json, (New-Object Text.UTF8Encoding($false)))
$kb = [Math]::Round((Get-Item -LiteralPath $outPath).Length / 1024, 1)
"mapdata.json: $kb KB; plot $($pf.Count) features ($parcelCount parcels), hood $($hf.Count) features, $($pois.Count) POIs; overpass $($plotRes.endpoint)"
