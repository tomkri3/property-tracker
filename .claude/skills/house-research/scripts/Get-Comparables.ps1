# Get-Comparables.ps1 - asking-price comparables from reality.idnes.cz list pages (robots-allowed paths only).
# Never touches sreality (see docs/PLAN.md 10.5). Windows PowerShell 5.1 compatible. ASCII only.
# Output: <OutDir>\comps.json (shape: references/design.md)
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Municipality,
    [Parameter(Mandatory)][string]$Okres,
    [ValidateSet('house', 'flat')][string]$PropertyType = 'house',
    [Parameter(Mandatory)][double]$SubjectAreaM2,
    [Parameter(Mandatory)][double]$SubjectPriceCzk,
    [Parameter(Mandatory)][string]$OutDir,
    [int]$MaxPages = 8,
    [int]$MaxDetail = 10
)
$ErrorActionPreference = 'Stop'
[Threading.Thread]::CurrentThread.CurrentCulture = [Globalization.CultureInfo]::InvariantCulture
Import-Module (Join-Path $PSScriptRoot 'lib\HouseResearch.psm1') -Force
$ci = [Globalization.CultureInfo]::InvariantCulture
$base = 'https://reality.idnes.cz'
$script:lastReq = [DateTime]::Now.AddSeconds(-10)
$script:rng = New-Object Random

function ConvertTo-Slug([string]$s) {
    $d = $s.Normalize([Text.NormalizationForm]::FormD)
    $sb = New-Object Text.StringBuilder
    foreach ($ch in $d.ToCharArray()) {
        if ([Globalization.CharUnicodeInfo]::GetUnicodeCategory($ch) -ne [Globalization.UnicodeCategory]::NonSpacingMark) { [void]$sb.Append($ch) }
    }
    $t = $sb.ToString().ToLowerInvariant() -replace '[^a-z0-9]+', '-'
    return $t.Trim('-')
}
function Normalize-Text([string]$s) {
    if (-not $s) { return '' }
    $s = $s.Replace([string][char]0xA0, ' ').Replace([string][char]0x200D, '').Replace([string][char]0x202F, ' ')
    $s = [Net.WebUtility]::HtmlDecode($s)
    return ($s -replace '\s+', ' ').Trim()
}

# Polite single page fetch: >= 2 s + jitter between any two requests. Returns $null on 404.
function Get-IdnesPage([string]$Uri) {
    $attempt = 0
    while ($true) {
        $attempt++
        $wait = 2000 + $script:rng.Next(0, 1000) - [int]([DateTime]::Now - $script:lastReq).TotalMilliseconds
        if ($wait -gt 0) { Start-Sleep -Milliseconds $wait }
        $script:lastReq = [DateTime]::Now
        try {
            $req = [Net.HttpWebRequest]::Create($Uri)
            $req.UserAgent = 'house-research/1.0'
            $req.Timeout = 30000; $req.ReadWriteTimeout = 30000
            $req.AutomaticDecompression = [Net.DecompressionMethods]::GZip -bor [Net.DecompressionMethods]::Deflate
            $resp = $req.GetResponse()
            $reader = New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)
            $html = $reader.ReadToEnd(); $reader.Close()
            $final = $resp.ResponseUri.AbsoluteUri; $resp.Close()
            return @{ html = $html; uri = $final }
        } catch [Net.WebException] {
            $code = 0
            if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            if ($code -eq 404) { return $null }
            if ($code -eq 429 -or $code -eq 403) { throw "idnes answered $code - aborting politely: $Uri" }
            if ($attempt -ge 3) { throw "idnes request failed after $attempt attempts: $Uri :: $($_.Exception.Message)" }
            Start-Sleep -Seconds ([math]::Pow(2, $attempt))
        }
    }
}

function Read-Cards([string]$html) {
    $html = Normalize-Text $html
    $out = @()
    foreach ($m in [regex]::Matches($html, '(?s)<div class="c-products__item">(.*?)</article>')) {
        $b = $m.Groups[1].Value
        if ($b -match 'badges-tip__item[^>]*>\s*Tip regionu') { continue }
        $idm = [regex]::Match($b, 'href="(https://reality\.idnes\.cz/detail/[^"]*?/([0-9a-f]{24})/)"')
        if (-not $idm.Success) { continue }
        $title = Normalize-Text ([regex]::Match($b, '(?s)<h2 class="c-products__title">(.*?)</h2>').Groups[1].Value -replace '<[^>]+>', ' ')
        $loc = Normalize-Text ([regex]::Match($b, '(?s)<p class="c-products__info">(.*?)</p>').Groups[1].Value -replace '<[^>]+>', ' ')
        $pt = Normalize-Text ([regex]::Match($b, '(?s)<p class="c-products__price">\s*<strong>(.*?)</strong>').Groups[1].Value)
        $price = $null
        if ($pt -match 'K.') { $dg = $pt -replace '\D', ''; if ($dg) { $price = [double]$dg } }
        $area = $null; $plot = $null
        $am = [regex]::Match($title, '([\d ]+)\s*m.')
        if ($am.Success) { $area = [double](($am.Groups[1].Value) -replace '\D', '') }
        $pm = [regex]::Match($title, 'pozemkem\s+([\d ]+)\s*m.')
        if ($pm.Success) { $plot = [double](($pm.Groups[1].Value) -replace '\D', ''); if ($plot -le 1) { $plot = $null } }
        $sub = 'Rodinn' + [char]0xFD + ' d' + [char]0x16F + 'm'
        if ($title -match '(?i)chat|chalup|rekrea') { $sub = 'Chata nebo chalupa' }
        elseif ($title -match '(?i)bytu') { $dm = [regex]::Match($title, '\d\+(kk|\d)|atypick'); $sub = 'Byt ' + $dm.Value }
        $o = [ordered]@{ id = $idm.Groups[2].Value; url = $idm.Groups[1].Value; title = $title; locality = $loc
            area_m2 = $area; plot_m2 = $plot; price_czk = $price; czk_m2 = $null; subtype = $sub }
        if ($price -and $area -and $area -gt 0) { $o.czk_m2 = [math]::Round($price / $area) }
        $out += , $o
    }
    return , $out
}

# Crawl one list; returns @{ cards; urls }.
function Get-List([string]$StartUri) {
    $cards = @(); $urls = @(); $uri = $StartUri; $page = 0
    while ($page -lt $MaxPages) {
        $r = Get-IdnesPage $uri
        if (-not $r) { break }
        $urls += $uri
        $cards += Read-Cards $r.html
        $nm = [regex]::Match($r.html, '(?s)<a\s[^>]*?href="([^"]+)"[^>]*class="[^"]*paging__item next')
        if (-not $nm.Success) { $nm = [regex]::Match($r.html, '(?s)<a\s[^>]*class="[^"]*paging__item next[^"]*"[^>]*href="([^"]+)"') }
        if (-not $nm.Success) { break }
        $next = [Net.WebUtility]::HtmlDecode($nm.Groups[1].Value)
        if ($next.StartsWith('/')) { $next = $base + $next }
        if ($next -eq $uri) { break }
        $uri = $next; $page++
    }
    return @{ cards = $cards; urls = $urls }
}

function Get-Percentile([double[]]$sorted, [double]$p) {
    if ($sorted.Count -eq 0) { return $null }
    $pos = ($sorted.Count - 1) * $p; $lo = [math]::Floor($pos); $hi = [math]::Ceiling($pos)
    return [math]::Round($sorted[$lo] + ($sorted[$hi] - $sorted[$lo]) * ($pos - $lo))
}
function Get-Stats($items, $lo, $hi) {
    $sel = @($items | Where-Object { $_.czk_m2 -and $_.area_m2 -and (($null -eq $lo) -or ($_.area_m2 -ge $lo -and $_.area_m2 -le $hi)) })
    $v = @($sel | ForEach-Object { [double]$_.czk_m2 } | Sort-Object)
    $pv = @($sel | Where-Object { $_.price_czk } | ForEach-Object { [double]$_.price_czk } | Sort-Object)
    $s = [ordered]@{}
    if ($null -ne $lo) { $s.lo = $lo; $s.hi = $hi }
    $s.n = $v.Count; $s.p25 = Get-Percentile $v 0.25; $s.median = Get-Percentile $v 0.5; $s.p75 = Get-Percentile $v 0.75; $s.median_price = Get-Percentile $pv 0.5
    return $s
}

# ---------- run ----------
$typeSlug = if ($PropertyType -eq 'house') { 'domy' } else { 'byty' }
$munSlug = ConvertTo-Slug $Municipality; $okrSlug = ConvertTo-Slug $Okres
$notes = @()
$allUrls = @()

# 1. municipality list: canonical "<mun>-okres-<okres>" first, then bare slug (idnes redirects it to the canonical one)
$munList = $null
foreach ($cand in @("$munSlug-okres-$okrSlug", $munSlug)) {
    $u = "$base/s/prodej/$typeSlug/$cand/"
    $probe = Get-IdnesPage $u
    if ($probe) { $munList = @{ start = $probe.uri; first = $probe }; break }
}
$munCards = @(); $munUrls = @()
if ($munList) {
    # re-use the probe as page 0 to avoid a duplicate request
    $r0 = $munList.first; $munUrls += $munList.start
    $munCards += Read-Cards $r0.html
    $nm = [regex]::Match($r0.html, '(?s)<a\s[^>]*?href="([^"]+)"[^>]*class="[^"]*paging__item next')
    if ($nm.Success -and $MaxPages -gt 1) {
        $next = [Net.WebUtility]::HtmlDecode($nm.Groups[1].Value); if ($next.StartsWith('/')) { $next = $base + $next }
        $rest = Get-List $next
        $munCards += $rest.cards; $munUrls += $rest.urls
    }
} else { $notes += "No idnes list for municipality slug '$munSlug'; municipality stats come from the okres list filtered by locality text." }
$allUrls += $munUrls

# 2. okres list
$okrList = $null
$okrUri = "$base/s/prodej/$typeSlug/okres-$okrSlug/"
$okrCards = @(); $okrUrls = @()
$okrList = Get-List $okrUri
$okrCards = $okrList.cards; $okrUrls = $okrList.urls
if ($okrUrls.Count -eq 0) { $notes += "No idnes list for okres slug 'okres-$okrSlug'." }
$allUrls += $okrUrls
if ($okrUrls.Count -ge $MaxPages) { $notes += "Okres list was cut at MaxPages=$MaxPages; okres statistics may be incomplete." }

# 3. merge, dedupe, tag
$munNeedle = (ConvertTo-Slug $Municipality)
$byId = @{}; $listings = @()
foreach ($c in @($munCards) + @($okrCards)) {
    if ($byId.ContainsKey($c.id)) { continue }
    $byId[$c.id] = $true
    # the subject itself (same size and price) is not its own comparable
    if ($c.area_m2 -eq $SubjectAreaM2 -and $c.price_czk -eq $SubjectPriceCzk) { continue }
    $c.scope = 'okres'
    if ((ConvertTo-Slug $c.locality) -match [regex]::Escape($munNeedle)) { $c.scope = 'municipality' }
    $listings += , $c
}
if (-not $munList) { $munCards = @($listings | Where-Object { $_.scope -eq 'municipality' }) }
$munItems = @($listings | Where-Object { $_.scope -eq 'municipality' })
$wantSub = 'Rodinn' + [char]0xFD + ' d' + [char]0x16F + 'm'
$statItems = { param($x) if ($PropertyType -eq 'house') { @($x | Where-Object { $_.subtype -eq $wantSub }) } else { @($x) } }
$munS = & $statItems $munItems
$okrS = & $statItems $listings

$lo = [math]::Round($SubjectAreaM2 * 0.6 / 10) * 10; $hi = [math]::Round($SubjectAreaM2 * 1.4 / 10) * 10
$stats = [ordered]@{
    municipality      = Get-Stats $munS $null $null
    municipality_band = Get-Stats $munS $lo $hi
    okres             = Get-Stats $okrS $null $null
    okres_band        = Get-Stats $okrS $lo $hi
}
if ($stats.municipality_band.n -lt 5) { $notes += "Municipality band has only $($stats.municipality_band.n) comparables; use the okres band as the main reference." }

# 4. optional coordinates from detail pages (listing_lat / listing_lon), band comparables of the municipality only
$detail = 0
$bandMun = @($munS | Where-Object { $_.area_m2 -ge $lo -and $_.area_m2 -le $hi })
foreach ($c in $bandMun) {
    if ($detail -ge $MaxDetail) { break }
    $detail++
    try {
        $r = Get-IdnesPage $c.url
        if ($r) {
            $la = [regex]::Match($r.html, '"listing_lat"\s*:\s*"?(-?\d+\.\d+)'); $lo2 = [regex]::Match($r.html, '"listing_lon"\s*:\s*"?(-?\d+\.\d+)')
            if ($la.Success -and $lo2.Success) { $c.lat = [double]::Parse($la.Groups[1].Value, $ci); $c.lon = [double]::Parse($lo2.Groups[1].Value, $ci) }
        }
    } catch { $notes += "Detail page failed for $($c.id): $($_.Exception.Message)" }
}

$out = [ordered]@{
    source     = 'reality.idnes.cz'
    fetched_at = (Get-Date).ToString('s')
    scope      = [ordered]@{ municipality = $Municipality; okres = $Okres; property_type = $PropertyType; list_urls = @($allUrls) }
    listings   = @($listings)
    stats      = $stats
    subject    = [ordered]@{ id = $null; area_m2 = $SubjectAreaM2; price_czk = $SubjectPriceCzk; czk_m2 = [math]::Round($SubjectPriceCzk / $SubjectAreaM2) }
    notes      = @($notes)
}
Write-HrJson -Object $out -Path (Join-Path $OutDir 'comps.json')
"comps.json: $($listings.Count) listings; municipality n=$($stats.municipality.n) band n=$($stats.municipality_band.n); okres n=$($stats.okres.n) band n=$($stats.okres_band.n) (band $lo-$hi m2)"
