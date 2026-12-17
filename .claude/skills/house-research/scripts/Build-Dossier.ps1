<#
.SYNOPSIS
  Assemble dossier.json and render index.html for one house (contract house-dossier/1).
.DESCRIPTION
  Reads <HouseDir>\narrative.json and the optional <HouseDir>\data\{mapdata,access,comps,registry,cadastre}.json,
  resolves the checklist / questions / calculator parameters against assets\*.json, writes <HouseDir>\dossier.json,
  renders <HouseDir>\index.html from assets\template\ (one self-contained file) and runs Test-Dossier.ps1.
  Deterministic: same inputs give the same bytes, except the generated date.
.PARAMETER Publishable
  Strip private registry detail from the embedded data (owner_entity of non-legal-entity owners, owner_count,
  restrictions, other_records, price_records) and apply <HouseDir>\forbidden-names.txt (optional fallback) in the test.
.PARAMETER ForbiddenNames
  Private names the page must not contain (case-insensitive), passed to Test-Dossier on every run. Give them on the command
  line only, never on disk. Under powershell -File separate several names with ';' (e.g. -ForbiddenNames 'Name One;Name Two').
.PARAMETER ArchiveDir
  Where a publishable build that passes Test-Dossier is also stored as HTML: <ArchiveDir>\<slug>\<yyyy-MM-dd>.html plus
  latest.html. Default: <repo>\dossiers (git-ignored, local only, never committed or pushed; only -Publishable builds are archived).
.PARAMETER NoArchive
  Skip the HTML archive copy.
#>
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$HouseDir,
  [switch]$Publishable,
  [string[]]$ForbiddenNames = @(),
  [string]$ArchiveDir,
  [switch]$NoArchive
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Web.Extensions
$SkillRoot = Split-Path -Parent $PSScriptRoot
$Assets = Join-Path $SkillRoot 'assets'
$Tpl = Join-Path $Assets 'template'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$ser = New-Object System.Web.Script.Serialization.JavaScriptSerializer
$ser.MaxJsonLength = [int]::MaxValue
$ser.RecursionLimit = 200

function Read-DjText([string]$p) { return ([IO.File]::ReadAllText($p, $utf8)).Replace("`r`n", "`n") }
function Read-DjJson([string]$p) { return $ser.DeserializeObject((Read-DjText $p)) }
function ConvertTo-DjJson($o) { return $ser.Serialize($o) }
function Test-Has($d, [string]$k) { if ($d -is [System.Collections.Generic.Dictionary[string,object]]) { return $d.ContainsKey($k) }; if ($d -is [System.Collections.IDictionary]) { return $d.Contains($k) }; return $false }
function Get-Dig($d, [string[]]$path, $fallback) {
  $cur = $d
  foreach ($k in $path) { if (Test-Has $cur $k) { $cur = $cur[$k] } else { return $fallback } }
  if ($null -eq $cur) { return $fallback }
  return $cur
}
function Merge-DjInto($target, $over) {
  foreach ($k in @($over.Keys)) {
    if ((Test-Has $target $k) -and ($target[$k] -is [System.Collections.IDictionary]) -and ($over[$k] -is [System.Collections.IDictionary])) { Merge-DjInto $target[$k] $over[$k] }
    else { $target[$k] = $over[$k] }
  }
}
function ConvertTo-HtmlAttr([string]$s) { return $s.Replace('&', '&amp;').Replace('"', '&quot;').Replace('<', '&lt;').Replace('>', '&gt;') }

$HouseDir = (Resolve-Path -LiteralPath $HouseDir).Path
$narrPath = Join-Path $HouseDir 'narrative.json'
if (-not (Test-Path -LiteralPath $narrPath)) { throw "narrative.json not found in $HouseDir" }
$narr = Read-DjJson $narrPath
if (-not (Test-Has $narr 'meta')) { throw 'narrative.json has no meta block' }
$problems = New-Object System.Collections.ArrayList

# ---- data files (optional) ----
$data = [ordered]@{}
foreach ($pair in @(@('map', 'mapdata'), @('access', 'access'), @('comps', 'comps'), @('registry', 'registry'), @('cadastre', 'cadastre'))) {
  $p = Join-Path (Join-Path $HouseDir 'data') ($pair[1] + '.json')
  if (Test-Path -LiteralPath $p) {
    try { $data[$pair[0]] = Read-DjJson $p } catch { [void]$problems.Add("data\$($pair[1]).json is not valid JSON: $($_.Exception.Message)") }
  }
}
if ($Publishable -and $data.Contains('registry') -and (Test-Has $data['registry'] 'parcels')) {
  $legal = @('city', 'state', 'company')
  foreach ($k in @($data['registry']['parcels'].Keys)) {
    $pr = $data['registry']['parcels'][$k]
    if ($legal -notcontains $pr['owner_type']) { $pr['owner_entity'] = $null }
    foreach ($drop in @('owner_count', 'restrictions', 'other_records', 'price_records')) { if (Test-Has $pr $drop) { [void]$pr.Remove($drop) } }
  }
}

# ---- checklist ----
$groupTitles = [ordered]@{
  'documents'         = [ordered]@{ en = 'Documents to demand from the seller'; cs = 'Dokumenty k vyžádání od prodávajícího' }
  'offices'           = [ordered]@{ en = 'Offices to ask'; cs = 'Úřady, na které se obrátit' }
  'inspections'       = [ordered]@{ en = 'Inspections to order'; cs = 'Prohlídky a měření k objednání' }
  'finance-insurance' = [ordered]@{ en = 'Bank and insurance'; cs = 'Banka a pojištění' }
  'contract'          = [ordered]@{ en = 'Contract clauses'; cs = 'Smluvní ujednání' }
}
$ckBasePath = Join-Path $Assets 'checklist-base.json'
$baseById = @{}
if (Test-Path -LiteralPath $ckBasePath) { foreach ($i in @(Read-DjJson $ckBasePath)) { $baseById[$i['id']] = $i } }
$ckN = Get-Dig $narr @('checklist') $null
$ckItems = New-Object System.Collections.ArrayList
$missing = New-Object System.Collections.ArrayList
if ($ckN) {
  foreach ($id in @(Get-Dig $ckN @('select') @())) {
    if ($baseById.ContainsKey($id)) { [void]$ckItems.Add($baseById[$id]) } else { [void]$missing.Add($id) }
  }
  foreach ($e in @(Get-Dig $ckN @('extra') @())) { [void]$ckItems.Add($e) }
  foreach ($g in @(Get-Dig $ckN @('groups') @())) { $groupTitles[$g['id']] = $g['title'] }
}
if ($missing.Count) { [void]$problems.Add("checklist.select ids not found in assets\checklist-base.json: " + ($missing -join ', ')) }
$ckOut = New-Object System.Collections.ArrayList
foreach ($i in $ckItems) {
  $cost = $null; if (Test-Has $i 'cost') { $cost = $i['cost'] }
  $when = @(); if (Test-Has $i 'when') { $when = @($i['when']) }
  [void]$ckOut.Add([ordered]@{ id = $i['id']; group = $i['group']; when = $when; what = $i['what']; why = $i['why']; cost = $cost })
}
$ckGroups = New-Object System.Collections.ArrayList
foreach ($gid in @($groupTitles.Keys)) {
  if (@($ckOut | Where-Object { $_['group'] -eq $gid }).Count -gt 0) { [void]$ckGroups.Add([ordered]@{ id = $gid; title = $groupTitles[$gid] }) }
}
foreach ($i in $ckOut) { if (-not $groupTitles.Contains($i['group'])) { [void]$problems.Add("checklist item '$($i['id'])' uses group '$($i['group'])' without a title (add it to checklist.groups)") } }
$legacy = $false; if ($ckN -and (Test-Has $ckN 'legacyDbKeys') -and $ckN['legacyDbKeys'] -eq $true) { $legacy = $true }
$ckRes = [ordered]@{ groups = @($ckGroups); items = @($ckOut); legacyDbKeys = $legacy }

# ---- questions ----
$qBase = @{}
$qBasePath = Join-Path $Assets 'questions-base.json'
if (Test-Path -LiteralPath $qBasePath) { foreach ($q in @(Read-DjJson $qBasePath)) { $qBase[$q['id']] = $q } }
$qList = New-Object System.Collections.ArrayList
$qN = Get-Dig $narr @('questions') $null
if ($qN) {
  foreach ($id in @(Get-Dig $qN @('select') @())) { if ($qBase.ContainsKey($id)) { [void]$qList.Add($qBase[$id]['text']) } else { [void]$problems.Add("questions.select id not found in assets\questions-base.json: $id") } }
  foreach ($t in @(Get-Dig $qN @('items') @())) { [void]$qList.Add($t) }
}

# ---- calculator ----
$calRes = $null
$calN = Get-Dig $narr @('energy', 'calculator') $null
if ($calN -and (Test-Has $calN 'areaM2')) {
  $defs = $null
  $defPath = Join-Path $Assets 'energy-defaults.json'
  if (Test-Path -LiteralPath $defPath) { $defs = Read-DjJson $defPath }
  function Get-Def([string]$key, $fallback) { return (Get-Dig $defs @($key, 'value') $fallback) }
  $band = 'insulated_walls_other_unknown'; if (Test-Has $calN 'heatBand') { $band = $calN['heatBand'] }
  $hb = Get-Dig (Get-Def 'heat_demand_by_insulation' $null) @($band) $null
  if (-not $hb) { $hb = [ordered]@{ low = 65; mid = 90; high = 125 } }
  $appl = Get-Def 'appliances_kwh_by_household_size' $null
  if (-not $appl) { $appl = [ordered]@{ '1' = 1500; '2' = 2300; '3' = 3000; '4' = 3500; '5' = 4000 } }
  $fixedYear = Get-Def 'fixed_charges_default_yearly' 6900
  $calRes = [ordered]@{
    areaM2           = $calN['areaM2']
    heatedShare      = (Get-Def 'heated_area_share_of_usable_area' 1.0)
    household        = [ordered]@{ min = 1; max = 5; default = 1 }
    useFactor        = [ordered]@{ '1' = (Get-Def 'heating_use_factor_one_person' 0.7); '2' = 0.85; 'default' = 1.0 }
    heatDemand       = [ordered]@{ values = @($hb['low'], $hb['mid'], $hb['high']); default = $hb['mid'] }
    scop             = [ordered]@{ min = 2.5; max = 4.5; step = 0.05; default = (Get-Dig (Get-Def 'scop_air_water_radiators' $null) @('mid') 3.25) }
    price            = [ordered]@{ min = 1; max = 12; step = 0.1; default = (Get-Def 'electricity_price_blended_hp_tariff' 4.0) }
    fixedMonthly     = [ordered]@{ min = 0; max = 3000; step = 25; default = [math]::Round($fixedYear / 12) }
    hotWater         = [ordered]@{ kwhPerPerson = (Get-Def 'dhw_electric_kwh_per_person' 760); standingKwh = (Get-Def 'dhw_standing_loss' 200); hpCop = (Get-Def 'dhw_heat_pump_water_heater_cop' 3.0); default = 'boiler' }
    appliancesKwh    = $appl
    pv               = [ordered]@{ max = 10; step = 0.5; default = 0; yieldKwhPerKwp = (Get-Def 'pv_yield' 1000); selfUse = (Get-Dig (Get-Def 'pv_self_use_share' $null) @('no_battery') 0.35); exportCzkPerKwh = (Get-Def 'electricity_export_price' 1.8) }
    scaleMaxCzkMonth = 5000
  }
  if (Test-Has $calN 'claimCzkMonth') { $calRes['claimCzkMonth'] = $calN['claimCzkMonth'] }
  if (Test-Has $calN 'claimLabel') { $calRes['claimLabel'] = $calN['claimLabel'] }
  if (Test-Has $calN 'overrides') { Merge-DjInto $calRes $calN['overrides'] }
}

# ---- assemble dossier.json ----
$generated = (Get-Date).ToString('yyyy-MM-dd', [Globalization.CultureInfo]::InvariantCulture)
$resolved = [ordered]@{ calculator = $calRes; checklist = $ckRes; questions = @($qList) }
$dossier = [ordered]@{ contract = 'house-dossier/1'; generated = $generated; narrative = $narr; data = $data; resolved = $resolved }
$json = (ConvertTo-DjJson $dossier).Replace('<', '<')
[IO.File]::WriteAllText((Join-Path $HouseDir 'dossier.json'), $json, $utf8)

# ---- render index.html ----
$shell = Read-DjText (Join-Path $Tpl 'shell.html')
$css = Read-DjText (Join-Path $Tpl 'styles.css')
$app = Read-DjText (Join-Path $Tpl 'app.js')
$meta = $narr['meta']
$brand = [string](Get-Dig $meta @('brand') (Get-Dig $meta @('title') 'House'))
$desc = [string](Get-Dig $meta @('description') ($brand + ' due-diligence dossier'))
$html = $shell.Replace('{{TITLE}}', (ConvertTo-HtmlAttr ($brand + ' dossier'))).Replace('{{DESCRIPTION}}', (ConvertTo-HtmlAttr $desc))
$html = $html.Replace('{{CSS}}', $css.TrimEnd()).Replace('{{APP}}', $app.TrimEnd()).Replace('{{DOSSIER}}', $json)
[IO.File]::WriteAllText((Join-Path $HouseDir 'index.html'), $html, $utf8)

# ---- summary + test ----
$nPar = 0; if ($data.Contains('map')) { foreach ($f in $data['map']['plot']['features']) { if ($f['k'] -eq 'parcel') { $nPar++ } } }
$nRoutes = 0; if ($data.Contains('access')) { $nRoutes = @($data['access']['routes']).Count }
$nComps = 0; if ($data.Contains('comps')) { $nComps = @($data['comps']['listings']).Count }
Write-Host ("Built {0}" -f $HouseDir)
Write-Host ("  data: {0}" -f (($data.Keys) -join ', '))
Write-Host ("  plot parcels {0}, routes {1}, comparables {2}, checklist items {3}, questions {4}, calculator {5}" -f $nPar, $nRoutes, $nComps, $ckOut.Count, $qList.Count, $(if ($calRes) { 'yes' } else { 'no' }))
Write-Host ("  dossier.json {0:N0} bytes, index.html {1:N0} bytes, generated {2}{3}" -f $json.Length, $html.Length, $generated, $(if ($Publishable) { ', publishable' } else { '' }))
foreach ($p in $problems) { Write-Host "  PROBLEM: $p" -ForegroundColor Red }
$names = @($ForbiddenNames | ForEach-Object { $_ -split '[;|]' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$fn = Join-Path $HouseDir 'forbidden-names.txt'
if (Test-Path -LiteralPath $fn) { $names += @(Get-Content -LiteralPath $fn -Encoding UTF8 | Where-Object { $_.Trim() }) }
& (Join-Path $PSScriptRoot 'Test-Dossier.ps1') -HouseDir $HouseDir -ForbiddenNames $names
$code = $LASTEXITCODE
if ($problems.Count -gt 0) { $code = 1 }

# ---- HTML archive: only publishable builds that passed every check ----
if (-not $NoArchive) {
  if (-not $Publishable) { Write-Host '  archive: skipped (not -Publishable)' }
  elseif ($code -ne 0) { Write-Host '  archive: skipped (checks failed)' -ForegroundColor Yellow }
  else {
    if (-not $ArchiveDir) { $ArchiveDir = Join-Path (Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $SkillRoot))) 'dossiers' }
    $slug = [string](Get-Dig $meta @('slug') (Split-Path -Leaf (Resolve-Path -LiteralPath $HouseDir).Path))
    $slug = ($slug.ToLowerInvariant() -replace '[^a-z0-9-]+', '-').Trim('-')
    $dir = Join-Path $ArchiveDir $slug
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $dated = Join-Path $dir ($generated + '.html')
    [IO.File]::WriteAllText($dated, $html, $utf8)
    [IO.File]::WriteAllText((Join-Path $dir 'latest.html'), $html, $utf8)
    Write-Host ("  archive: {0} (+ latest.html)" -f $dated)
  }
}
exit $code
