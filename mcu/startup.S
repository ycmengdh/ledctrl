.syntax unified
.cpu cortex-m0
.thumb

.section .vectors, "a", %progbits
.word __stack_top
.word Reset_Handler
.word Default_Handler      /* NMI */
.word Default_Handler      /* HardFault */
.space 28                  /* Reserved vectors 4 to 10 */
.word Default_Handler      /* SVCall */
.space 8                   /* Reserved vectors 12 to 13 */
.word Default_Handler      /* PendSV */
.word Default_Handler      /* SysTick */
.rept 32
.word Default_Handler
.endr

.section .text.Reset_Handler, "ax", %progbits
.global Reset_Handler
.thumb_func
Reset_Handler:
    ldr r0, =__data_load
    ldr r1, =__data_start
    ldr r2, =__data_end
1:
    cmp r1, r2
    bhs 2f
    ldmia r0!, {r3}
    stmia r1!, {r3}
    b 1b
2:
    ldr r1, =__bss_start
    ldr r2, =__bss_end
    movs r3, #0
3:
    cmp r1, r2
    bhs 4f
    stmia r1!, {r3}
    b 3b
4:
    bl main

.thumb_func
Default_Handler:
    b Default_Handler
