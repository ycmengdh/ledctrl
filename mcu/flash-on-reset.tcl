proc flash_call {name address arg0 arg1 arg2} {
    reg msp 0x20001000
    reg xpsr 0x01000000
    reg r0 $arg0
    reg r1 $arg1
    reg r2 $arg2
    reg lr 0x20000225
    resume $address
    wait_halt 6500
    set regs [get_reg -force {pc r0}]
    if {[dict get $regs pc] != 0x20000224 || [dict get $regs r0] != 0} {
        error "$name failed: $regs"
    }
    echo [format "%s OK (0x%08x)" $name $arg0]
}

swd newdap hk32 cpu -expected-id 0x0bb11477
dap create hk32.dap -chain-position hk32.cpu
target create hk32.cpu cortex_m -dap hk32.dap
cortex_m reset_config sysresetreq
hk32.cpu configure -event examine-end {halt 200}

init
wait_halt 350
set cpuid [lindex [read_memory 0xe000ed00 32 1] 0]
if {($cpuid & 0xff0ffff0) != 0x410cc200} {
    error [format "Unexpected CPU ID: 0x%08x" $cpuid]
}
echo HK32_TARGET_HALTED

if {$page_count > 0} {
    dump_image flash-before.bin 0x08000000 0x4000
    load_image algorithm.bin 0x20000000 bin
    mwh 0x20000224 0xbe00
    flash_call InitErase 0x20000000 0x08000000 48000000 1
    echo HK32_ERASE_STARTED
    for {set page 0} {$page < $page_count} {incr page} {
        set address [expr {0x08000000 + 256 * $page}]
        flash_call EraseSector 0x200000cc $address 0 0
        if {[lindex [read_memory $address 32 1] 0] != 0xffffffff} {
            error [format "Erase check failed at 0x%08x" $address]
        }
    }
    flash_call UnInitErase 0x20000050 1 0 0

    flash_call InitProgram 0x20000000 0x08000000 48000000 2
    for {set page 0} {$page < $page_count} {incr page} {
        set address [expr {0x08000000 + 256 * $page}]
        load_image [format {page-%d.bin} $page] 0x20000400 bin
        flash_call ProgramPage 0x20000162 $address 256 0x20000400
    }
    flash_call UnInitProgram 0x20000050 2 0 0

    verify_image firmware.bin 0x08000000 bin
    dump_image flash-after.bin 0x08000000 0x4000
    echo HK32_FLASH_VERIFIED
    reset run
    echo HK32_RESET_SENT
} else {
    resume
}
shutdown
