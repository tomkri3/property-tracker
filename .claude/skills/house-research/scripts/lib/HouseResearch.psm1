# Shared helpers for the house-research collectors. Windows PowerShell 5.1 compatible. ASCII only.

Set-StrictMode -Version 2.0

$script:UserAgent = 'house-research/1.0'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Invoke-HrRequest {
    param(
        [Parameter(Mandatory)][string]$Uri,
        [string]$Method = 'GET',
        [string]$Body,
        [string]$ContentType = 'application/x-www-form-urlencoded; charset=utf-8',
        [switch]$Raw,
        [int]$Retries = 3,
        [int]$TimeoutSec = 30
    )
    $attempt = 0
    while ($true) {
        $attempt++
        try {
            $req = [Net.HttpWebRequest]::Create($Uri)
            $req.Method = $Method
            $req.UserAgent = $script:UserAgent
            $req.Timeout = $TimeoutSec * 1000
            $req.ReadWriteTimeout = $TimeoutSec * 1000
            $req.AutomaticDecompression = [Net.DecompressionMethods]::GZip -bor [Net.DecompressionMethods]::Deflate
            $req.Accept = 'application/json, text/html;q=0.9, */*;q=0.8'
            if ($Method -eq 'POST') {
                $bytes = [Text.Encoding]::UTF8.GetBytes($Body)
                $req.ContentType = $ContentType
                $req.ContentLength = $bytes.Length
                $s = $req.GetRequestStream(); $s.Write($bytes, 0, $bytes.Length); $s.Close()
            }
            $resp = $req.GetResponse()
            $reader = New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)
            $text = $reader.ReadToEnd()
            $reader.Close(); $resp.Close()
            if ($Raw) { return $text }
            try { return ($text | ConvertFrom-Json) }
            catch {
                $snippet = ($text -replace '<[^>]+>', ' ' -replace '\s+', ' ').Trim()
                throw "Response is not JSON: " + $snippet.Substring(0, [math]::Min(200, $snippet.Length))
            }
        } catch {
            if ($attempt -ge $Retries) { throw "Request failed after $attempt attempts: $Uri :: $($_.Exception.Message)" }
            Start-Sleep -Seconds ([math]::Pow(2, $attempt))
        }
    }
}

function ConvertTo-HrQueryString {
    param([hashtable]$Query)
    if (-not $Query -or $Query.Count -eq 0) { return '' }
    $pairs = foreach ($k in $Query.Keys) { [Uri]::EscapeDataString([string]$k) + '=' + [Uri]::EscapeDataString([string]$Query[$k]) }
    return '?' + ($pairs -join '&')
}

function Invoke-HrGet {
    param([Parameter(Mandatory)][string]$Uri, [hashtable]$Query, [switch]$Raw, [int]$TimeoutSec = 30, [int]$Retries = 3)
    $full = $Uri + (ConvertTo-HrQueryString $Query)
    return Invoke-HrRequest -Uri $full -Raw:$Raw -TimeoutSec $TimeoutSec -Retries $Retries
}

# Long-running services (Overpass) need -TimeoutSec above their own server-side [timeout:N]; the 30 s default aborts them.
function Invoke-HrPost {
    param([Parameter(Mandatory)][string]$Uri, [Parameter(Mandatory)][string]$Body,
          [string]$ContentType = 'application/x-www-form-urlencoded; charset=utf-8', [switch]$Raw,
          [int]$TimeoutSec = 30, [int]$Retries = 3)
    return Invoke-HrRequest -Uri $Uri -Method 'POST' -Body $Body -ContentType $ContentType -Raw:$Raw -TimeoutSec $TimeoutSec -Retries $Retries
}

function ConvertTo-HrLocal {
    param([double]$Lat, [double]$Lon, [double]$OriginLat, [double]$OriginLon)
    $x = ($Lon - $OriginLon) * 111320.0 * [math]::Cos($OriginLat * [math]::PI / 180.0)
    $y = ($Lat - $OriginLat) * 110574.0
    return @{ x = [math]::Round($x, 1); y = [math]::Round($y, 1) }
}

function Get-HrDistance {
    param([double]$Lat1, [double]$Lon1, [double]$Lat2, [double]$Lon2)
    $r = 6371000.0
    $p1 = $Lat1 * [math]::PI / 180.0; $p2 = $Lat2 * [math]::PI / 180.0
    $dp = ($Lat2 - $Lat1) * [math]::PI / 180.0; $dl = ($Lon2 - $Lon1) * [math]::PI / 180.0
    $a = [math]::Sin($dp / 2) * [math]::Sin($dp / 2) + [math]::Cos($p1) * [math]::Cos($p2) * [math]::Sin($dl / 2) * [math]::Sin($dl / 2)
    return [math]::Round(2 * $r * [math]::Atan2([math]::Sqrt($a), [math]::Sqrt(1 - $a)), 1)
}

function Write-HrJson {
    param([Parameter(Mandatory)]$Object, [Parameter(Mandatory)][string]$Path, [int]$Depth = 30)
    $dir = Split-Path -Parent $Path
    if ($dir -and -not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $json = $Object | ConvertTo-Json -Depth $Depth
    [IO.File]::WriteAllText($Path, $json, (New-Object Text.UTF8Encoding($false)))
}

function Read-HrJson {
    param([Parameter(Mandatory)][string]$Path)
    $text = [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8)
    if ($text.Length -gt 0 -and [int]$text[0] -eq 0xFEFF) { $text = $text.Substring(1) }
    return ($text | ConvertFrom-Json)
}

function New-HrResult {
    param([ValidateSet('ok', 'no-data', 'failed')][string]$Status, [string]$Query, $Data, [string]$ErrorText)
    return [ordered]@{ status = $Status; query = $Query; data = $Data; error = $ErrorText; at = (Get-Date).ToString('s') }
}

# Resolves a listing address to a RUIAN address point (layer 1). HouseNo may be "287", "287/7"
# (house number / street number) or an evidence number such as "c.ev. 1" / "ev. 1" (any spelling
# containing "ev"). Returns @{ lat; lon; adresa; hits } for the first hit, or $null.
function Resolve-HrAddress {
    param([string]$Street, [string]$HouseNo, [string]$City)
    $w = 'nespravny IS NULL'
    $m = [regex]::Match([string]$HouseNo, '[0-9]+')
    if ($m.Success) {
        $n = [int]$m.Value
        $w += " AND cislodomovni=$n"
        # RUIAN writes evidence numbers as "c.ev. N," (with a hacek); match the ASCII tail only.
        if ($HouseNo -match '(?i)ev') { $w += " AND adresa LIKE '%ev. $n,%'" } else { $w += " AND adresa NOT LIKE '%ev. %'" }
    }
    if ($Street) { $w += " AND adresa LIKE '%" + $Street.Replace("'", "''") + "%'" }
    if ($City) { $w += " AND adresa LIKE '%" + $City.Replace("'", "''") + "%'" }
    $q = @{ f = 'json'; where = $w; outFields = 'kod,adresa'; returnGeometry = 'true'; outSR = '4326'; resultRecordCount = '5' }
    $r = Invoke-HrGet -Uri 'https://ags.cuzk.cz/arcgis/rest/services/RUIAN/MapServer/1/query' -Query $q
    $hit = @($r.features)
    if ($hit.Count -lt 1) { return $null }
    return @{ lat = [double]$hit[0].geometry.y; lon = [double]$hit[0].geometry.x; adresa = $hit[0].attributes.adresa; hits = $hit.Count }
}

Export-ModuleMember -Function Invoke-HrGet, Invoke-HrPost, ConvertTo-HrLocal, Get-HrDistance, Write-HrJson, Read-HrJson, New-HrResult, Resolve-HrAddress
