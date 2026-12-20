# Run from a checkout with Docker Compose v2. No production host input.
[CmdletBinding(DefaultParameterSetName='standard')]
param(
    [Parameter(ParameterSetName="standard")][switch]$Stress,
    [Parameter(ParameterSetName="switch")][switch]$SwitchNode,
    [Parameter(ParameterSetName="restart")][switch]$RepeatStart
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/host-memory.ps1"
$checkMemory = $env:OS -eq 'Windows_NT'
if ($checkMemory) { Assert-ChatLoadMemory -Phase 'setup' }
$project = 'balearn-load-' + [guid]::NewGuid().ToString('N').Substring(0, 10)
$driver = $null
$previousSecret = $env:CHAT_QA_SECRET
$bytes = New-Object byte[] 48
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$env:CHAT_QA_SECRET = [Convert]::ToBase64String($bytes)
function Invoke-ChatCompose {
    & docker compose -p $project -f "$PSScriptRoot/compose.yml" @args
    if ($LASTEXITCODE -ne 0) { throw "Load test stopped. Check the most recent stage." }
}
function Get-ChatLockCounters {
    $sql = "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time')"
    $rows = Invoke-ChatCompose exec -T mysql sh -ec 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" -N -B -e "$1"' sh $sql
    $counts = @{}
    foreach ($row in $rows) {
        if ($row -match '^(Innodb_row_lock_waits|Innodb_row_lock_time)\s+(\d+)$') {
            $counts[$Matches[1]] = [long]$Matches[2]
        }
    }
    if ($counts.Count -ne 2) { throw "Incomplete MySQL lock counters" }
    return $counts
}
try {
    [void][IO.Directory]::CreateDirectory("$PSScriptRoot/../../build")
    Invoke-ChatCompose run --rm --no-deps cache
    if ($checkMemory) { Assert-ChatLoadMemory -Phase 'start-data' }
    Invoke-ChatCompose up -d --wait mysql redis elasticsearch
    Invoke-ChatCompose run --rm --no-deps build
    if ($checkMemory) { Assert-ChatLoadMemory -Phase 'start-nodes' }
    Invoke-ChatCompose up -d --wait blue green
    if ($SwitchNode) {
        if ($checkMemory) { Assert-ChatLoadMemory -Phase 'switch-node' }
        $driver = (Invoke-ChatCompose run -d --no-deps driver 10 1 10 2 switch | Select-Object -Last 1).Trim()
        if ($driver -notmatch '^[a-f0-9]{12,64}$') { throw "Expected Docker container ID" }
        $deadline = (Get-Date).AddSeconds(60)
        while (-not (docker logs $driver | Select-String 'READY_FOR_BLUE_STOP')) {
            if ((Get-Date) -ge $deadline) { throw "Switch setup timed out" }
            Start-Sleep -Seconds 1
        }
        Invoke-ChatCompose stop blue
        $code = docker wait $driver
        docker logs $driver
        if ($code -ne '0') { throw "Switch test failed" }
        return
    }
    $stages = @('10 1 12', '10 10 12', '50 10 12', '100 10 12', '300 10 12', '100 10 15 1')
    if ($Stress) { $stages += @('10 50 12', '10 100 12', '50 50 12', '100 50 12', '300 50 12') }
    if ($RepeatStart) { $stages = @('10 100 12') * 6 }
    $index = 0
    foreach ($stage in $stages) {
        $index++
        if ($RepeatStart) {
            if ($index % 2 -eq 1) {
                if ($index -gt 1) {
                    if ($checkMemory) { Assert-ChatLoadMemory -Phase "restart-$index" }
                    Invoke-ChatCompose up -d --wait --force-recreate blue green
                }
                Write-Output "After start, round $(($index + 1) / 2)"
            } else {
                Write-Output "After warmup"
            }
        }
        if ($checkMemory) { Assert-ChatLoadMemory -Phase "driver-$index" }
        $params = $stage.Split(' ')
        $before = Get-ChatLockCounters
        try {
            Invoke-ChatCompose run --rm --no-deps driver @params
        } finally {
            $after = Get-ChatLockCounters
            [ordered]@{
                rowWaits = $after.Innodb_row_lock_waits - $before.Innodb_row_lock_waits
                rowWaitMs = $after.Innodb_row_lock_time - $before.Innodb_row_lock_time
            } | ConvertTo-Json -Compress
        }
        $events = Invoke-ChatCompose logs --no-color blue green
        if ($events | Select-String 'Could not update the chat notification|Deadlock found|Connection is not available|OutOfMemoryError| ERROR ') {
            throw "Application errors detected during $stage"
        }
    }
} finally {
    try {
        if ($driver -match '^[a-f0-9]{12,64}$') {
            $owner = docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' $driver
            if ($owner -eq $project) { docker rm -f $driver | Out-Null }
        }
    } finally {
        try { Invoke-ChatCompose down --volumes } finally { $env:CHAT_QA_SECRET = $previousSecret }
    }
}
