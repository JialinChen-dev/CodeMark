param(
    [int]$UserCount = 110,
    [int]$ContentCount = 400,
    [int]$DanmakuPerVideo = 800,
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$ContentDirectUrl = "http://127.0.0.1:8082",
    [string]$MysqlExe = "C:\Users\14463\mysql-5.6.26-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $(if ($env:MYSQL_PASSWORD) { $env:MYSQL_PASSWORD } else { "1234" }),
    [string]$DataDir = "$PSScriptRoot\data"
)

$ErrorActionPreference = 'Stop'
$BenchPassword = 'Bench@123456'

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Uri,
        $Body = $null,
        [hashtable]$Headers = $null
    )
    $p = @{
        Uri             = $Uri
        Method          = $Method
        TimeoutSec      = 20
        UseBasicParsing = $true
    }
    if ($null -ne $Body) {
        $p.ContentType = 'application/json; charset=utf-8'
        $p.Body = ($Body | ConvertTo-Json -Compress)
    }
    if ($null -ne $Headers) {
        $p.Headers = $Headers
    }
    try {
        $resp = Invoke-WebRequest @p
        $content = $resp.Content
    }
    catch {
        if ($null -ne $_.Exception.Response) {
            $sr = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())
            $content = $sr.ReadToEnd()
            $sr.Close()
        }
        else {
            throw
        }
    }
    try {
        return ($content | ConvertFrom-Json)
    }
    catch {
        return [pscustomobject]@{ code = -1; msg = $content }
    }
}

function Invoke-Mysql {
    param([string]$Sql)
    $mysqlArgs = @('-h', $MysqlHost, '-P', "$MysqlPort", '-u', $MysqlUser, '-N', '-B', '-e', $Sql)
    $env:MYSQL_PWD = $MysqlPassword
    $output = & $MysqlExe @mysqlArgs 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "mysql failed: $output"
    }
    return $output
}

function Write-CsvUtf8NoBom {
    param([string]$Path, [string]$Header, [string[]]$Rows)
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.AppendLine($Header)
    foreach ($row in $Rows) {
        [void]$sb.AppendLine($row)
    }
    [System.IO.File]::WriteAllText($Path, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
}

function Get-BenchRows {
    $lines = Invoke-Mysql "SELECT id, title, type, status FROM content_db.content WHERE title LIKE '[BENCH]%' ORDER BY id"
    $map = @{}
    foreach ($line in $lines) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $parts = $line -split "`t"
        if ($parts.Count -lt 4) { continue }
        if ($parts[1] -match '^\[BENCH\] Bench content (\d{4})$') {
            $map[[int]$matches[1]] = [pscustomobject]@{
                Id     = [long]$parts[0]
                Title  = $parts[1]
                Type   = [int]$parts[2]
                Status = [int]$parts[3]
            }
        }
    }
    return $map
}

if (-not (Test-Path $MysqlExe)) {
    throw "mysql client not found: $MysqlExe"
}
if (-not (Test-Path $DataDir)) {
    New-Item -ItemType Directory -Path $DataDir -Force | Out-Null
}

Write-Host "[1/6] prepare users ..."
$existingUsers = @()
try {
    $rows = Invoke-Mysql "SELECT username FROM user_db.sys_user WHERE username LIKE 'u_bench%'"
    $existingUsers = @($rows | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
}
catch {
    Write-Host "  WARN: cannot read existing users, will try register: $($_.Exception.Message)"
}

$users = New-Object System.Collections.ArrayList
for ($i = 1; $i -le $UserCount; $i++) {
    $username = 'u_bench{0:D3}' -f $i
    if ($existingUsers -notcontains $username) {
        $resp = Invoke-Api -Method 'POST' -Uri "$BaseUrl/api/user/register" -Body @{
            username = $username
            password = $BenchPassword
            nickname = $username
        }
        if ($resp.code -ne 200 -and $resp.code -ne 1002) {
            throw "register failed for $username : code=$($resp.code) msg=$($resp.msg)"
        }
    }
    $login = Invoke-Api -Method 'POST' -Uri "$BaseUrl/api/user/login" -Body @{
        username = $username
        password = $BenchPassword
    }
    if ($login.code -ne 200) {
        throw "login failed for $username : code=$($login.code) msg=$($login.msg)"
    }
    [void]$users.Add([pscustomobject]@{
        Username = $username
        Password = $BenchPassword
        Token    = $login.data.token
        UserId   = [long]$login.data.userId
    })
}

$userRows = @()
foreach ($u in $users) {
    $userRows += "$($u.Username),$($u.Password),$($u.Token),$($u.UserId)"
}
Write-CsvUtf8NoBom -Path "$DataDir\users.csv" -Header 'username,password,token,userId' -Rows $userRows
Write-Host "  users ready: $($users.Count)"

Write-Host "[2/6] prepare contents ..."
$author = $users[0]
$existingContents = Get-BenchRows
for ($i = 1; $i -le $ContentCount; $i++) {
    if ($existingContents.ContainsKey($i)) { continue }
    # Day35：内容池扩到 400。1-160 图片；161-200 视频（历史批次，弹幕/点赞热点用 161-170）；
    # 201-400 为图片，作为冷缓存测试的「未访问池」——冷集合只从 201+ 取，与热集合严格不相交。
    $type = if ($i -le 160 -or $i -gt 200) { 1 } else { 2 }
    $title = '[BENCH] Bench content {0:D4}' -f $i
    $cover = '/media/bench/cover-{0:D4}.jpg' -f $i
    $body = @{
        title       = $title
        type        = $type
        contentText = "Bench content $i for load testing."
        coverUrl    = $cover
    }
    if ($type -eq 2) {
        $body.videoUrl = '/media/bench/video-{0:D4}.mp4' -f $i
        $body.duration = 300
        $body.resolution = '720p'
        $body.fileSize = 1048576
    }
    $resp = Invoke-Api -Method 'POST' -Uri "$BaseUrl/api/content/contents" -Body $body -Headers @{
        Authorization = "Bearer $($author.Token)"
    }
    if ($resp.code -ne 200) {
        throw "publish failed at index $i : code=$($resp.code) msg=$($resp.msg)"
    }
    if ($i % 20 -eq 0) {
        Write-Host "  published $i / $ContentCount"
    }
}

Write-Host "  approve bench contents (status=1) ..."
Invoke-Mysql "UPDATE content_db.content SET status = 1 WHERE title LIKE '[BENCH]%'" | Out-Null
$published = Get-BenchRows
$missing = @()
for ($i = 1; $i -le $ContentCount; $i++) {
    if (-not $published.ContainsKey($i)) { $missing += $i }
}
if ($missing.Count -gt 0) {
    throw "bench contents missing after approval: $($missing -join ',')"
}

function Build-ContentRows {
    param([int[]]$Indexes)
    $rows = @()
    foreach ($idx in $Indexes) {
        $c = $published[$idx]
        $rows += "$($c.Id),$($c.Type),1"
    }
    return $rows
}

# 热集合：1-20 图片 + 161-170 视频（弹幕/点赞热点都打 161）
$hotIndexes = @(1..20) + @(161..170)
# 冷集合：只从 201+ 的「未访问池」取，与热集合严格不相交。
# 修正前 cold100 = 81..180 与 hot 的 161..170 重叠 10 个（"冷"测试里混进热内容）；
# 且 1..180 在前几轮压测后已全部进缓存，无法再当冷数据。
$cold10Indexes = @(201..210)
$cold50Indexes = @(211..260)
$cold100Indexes = @(261..360)
# 预留池：184-200（181..183 已被手工探针访问）+ 361-400，供后续轮次换新冷数据
$coldReserveIndexes = @(184..200) + @(361..400)
$allIndexes = @(1..$ContentCount)
$videoIndexes = @(161..170)

Write-CsvUtf8NoBom -Path "$DataDir\contents.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $allIndexes)
Write-CsvUtf8NoBom -Path "$DataDir\contents-hot.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $hotIndexes)
Write-CsvUtf8NoBom -Path "$DataDir\contents-cold-10.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $cold10Indexes)
Write-CsvUtf8NoBom -Path "$DataDir\contents-cold-50.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $cold50Indexes)
Write-CsvUtf8NoBom -Path "$DataDir\contents-cold-100.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $cold100Indexes)
Write-CsvUtf8NoBom -Path "$DataDir\contents-cold-reserve.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $coldReserveIndexes)
Write-CsvUtf8NoBom -Path "$DataDir\videos.csv" -Header 'contentId,type,prewarmed' -Rows (Build-ContentRows $videoIndexes)
Write-Host "  contents ready: $($published.Count)"

Write-Host "[3/6] prewarm hot contents ..."
$hotRows = Build-ContentRows $hotIndexes
$warmOk = 0
foreach ($row in $hotRows) {
    $cid = ($row -split ',')[0]
    try {
        $resp = Invoke-Api -Method 'GET' -Uri "$ContentDirectUrl/api/content/contents/$cid"
        if ($resp.code -eq 200) { $warmOk++ }
    }
    catch {
        Write-Host "  WARN: prewarm failed for $cid : $($_.Exception.Message)"
    }
}
Write-Host "  prewarmed: $warmOk / $($hotRows.Count)"

Write-Host "[4/6] build CSV for likes / danmaku ..."
$hotContentId = $published[161].Id
$pairList = New-Object System.Collections.ArrayList
foreach ($u in $users) {
    foreach ($idx in $allIndexes) {
        [void]$pairList.Add([pscustomobject]@{ UserId = $u.UserId; ContentId = $published[$idx].Id })
    }
}
$rng = New-Object System.Random(20261102)
for ($i = $pairList.Count - 1; $i -gt 0; $i--) {
    $j = $rng.Next($i + 1)
    $tmp = $pairList[$i]
    $pairList[$i] = $pairList[$j]
    $pairList[$j] = $tmp
}
$pairRows = New-Object System.Collections.ArrayList
foreach ($p in $pairList) {
    [void]$pairRows.Add("$($p.UserId),$($p.ContentId)")
}
Write-CsvUtf8NoBom -Path "$DataDir\pairs.csv" -Header 'userId,contentId' -Rows $pairRows.ToArray()

$hotLikeRows = @()
foreach ($u in $users) {
    $hotLikeRows += "$($u.UserId),$hotContentId"
}
Write-CsvUtf8NoBom -Path "$DataDir\hot.csv" -Header 'userId,contentId' -Rows $hotLikeRows

$sendUserCount = [Math]::Min(100, $users.Count)
$sendRows = @()
for ($i = 0; $i -lt $sendUserCount; $i++) {
    $sendRows += "$($users[$i].UserId),$hotContentId"
}
Write-CsvUtf8NoBom -Path "$DataDir\danmaku-users.csv" -Header 'userId,contentId' -Rows $sendRows
Write-CsvUtf8NoBom -Path "$DataDir\rate-limit.csv" -Header 'userId,contentId' -Rows @("$($users[0].UserId),$hotContentId")
Write-CsvUtf8NoBom -Path "$DataDir\keywords.csv" -Header 'keyword' -Rows @('Bench', '0188', 'zzzz-no-hit')

Write-Host "[5/6] seed danmaku history ..."
$sqlPath = Join-Path $DataDir '_danmaku-seed.sql'
$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('INSERT IGNORE INTO danmaku (id, content_id, user_id, text, play_time, color, mode, created_at, updated_at) VALUES')
$values = New-Object System.Collections.ArrayList
for ($v = 0; $v -lt $videoIndexes.Count; $v++) {
    $cid = $published[$videoIndexes[$v]].Id
    for ($n = 0; $n -lt $DanmakuPerVideo; $n++) {
        $id = [long]9000000000000000000 + ([long]$v * 1000) + $n
        $play = [string]::Format([System.Globalization.CultureInfo]::InvariantCulture, '{0:F2}', (($n * 37) % 300) + 0.25)
        [void]$values.Add("($id,$cid,$($author.UserId),'bench danmaku $n',$play,'#FFFFFF',1,NOW(),NOW())")
    }
}
[void]$sb.AppendLine(($values -join ",`n"))
[void]$sb.AppendLine(';')
[System.IO.File]::WriteAllText($sqlPath, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
$env:MYSQL_PWD = $MysqlPassword
$seedArgs = @('-h', $MysqlHost, '-P', "$MysqlPort", '-u', $MysqlUser, 'interaction_db')
Get-Content -Path $sqlPath -Raw | & $MysqlExe @seedArgs
if ($LASTEXITCODE -ne 0) {
    throw "danmaku seed failed"
}
Remove-Item -Path $sqlPath -Force
$danmakuCount = Invoke-Mysql "SELECT COUNT(*) FROM interaction_db.danmaku WHERE text LIKE 'bench danmaku%'"
Write-Host "  danmaku rows: $danmakuCount"

Write-Host "[6/6] done"
Write-Host "  data dir : $DataDir"
Write-Host "  users    : $($users.Count) (u_bench001 ... u_bench$('{0:D3}' -f $UserCount))"
Write-Host "  contents : $($published.Count) (1-160 image, 161-200 video, 201-400 image=冷池)"
Write-Host "  cold ids : 201-210 / 211-260 / 261-360；预留 184-200 + 361-400"
Write-Host "  hot id   : $hotContentId"
Write-Host "  files    : users.csv contents.csv contents-hot.csv contents-cold-{10,50,100}.csv contents-cold-reserve.csv videos.csv pairs.csv hot.csv danmaku-users.csv rate-limit.csv keywords.csv"
