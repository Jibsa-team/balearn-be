function Assert-ChatLoadMemory {
    param(
        [Parameter(Mandatory)][string]$Phase,
        [long]$FreeKiB = (Get-CimInstance Win32_OperatingSystem -ErrorAction Stop).FreePhysicalMemory
    )
    $minimumKiB = 2200000
    $blocked = $FreeKiB -lt $minimumKiB
    [ordered]@{
        phase = $Phase
        freeKiB = $FreeKiB
        minimumKiB = $minimumKiB
        blocked = $blocked
    } | ConvertTo-Json -Compress
    if ($blocked) {
        throw "Not enough free host memory before $Phase ($FreeKiB KiB available, $minimumKiB KiB required)"
    }
}
