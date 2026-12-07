$ErrorActionPreference = 'Stop'

$output = Join-Path $PSScriptRoot 'build'
$null = New-Item -ItemType Directory -Path $output -Force
$elf = Join-Path $output 'ledctrl.elf'

$compilerFlags = @(
    '-mcpu=cortex-m0', '-mthumb', '-std=c11', '-Os', '-g',
    '-Wall', '-Wextra', '-Werror', '-ffreestanding', '-ffunction-sections',
    '-fdata-sections', '-fno-unwind-tables', '-fno-asynchronous-unwind-tables', '-nostdlib'
)
& arm-none-eabi-gcc @compilerFlags -T "$PSScriptRoot\hk32f0301mxxc.ld" `
    '-Wl,--gc-sections,--build-id=none' "-Wl,-Map=$output\ledctrl.map" `
    "$PSScriptRoot\startup.S" "$PSScriptRoot\ledctrl.c" -lgcc -o $elf
if ($LASTEXITCODE -ne 0) { throw 'Firmware build failed.' }

& arm-none-eabi-objcopy -O ihex $elf (Join-Path $output 'ledctrl.hex')
if ($LASTEXITCODE -ne 0) { throw 'HEX export failed.' }
& arm-none-eabi-objcopy -O binary $elf (Join-Path $output 'ledctrl.bin')
if ($LASTEXITCODE -ne 0) { throw 'BIN export failed.' }
& arm-none-eabi-size $elf
if ($LASTEXITCODE -ne 0) { throw 'Firmware size check failed.' }
