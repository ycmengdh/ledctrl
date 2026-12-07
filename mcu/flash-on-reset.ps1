param(
    [ValidateRange(1, 600)][int]$WaitSeconds = 120,
    [switch]$ConnectOnly,
    [switch]$HoldReset,
    [switch]$OneClick
)

$ErrorActionPreference = 'Stop'
$openocd = (Get-Command openocd.exe -CommandType Application | Select-Object -First 1).Source
$openocdScripts = Join-Path (Split-Path (Split-Path $openocd)) 'openocd\scripts'
$build = Join-Path $PSScriptRoot 'build'
$runName = 'flash-{0}-{1}' -f (Get-Date -Format 'yyyyMMdd-HHmmss'), $PID
$run = (New-Item -ItemType Directory -Path (Join-Path $build $runName) -Force).FullName
$log = (Join-Path $run 'openocd.log').Replace('\', '/')
$flashSize = 0x4000
$pageSize = 256
$pageCount = 0

if (!$ConnectOnly) {
    if ($OneClick) {
        Write-Host 'Building ledctrl firmware...'
        & (Join-Path $PSScriptRoot 'build.ps1')
    }
    $firmware = [IO.File]::ReadAllBytes((Join-Path $build 'ledctrl.bin'))
    if ($firmware.Length -lt 192 -or $firmware.Length -gt $flashSize) {
        throw 'build\ledctrl.bin has an invalid size.'
    }
    $stack = [BitConverter]::ToUInt32($firmware, 0)
    $entry = [BitConverter]::ToUInt32($firmware, 4)
    if ($stack -ne 0x20001000 -or ($entry -band 1) -ne 1 -or
            $entry -lt 0x080000C1 -or $entry -ge (0x08000000 + $firmware.Length)) {
        throw 'build\ledctrl.bin has an invalid HK32 startup vector.'
    }

    $flashAlgorithm = Join-Path $build 'HK32F0301MxxC_16.FLM'
    $algorithmHash = '40D3BEA463AA764CC236AA2CC43348897C3EAA15B384638B4707441B2CE25269'
    if (!(Test-Path -LiteralPath $flashAlgorithm)) {
        $packRoot = 'https://api.github.com/repos/fermion-boson/HK32F0301Mxx/contents/.pack/HKMicroChip/HK32F030xMxx_DFP.1.0.17'
        $download = Join-Path $run 'download.FLM'
        & curl.exe -fsSL --max-time 25 -H 'Accept: application/vnd.github.raw+json' `
            "$packRoot/Flash/HK32F0301MxxC_16.FLM?ref=de5e58df8fab7cb062f7be1a7c95e8b41c66e9a3" -o $download
        if ($LASTEXITCODE -ne 0 -or (Get-FileHash -LiteralPath $download).Hash -ne $algorithmHash) {
            throw 'Could not retrieve the verified HK32 device-pack algorithm.'
        }
        Copy-Item -LiteralPath $download -Destination $flashAlgorithm
    }
    if ((Get-FileHash -LiteralPath $flashAlgorithm).Hash -ne $algorithmHash) {
        throw 'The cached HK32 flash algorithm does not match the expected SHA-256.'
    }
    & arm-none-eabi-objcopy -O binary -j PrgCode -j PrgData $flashAlgorithm (Join-Path $run 'algorithm.bin')
    if ($LASTEXITCODE -ne 0 -or (Get-Item -LiteralPath (Join-Path $run 'algorithm.bin')).Length -ne 0x224) {
        throw 'Could not extract the HK32 flash algorithm.'
    }

    [IO.File]::WriteAllBytes((Join-Path $run 'firmware.bin'), $firmware)
    $pageCount = [int][Math]::Ceiling($firmware.Length / $pageSize)
    for ($page = 0; $page -lt $pageCount; $page++) {
        $data = [byte[]]::new($pageSize)
        $offset = $page * $pageSize
        $count = [Math]::Min($pageSize, $firmware.Length - $offset)
        [Array]::Copy($firmware, $offset, $data, 0, $count)
        for ($i = $count; $i -lt $pageSize; $i++) {
            $data[$i] = 0xFF
        }
        [IO.File]::WriteAllBytes((Join-Path $run "page-$page.bin"), $data)
    }
}

function Wait-ForResetHalt {
    $usbDll = Join-Path (Split-Path $openocd) 'libusb-1.0.dll'
    if (!(Test-Path -LiteralPath $usbDll)) { throw "Could not find $usbDll" }
    & py.exe -3 -u (Join-Path $PSScriptRoot 'hold-reset.py') $usbDll $WaitSeconds |
        Tee-Object -FilePath (Join-Path $run 'reset-capture.log')
    if ($LASTEXITCODE -ne 0) {
        Write-Host "Reset capture did not halt the MCU. See $run\reset-capture.log"
        exit 1
    }
    Write-Host 'CPU halted. Leave RESET released while OpenOCD verifies the connection.'
}

if ($HoldReset) {
    Wait-ForResetHalt
} elseif ($OneClick) {
    Write-Host 'Connecting ST-LINK automatically...'
} else {
    Write-Host "READY - Press and release the board RESET button now. Waiting up to $WaitSeconds seconds."
}
Write-Host "Log: $log"
$timer = [Diagnostics.Stopwatch]::StartNew()
$nextUpdate = 10
$attempts = 0
$swdIds = 0
$trace = ''

Push-Location -LiteralPath $run
try {
    do {
        $attempts++
        # Plain attach catches a manual reset. Under-reset attach also uses the probe's NRST line.
        $resetConfig = 'srst_only srst_nogate connect_assert_srst'
        if ($HoldReset -or ($OneClick -and $attempts -eq 1) -or $attempts % 4 -eq 0) {
            $resetConfig = 'none'
        }
        $status = & {
            # OpenOCD writes its startup banner to stderr before opening the log.
            $ErrorActionPreference = 'Continue'
            & $openocd -s $openocdScripts -f interface/stlink.cfg `
                -c 'transport select swd; adapter speed 950; gdb port disabled; telnet port disabled; tcl port disabled' `
                -c "reset_config $resetConfig" -c "set page_count $pageCount" `
                -l $log -f (Join-Path $PSScriptRoot 'flash-on-reset.tcl') 2>$null | Out-Null
            $LASTEXITCODE
        }
        $trace = Get-Content -LiteralPath $log -Raw
        if ($trace -match 'SWD DPIDR') { $swdIds++ }
        if ($trace -match 'HK32_TARGET_HALTED' -or $status -eq 0) { break }
        if ($HoldReset) {
            throw "OpenOCD lost the captured SWD connection. See $log"
        }

        if ($trace -notmatch 'init mode failed|Fail reading CTRL/STAT|Failed to read memory|examination failed|not halted|timed out|timeout') {
            throw "OpenOCD could not start the session. See $log"
        }
        if ($OneClick -and $attempts -eq 2) {
            Write-Host 'Automatic connection failed. Switching to manual reset capture.'
            Wait-ForResetHalt
            $HoldReset = $true
            continue
        }
        if ($timer.Elapsed.TotalSeconds -ge $nextUpdate) {
            Write-Host "Still waiting for RESET ($attempts attempts, $swdIds SWD IDs read)."
            $nextUpdate += 10
        }
        Start-Sleep -Milliseconds 90
    } while ($HoldReset -or $timer.Elapsed.TotalSeconds -lt $WaitSeconds)
} finally {
    Pop-Location
}

if ($trace -notmatch 'HK32_TARGET_HALTED') {
    Write-Host "TIMEOUT - No stable SWD connection ($attempts attempts, $swdIds SWD IDs read). No Flash was erased."
    exit 1
}
if ($ConnectOnly) {
    if ($status -ne 0) { throw "SWD check failed. See $log" }
    Write-Host 'PASS - SWD connection and CPU halt verified. No Flash was written.'
    return
}
if ($trace -notmatch 'HK32_FLASH_VERIFIED') {
    throw "Programming or verification failed. See $log and the backup in $run"
}
$before = [IO.File]::ReadAllBytes((Join-Path $run 'flash-before.bin'))
$after = [IO.File]::ReadAllBytes((Join-Path $run 'flash-after.bin'))
if ($before.Length -ne $flashSize -or $after.Length -ne $flashSize) {
    throw 'Incomplete Flash backup or readback.'
}
for ($i = 0; $i -lt $flashSize; $i++) {
    if ($i -lt $firmware.Length) { $expected = $firmware[$i] }
    elseif ($i -lt $pageCount * $pageSize) { $expected = 0xFF }
    else { $expected = $before[$i] }
    if ($after[$i] -ne $expected) { throw ('Flash readback differs at offset 0x{0:X4}.' -f $i) }
}

Write-Host 'PASS - Firmware programmed and Flash readback verified.'
if ($trace -notmatch 'HK32_RESET_SENT') {
    Write-Warning 'Could not confirm the reset command. Reset the board to start the new firmware.'
}
Write-Host "Backup and log: $run"
