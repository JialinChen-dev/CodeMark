﻿﻿﻿param(
    [string]$MysqlExe = "C:\Users\14463\mysql-5.6.26-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $(if ($env:MYSQL_PASSWORD) { $env:MYSQL_PASSWORD } else { "1234" }),
    [switch]$DropContent,
    [switch]$DropUsers
)

$ErrorActionPreference = 'Stop'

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

if (-not (Test-Path $MysqlExe)) {
    throw "mysql client not found: $MysqlExe"
}

Write-Host '[1/4] clean likes / danmaku / notifications ...'
Invoke-Mysql @"
DELETE FROM interaction_db.content_like
WHERE user_id IN (SELECT id FROM user_db.sys_user WHERE username LIKE 'u_bench%')
   OR content_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%');
DELETE FROM interaction_db.danmaku
WHERE content_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%')
   OR text LIKE 'bench dm%'
   OR text LIKE 'rate limit probe%';
DELETE FROM interaction_db.notification
WHERE actor_id IN (SELECT id FROM user_db.sys_user WHERE username LIKE 'u_bench%')
   OR related_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%');
"@ | Out-Null

Write-Host '[2/4] reset counters ...'
Invoke-Mysql "UPDATE content_db.content SET view_count = 0, like_count = 0, comment_count = 0 WHERE title LIKE '[BENCH]%'" | Out-Null

if ($DropContent) {
    Write-Host '[3/4] drop bench contents ...'
    Invoke-Mysql @"
DELETE FROM content_db.content_tag_rel WHERE content_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%');
DELETE FROM content_db.video_meta WHERE content_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%');
DELETE FROM content_db.content_review_log WHERE content_id IN (SELECT id FROM content_db.content WHERE title LIKE '[BENCH]%');
DELETE FROM content_db.content WHERE title LIKE '[BENCH]%';
"@ | Out-Null
}
else {
    Write-Host '[3/4] keep bench contents (pass -DropContent to remove)'
}

if ($DropUsers) {
    Write-Host '[4/4] drop bench users ...'
    Invoke-Mysql @"
DELETE FROM user_db.sys_user_role WHERE user_id IN (SELECT id FROM user_db.sys_user WHERE username LIKE 'u_bench%');
DELETE FROM user_db.sys_user WHERE username LIKE 'u_bench%';
"@ | Out-Null
}
else {
    Write-Host '[4/4] keep bench users (pass -DropUsers to remove)'
}

Write-Host 'cleanup done. Redis detail keys and view-count hash fields will expire by TTL;'
Write-Host 'if you need an immediate cold cache, delete codemark:content:detail:* and codemark:content:view:count for bench ids.'
