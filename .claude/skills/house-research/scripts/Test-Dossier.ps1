<#
.SYNOPSIS
  Validate a built dossier (contract house-dossier/1). Exit code 0 = pass, 1 = errors.
.DESCRIPTION
  Checks narrative.json / dossier.json against references\data-contract.md and index.html against the hosting rules.
.PARAMETER ForbiddenNames
  Names that must not appear anywhere (case-insensitive). <HouseDir>\forbidden-names.txt is read as well when present.
#>
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$HouseDir,
  [string[]]$ForbiddenNames = @()
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Web.Extensions
$utf8 = New-Object System.Text.UTF8Encoding($false)
$ser = New-Object System.Web.Script.Serialization.JavaScriptSerializer
$ser.MaxJsonLength = [int]::MaxValue
$ser.RecursionLimit = 200
$HouseDir = (Resolve-Path -LiteralPath $HouseDir).Path
$errs = New-Object System.Collections.ArrayList
$warns = New-Object System.Collections.ArrayList
function Fail([string]$m) { [void]$errs.Add($m) }
function Warn([string]$m) { [void]$warns.Add($m) }
function Test-Has($d, [string]$k) { if ($d -is [System.Collections.Generic.Dictionary[string,object]]) { return $d.ContainsKey($k) }; if ($d -is [System.Collections.IDictionary]) { return $d.Contains($k) }; return $false }
function Get-V($d, [string]$k) { if (Test-Has $d $k) { return ,$d[$k] } return $null }
function Get-A($d, [string]$k) { if ((Test-Has $d $k) -and ($null -ne $d[$k])) { return @($d[$k]) } return @() }
function Test-Arr($a) { return (($a -is [System.Array]) -or ($a -is [System.Collections.IList])) }
function Read-TextFile([string]$p) { return [IO.File]::ReadAllText($p, $utf8) }

$TAGS = @('VERIFIED', 'LIKELY', 'UNVERIFIED', 'CLAIM', 'OBSERVED', 'ESTIMATE')
$STATUS = @('matches', 'contradicts', 'unverified', 'partly')
$LEVELS = @('high', 'medium-high', 'medium', 'low-medium', 'low', 'unknown')
$OWNERS = @('own', 'city', 'state', 'company', 'private', 'unknown')
$PARTKEYS = @('p', 'sm', 'an', 'ul', 'ol', 'table', 'box')

function Test-RichText([string]$s, [string]$path) {
  foreach ($m in [regex]::Matches($s, '\{([A-Za-z]+)\}')) {
    $tok = $m.Groups[1].Value
    if ($path -like 'footer.*' -and $tok -ceq 'd') { continue }   # data-contract: {d} in footer = meta.asOf
    if ($TAGS -notcontains $tok) { Fail "${path}: unknown inline token {$tok}" } }
  if (([regex]::Matches($s, '\*\*')).Count % 2 -ne 0) { Fail "${path}: unbalanced ** bold markers" }
  if ($s -match '<[a-zA-Z/]') { Fail "${path}: contains HTML (use plain text, **bold** and {TAG} tokens only)" }
}
function Test-Bi($o, [string]$path, [switch]$Optional) {
  if ($null -eq $o) { if (-not $Optional) { Fail "${path}: missing bilingual text {en, cs}" }; return }
  if (-not ($o -is [System.Collections.IDictionary])) { Fail "${path}: must be an object {en, cs}"; return }
  foreach ($l in @('en', 'cs')) {
    $v = Get-V $o $l
    if (-not ($v -is [string]) -or [string]::IsNullOrWhiteSpace($v)) { Fail "${path}.${l}: missing or empty" } else { Test-RichText $v "$path.$l" }
  }
}
function Test-Val($o, [string]$path) {
  if ($o -is [string]) { if ([string]::IsNullOrWhiteSpace($o)) { Fail "${path}: empty" }; return }
  Test-Bi $o $path
}
function Test-Str($o, [string]$path, [switch]$Optional) {
  if ($null -eq $o) { if (-not $Optional) { Fail "${path}: missing" }; return }
  if (-not ($o -is [string]) -or [string]::IsNullOrWhiteSpace($o)) { Fail "${path}: must be a non-empty string" }
}
function Test-Enum($o, [string[]]$allowed, [string]$path) {
  if ($null -eq $o) { Fail "${path}: missing (one of $($allowed -join ', '))"; return }
  if ($allowed -cnotcontains $o) { Fail "${path}: '$o' is not one of $($allowed -join ', ')" }
}
function Test-Items($o, [string]$path, [scriptblock]$each) {
  if ($null -eq $o) { return }
  if (-not (Test-Arr $o)) { Fail "${path}: must be an array"; return }
  $i = 0; foreach ($x in $o) { & $each $x "$path[$i]"; $i++ }
}
function Test-ListItem($x, [string]$path) {
  if (($x -is [System.Collections.IDictionary]) -and (Test-Has $x 't')) { Test-Bi $x['t'] "$path.t"; Test-Bi $x['x'] "$path.x" } else { Test-Bi $x $path }
}
function Test-Table($t, [string]$path) {
  if (-not ($t -is [System.Collections.IDictionary]) -or -not (Test-Arr (Get-V $t 'cols')) -or -not (Test-Arr (Get-V $t 'rows'))) { Fail "${path}: table needs cols[] and rows[]"; return }
  $n = @($t['cols']).Count
  $i = 0; foreach ($c in $t['cols']) { Test-Bi (Get-V $c 'h') "$path.cols[$i].h"; $i++ }
  $r = 0
  foreach ($row in $t['rows']) {
    if (-not (Test-Arr $row) -or @($row).Count -ne $n) { Fail "${path}.rows[$r]: needs exactly $n cells" }
    else { $c = 0; foreach ($cell in $row) { if ($cell -is [System.Collections.IDictionary]) { Test-Bi $cell "$path.rows[$r][$c]" } elseif (-not (($cell -is [string]) -or ($cell -is [ValueType]) -or ($null -eq $cell))) { Fail "${path}.rows[$r][$c]: cell must be text, number or {en, cs}" }; $c++ } }
    $r++
  }
}
function Test-Block($b, [string]$path) {
  if (-not ($b -is [System.Collections.IDictionary])) { Fail "${path}: block must be an object"; return }
  if (Test-Has $b 'h') { Test-Bi $b['h'] "$path.h" }
  $parts = Get-V $b 'parts'
  if (-not (Test-Arr $parts)) { Fail "${path}.parts: must be an array"; return }
  $i = 0
  foreach ($p in $parts) {
    $pp = "$path.parts[$i]"; $i++
    $keys = @($p.Keys)
    if ($keys.Count -ne 1 -or $PARTKEYS -cnotcontains $keys[0]) { Fail "${pp}: exactly one of $($PARTKEYS -join ', ') expected"; continue }
    $k = $keys[0]; $v = $p[$k]
    switch ($k) {
      { $_ -in 'p', 'sm', 'an' } { Test-Bi $v "$pp.$k" }
      { $_ -in 'ul', 'ol' } { if (-not (Test-Arr $v)) { Fail "$pp.${k}: must be an array" } else { $j = 0; foreach ($x in $v) { Test-ListItem $x "$pp.$k[$j]"; $j++ } } }
      'table' { Test-Table $v "$pp.table" }
      'box' { Test-Bi (Get-V $v 'title') "$pp.box.title"; Test-Bi (Get-V $v 'text') "$pp.box.text" }
    }
  }
}
function Test-Columns($cols, [string]$path) {
  if ($null -eq $cols) { return }
  if (-not (Test-Arr $cols) -or @($cols).Count -lt 1 -or @($cols).Count -gt 2) { Fail "${path}: columns must be an array of 1 or 2 columns"; return }
  $i = 0; foreach ($c in $cols) { if (-not (Test-Arr $c)) { Fail "${path}[$i]: a column is an array of blocks" } else { $j = 0; foreach ($b in $c) { Test-Block $b "$path[$i][$j]"; $j++ } }; $i++ }
}

# ---------- narrative ----------
$narrPath = Join-Path $HouseDir 'narrative.json'
$dosPath = Join-Path $HouseDir 'dossier.json'
$htmlPath = Join-Path $HouseDir 'index.html'
$narr = $null; $dos = $null
if (-not (Test-Path -LiteralPath $narrPath)) { Fail 'narrative.json not found' }
else { try { $narr = $ser.DeserializeObject((Read-TextFile $narrPath)) } catch { Fail "narrative.json is not valid JSON: $($_.Exception.Message)" } }
if (Test-Path -LiteralPath $dosPath) { try { $dos = $ser.DeserializeObject((Read-TextFile $dosPath)) } catch { Fail "dossier.json is not valid JSON: $($_.Exception.Message)" } } else { Fail 'dossier.json not found (run Build-Dossier.ps1)' }

if ($narr) {
  if ((Get-V $narr 'contract') -ne 'house-dossier/1') { Fail "contract: must be 'house-dossier/1'" }
  $topKeys = @('contract', 'meta', 'header', 'map', 'claims', 'flags', 'risks', 'legal', 'energy', 'market', 'hood', 'checklist', 'questions', 'assessment', 'sources', 'footer')
  foreach ($k in @($narr.Keys)) { if ($topKeys -cnotcontains $k) { Fail "narrative: unknown top-level field '$k' (do not invent fields)" } }
  $meta = Get-V $narr 'meta'
  if (-not $meta) { Fail 'meta: missing' } else {
    $slug = Get-V $meta 'slug'
    if (-not ($slug -is [string]) -or $slug -cnotmatch '^[a-z0-9]+(-[a-z0-9]+)*$') { Fail 'meta.slug: ASCII kebab case required' }
    Test-Str (Get-V $meta 'brand') 'meta.brand'; Test-Str (Get-V $meta 'title') 'meta.title'
    $ao = Get-V $meta 'asOf'; if (-not ($ao -is [string]) -or $ao -notmatch '^\d{4}-\d{2}-\d{2}$') { Fail 'meta.asOf: YYYY-MM-DD required' }
    $ds = Get-V $meta 'description'; Test-Str $ds 'meta.description'; if (($ds -is [string]) -and $ds.Length -gt 700) { Fail 'meta.description: longer than 700 characters' }
  }
  $hd = Get-V $narr 'header'
  if (-not $hd) { Fail 'header: missing' } else {
    Test-Bi (Get-V $hd 'finding') 'header.finding'; Test-Bi (Get-V $hd 'meta') 'header.meta'
    $kf = Get-V $hd 'keyFigures'
    if (-not (Test-Arr $kf) -or @($kf).Count -lt 3 -or @($kf).Count -gt 8) { Fail 'header.keyFigures: 3 to 8 items required' }
    else { Test-Items $kf 'header.keyFigures' { param($x, $p) Test-Val (Get-V $x 'value') "$p.value"; Test-Bi (Get-V $x 'label') "$p.label" } }
  }
  $mp = Get-V $narr 'map'
  if ($mp) { foreach ($k in @('hatch', 'intro', 'houseInfo', 'towerNote')) { if (Test-Has $mp $k) { Test-Bi $mp[$k] "map.$k" } } }
  $sec = Get-V $narr 'claims'
  if ($sec) { if (Test-Has $sec 'intro') { Test-Bi $sec['intro'] 'claims.intro' }
    Test-Items (Get-V $sec 'rows') 'claims.rows' { param($x, $p) Test-Bi (Get-V $x 'topic') "$p.topic"; Test-Bi (Get-V $x 'listing') "$p.listing"; Test-Bi (Get-V $x 'record') "$p.record"; Test-Enum (Get-V $x 'status') $STATUS "$p.status"; Test-Enum (Get-V $x 'conf') $TAGS "$p.conf" } } else { Warn 'claims: section missing (renders as not available)' }
  $sec = Get-V $narr 'flags'
  if ($sec) { Test-Items (Get-V $sec 'items') 'flags.items' { param($x, $p) Test-Bi (Get-V $x 'title') "$p.title"; Test-Bi (Get-V $x 'text') "$p.text"; Test-Enum (Get-V $x 'conf') $TAGS "$p.conf" } } else { Warn 'flags: section missing' }
  $sec = Get-V $narr 'risks'
  if ($sec) { if (Test-Has $sec 'intro') { Test-Bi $sec['intro'] 'risks.intro' }
    Test-Items (Get-V $sec 'rows') 'risks.rows' { param($x, $p) Test-Bi (Get-V $x 'risk') "$p.risk"; Test-Enum (Get-V $x 'level') $LEVELS "$p.level"; Test-Bi (Get-V $x 'evidence') "$p.evidence"; Test-Enum (Get-V $x 'conf') $TAGS "$p.conf"
      if (-not (Test-Has $x 'source') -and -not (Test-Has $x 'src')) { Fail "${p}: needs source (text) or src (source ids)" } } } else { Warn 'risks: section missing' }
  $sec = Get-V $narr 'legal'
  if ($sec) {
    Test-Items (Get-V $sec 'parcels') 'legal.parcels' { param($x, $p) Test-Str (Get-V $x 'n') "$p.n"; foreach ($k in @('role', 'druh', 'note')) { if (Test-Has $x $k) { Test-Bi $x[$k] "$p.$k" } } }
    Test-Items (Get-V $sec 'parcelTotals') 'legal.parcelTotals' { param($x, $p) if (-not (Test-Has $x 'lv')) { Fail "${p}.lv: missing" }; if (Test-Has $x 'note') { Test-Bi $x['note'] "$p.note" } }
    foreach ($k in @('parcelsTitle', 'parcelsNote')) { if (Test-Has $sec $k) { Test-Bi $sec[$k] "legal.$k" } }
    $rg = Get-V $sec 'registry'
    if ($rg) { Test-Enum (Get-V $rg 'conf') $TAGS 'legal.registry.conf'; Test-Items (Get-V $rg 'items') 'legal.registry.items' { param($x, $p) Test-ListItem $x $p } }
    Test-Columns (Get-V $sec 'columns') 'legal.columns'
  } else { Warn 'legal: section missing' }
  $sec = Get-V $narr 'energy'
  if ($sec) {
    $ph = Get-V $sec 'photos'
    if ($ph) { if (Test-Has $ph 'intro') { Test-Bi $ph['intro'] 'energy.photos.intro' }; Test-Items (Get-V $ph 'items') 'energy.photos.items' { param($x, $p) Test-Bi (Get-V $x 'text') "$p.text"; Test-Enum (Get-V $x 'conf') $TAGS "$p.conf" } }
    if (Test-Has $sec 'penb') { Test-Block $sec['penb'] 'energy.penb' }
    $cal = Get-V $sec 'calculator'
    if ($cal) {
      $a = Get-V $cal 'areaM2'; if (-not ($a -is [ValueType]) -or ($a -le 0)) { Fail 'energy.calculator.areaM2: positive number required' }
      foreach ($k in @('note', 'assumptions', 'claimLabel')) { if (Test-Has $cal $k) { Test-Bi $cal[$k] "energy.calculator.$k" } }
    } else { Warn 'energy.calculator: missing (calculator renders as not available)' }
    $rn = Get-V $sec 'renovation'
    if ($rn) { Test-Table (Get-V $rn 'table') 'energy.renovation.table'; if (Test-Has $rn 'note') { Test-Bi $rn['note'] 'energy.renovation.note' } }
  } else { Warn 'energy: section missing' }
  $sec = Get-V $narr 'market'
  $compIds = @{}
  if ($dos -and (Test-Has $dos 'data') -and (Test-Has $dos['data'] 'comps')) { foreach ($l in @($dos['data']['comps']['listings'])) { $compIds[[string]$l['id']] = 1 } }
  if ($sec) {
    foreach ($k in @('chartNote', 'an')) { if (Test-Has $sec $k) { Test-Bi $sec[$k] "market.$k" } }
    if (Test-Has $sec 'compare') { Test-Block $sec['compare'] 'market.compare' }
    Test-Items (Get-V $sec 'readComparables') 'market.readComparables' { param($x, $p) Test-Str (Get-V $x 'id') "$p.id"; Test-Bi (Get-V $x 'text') "$p.text"; if ($compIds.Count -gt 0 -and -not $compIds.ContainsKey([string](Get-V $x 'id'))) { Fail "${p}.id: '$(Get-V $x 'id')' is not a listing id in data\comps.json" } }
    Test-Items (Get-V $sec 'context') 'market.context' { param($x, $p) Test-Bi $x $p }
  } else { Warn 'market: section missing' }
  $sec = Get-V $narr 'hood'
  if ($sec) { Test-Columns (Get-V $sec 'columns') 'hood.columns' } else { Warn 'hood: section missing' }

  # checklist, questions
  $ckN = Get-V $narr 'checklist'
  $resCk = $null; if ($dos -and (Test-Has $dos 'resolved')) { $resCk = Get-V $dos['resolved'] 'checklist' }
  if ($ckN) {
    $seen = @{}
    $idRe = '^[a-z0-9][a-z0-9-]*$'
    foreach ($id in @(Get-A $ckN 'select')) { if ($id) { if ($id -cnotmatch $idRe) { Fail "checklist.select: id '$id' is not stable ASCII" }; if ($seen.ContainsKey($id)) { Fail "checklist: duplicate id '$id'" }; $seen[$id] = 1 } }
    $gids = @{}; foreach ($g in @(Get-A $ckN 'groups')) { if ($g) { Test-Str (Get-V $g 'id') 'checklist.groups[].id'; Test-Bi (Get-V $g 'title') "checklist.groups[$(Get-V $g 'id')].title"; $gids[[string](Get-V $g 'id')] = 1 } }
    Test-Items (Get-V $ckN 'extra') 'checklist.extra' { param($x, $p)
      $id = Get-V $x 'id'; if (-not ($id -is [string]) -or $id -cnotmatch $idRe) { Fail "${p}.id: stable ASCII id required (a-z, 0-9, -)" } elseif ($seen.ContainsKey($id)) { Fail "checklist: duplicate id '$id'" } else { $seen[$id] = 1 }
      Test-Str (Get-V $x 'group') "$p.group"; Test-Bi (Get-V $x 'what') "$p.what"; Test-Bi (Get-V $x 'why') "$p.why"
      if ($null -ne (Get-V $x 'cost')) { Test-Bi (Get-V $x 'cost') "$p.cost" } elseif (-not (Test-Has $x 'cost')) { Fail "${p}.cost: use null when there is no cost" } }
    if (-not $resCk) { Fail 'dossier.json: resolved.checklist missing' } else {
      $have = @{}; foreach ($i in @($resCk['items'])) { $have[[string]$i['id']] = 1 }
      foreach ($id in @(Get-A $ckN 'select')) { if ($id -and -not $have.ContainsKey($id)) { Fail "checklist.select: id '$id' does not exist in assets\checklist-base.json" } }
      foreach ($i in @($resCk['items'])) { Test-Bi $i['what'] "checklist item $($i['id']).what"; Test-Bi $i['why'] "checklist item $($i['id']).why"; if ($null -ne $i['cost']) { Test-Bi $i['cost'] "checklist item $($i['id']).cost" } }
      $gh = @{}; foreach ($g in @($resCk['groups'])) { $gh[[string]$g['id']] = 1 }
      foreach ($i in @($resCk['items'])) { if (-not $gh.ContainsKey([string]$i['group'])) { Fail "checklist item '$($i['id'])': group '$($i['group'])' has no title" } }
    }
  } else { Warn 'checklist: section missing' }
  $qN = Get-V $narr 'questions'
  if ($qN) { Test-Items (Get-V $qN 'items') 'questions.items' { param($x, $p) Test-Bi $x $p }
    $resQ = $null; if ($dos -and (Test-Has $dos 'resolved')) { $resQ = Get-V $dos['resolved'] 'questions' }
    if ($resQ) { $qi = 0; foreach ($q in @($resQ)) { Test-Bi $q "resolved.questions[$qi]"; $qi++ } } } else { Warn 'questions: section missing' }
  $sec = Get-V $narr 'assessment'
  if ($sec) {
    foreach ($k in @('risks', 'conditions')) { Test-Items (Get-V $sec $k) "assessment.$k" { param($x, $p) Test-Bi $x $p } }
    Test-Items (Get-V $sec 'negotiation') 'assessment.negotiation' { param($x, $p) Test-Bi (Get-V $x 'point') "$p.point"; Test-Bi (Get-V $x 'evidence') "$p.evidence" }
    if (Test-Has $sec 'intro') { Test-Bi $sec['intro'] 'assessment.intro' }
  } else { Warn 'assessment: section missing' }
  $sec = Get-V $narr 'sources'
  $srcIds = @{}
  if ($sec) {
    Test-Bi (Get-V $sec 'method') 'sources.method'
    $gi = 0
    foreach ($g in @(Get-A $sec 'groups')) {
      Test-Bi (Get-V $g 'title') "sources.groups[$gi].title"
      Test-Items (Get-V $g 'items') "sources.groups[$gi].items" { param($x, $p)
        $id = Get-V $x 'id'; Test-Str $id "$p.id"; if ($srcIds.ContainsKey([string]$id)) { Fail "${p}.id: duplicate source id '$id'" } else { $srcIds[[string]$id] = 1 }
        $u = Get-V $x 'url'; if (-not ($u -is [string]) -or $u -notmatch '^https?://') { Fail "${p}.url: http(s) URL required" }
        Test-Enum (Get-V $x 'conf') $TAGS "$p.conf"; if (Test-Has $x 'note') { Test-Bi $x['note'] "$p.note" } }
      $gi++
    }
    Test-Items (Get-V $sec 'gaps') 'sources.gaps' { param($x, $p) Test-Bi $x $p }
  } else { Warn 'sources: section missing' }
  # source references by id (claims.rows, flags.items, risks.rows)
  foreach ($pair in @(@('claims', 'rows'), @('flags', 'items'), @('risks', 'rows'))) {
    $s = Get-V $narr $pair[0]; if (-not $s) { continue }
    $i = 0; foreach ($x in @(Get-A $s $pair[1])) { foreach ($id in @(Get-A $x 'src')) { if ($id -and -not $srcIds.ContainsKey([string]$id)) { Fail "$($pair[0]).$($pair[1])[$i].src: unknown source id '$id'" } }; $i++ }
  }
  if (Test-Has $narr 'footer') { Test-Bi $narr['footer'] 'footer' }
}

# ---------- data files ----------
$dataDir = Join-Path $HouseDir 'data'
function Read-Data([string]$name) { $p = Join-Path $dataDir $name; if (-not (Test-Path -LiteralPath $p)) { return $null }; try { return $ser.DeserializeObject((Read-TextFile $p)) } catch { Fail "data\$name is not valid JSON"; return $null } }
$md = Read-Data 'mapdata.json'
if ($md) {
  if (-not (Test-Has $md 'origin') -or -not (Test-Has $md 'plot') -or -not (Test-Has $md 'hood')) { Fail 'data\mapdata.json: origin, plot and hood are required' }
  else { foreach ($v in @('plot', 'hood')) { if (-not (Test-Arr (Get-V $md[$v] 'features'))) { Fail "data\mapdata.json: $v.features must be an array" } } }
}
$ac = Read-Data 'access.json'
if ($ac) { if (-not (Test-Arr (Get-V $ac 'routes'))) { Fail 'data\access.json: routes[] required' } else { foreach ($r in $ac['routes']) { if (-not (Test-Arr (Get-V $r 'xy'))) { Fail "data\access.json: route '$(Get-V $r 'id')' has no xy" } } } }
$cp = Read-Data 'comps.json'
if ($cp) { if (-not (Test-Arr (Get-V $cp 'listings'))) { Fail 'data\comps.json: listings[] required' }; Test-Str (Get-V $cp 'source') 'data\comps.json source' }
$rgd = Read-Data 'registry.json'
if ($rgd -and (Test-Has $rgd 'parcels')) {
  foreach ($k in @($rgd['parcels'].Keys)) {
    $pr = $rgd['parcels'][$k]; $t = Get-V $pr 'owner_type'
    if ($OWNERS -cnotcontains $t) { Fail "data\registry.json parcel ${k}: owner_type '$t' is not one of $($OWNERS -join ', ')" }
    if ((Get-V $pr 'owner_entity') -and (@('own', 'private', 'unknown') -contains $t)) { Fail "data\registry.json parcel ${k}: owner_entity must be null for owner_type '$t' (no private names)" }
  }
}

# ---------- index.html ----------
if (-not (Test-Path -LiteralPath $htmlPath)) { Fail 'index.html not found' }
else {
  $html = Read-TextFile $htmlPath
  $size = (Get-Item -LiteralPath $htmlPath).Length
  if (-not $html.StartsWith('<!DOCTYPE html>')) { Fail 'index.html: must start with <!DOCTYPE html>' }
  if ($html -cnotmatch '<title>[^<]+</title>') { Fail 'index.html: missing <title>' }
  if ($html -cnotmatch '<meta name="claude:search" content="[^"]+">') { Fail 'index.html: missing meta claude:search' }
  if ($size -ge 2MB) { Fail "index.html: $size bytes, must be below 2 MB" }
  if (([regex]::Matches($html, '(?i)</script')).Count -ne 2) { Fail 'index.html: expected exactly two script blocks (data, app) and no stray </script' }
  $m = [regex]::Match($html, '(?s)<script type="application/json" id="dossier">(.*?)</script>')
  if (-not $m.Success) { Fail 'index.html: embedded dossier JSON block not found' }
  else {
    try { $emb = $ser.DeserializeObject($m.Groups[1].Value); if ((Get-V $emb 'contract') -ne 'house-dossier/1') { Fail 'embedded JSON: wrong contract' } } catch { Fail "embedded JSON does not parse: $($_.Exception.Message)" }
    if ($m.Groups[1].Value.Contains('<')) { Fail 'embedded JSON contains a raw < (must be written as <)' }
  }
  if (-not $html.TrimEnd().EndsWith('</html>')) { Fail 'index.html: must end with </html>' }
  if ($html.LastIndexOf('<script>') -lt $html.LastIndexOf('</main>')) { Fail 'index.html: the app script must come last, after </main>' }
  $outside = $html
  if ($m.Success) { $outside = $html.Replace($m.Value, '') }
  foreach ($rm in [regex]::Matches($outside, '(?i)(?:\bsrc\s*=\s*["'']?|url\(\s*["'']?|<link[^>]+href\s*=\s*["'']?)(https?:)?//([^/"''\s)]+)')) {
    $h = $rm.Groups[2].Value.ToLowerInvariant()
    if (@('fonts.googleapis.com', 'fonts.gstatic.com') -notcontains $h) { Fail "index.html: remote resource from $h (only fonts.googleapis.com and fonts.gstatic.com are allowed)" }
  }
  if ($outside -match '\bfetch\s*\(|XMLHttpRequest|\bimport\s*\(|navigator\.sendBeacon') { Fail 'index.html: network call found (fetch/XMLHttpRequest/import()/sendBeacon are not allowed)' }
  if ($outside -match '\beval\s*\(|new Function\s*\(') { Fail 'index.html: eval / new Function not allowed' }
  # forbidden names
  $names = @($ForbiddenNames | Where-Object { $_ })
  $fn = Join-Path $HouseDir 'forbidden-names.txt'
  if (Test-Path -LiteralPath $fn) { $names += @(Get-Content -LiteralPath $fn -Encoding UTF8 | Where-Object { $_.Trim() }) }
  $corpus = @($html)
  if (Test-Path -LiteralPath $narrPath) { $corpus += Read-TextFile $narrPath }
  if (Test-Path -LiteralPath $dosPath) { $corpus += Read-TextFile $dosPath }
  foreach ($n in $names) { foreach ($c in $corpus) { if ($c.IndexOf($n, [StringComparison]::OrdinalIgnoreCase) -ge 0) { Fail "forbidden name found: '$n'"; break } } }
}

# ---------- report ----------
Write-Host ('Test-Dossier: ' + $HouseDir)
foreach ($w in $warns) { Write-Host "  WARN  $w" -ForegroundColor Yellow }
foreach ($e in $errs) { Write-Host "  FAIL  $e" -ForegroundColor Red }
if ($errs.Count -eq 0) { Write-Host ("  PASS  {0} warnings" -f $warns.Count) -ForegroundColor Green; exit 0 }
Write-Host ("  {0} errors, {1} warnings" -f $errs.Count, $warns.Count) -ForegroundColor Red
exit 1
