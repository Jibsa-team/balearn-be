$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/host-memory.ps1"

foreach ($free in 0, 2199999, 2200000, 3000000) {
    $stopped = $false
    $record = $null
    try {
        Assert-ChatLoadMemory -Phase 'driver-4' -FreeKiB $free | ForEach-Object {
            $record = $_ | ConvertFrom-Json
        }
    } catch {
        if ($_.Exception.Message -notlike 'Not enough free host memory before driver-4*') { throw }
        $stopped = $true
    }
    if ($record.phase -ne 'driver-4' -or $record.freeKiB -ne $free -or
        $record.blocked -ne $stopped -or $stopped -ne ($free -lt 2200000)) {
        throw "Unexpected memory check for $free KiB"
    }
}
Write-Output 'Host memory guard: 4 cases passed'
