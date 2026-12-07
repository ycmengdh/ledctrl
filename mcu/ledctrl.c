#include <stdbool.h>
#include <stdint.h>

/* HK32F0301MxxC register addresses and fields, from the device pack. */
#define REG32(address) (*(volatile uint32_t *)(uintptr_t)(address))
#define RCC_CR           REG32(0x40021000u)
#define RCC_CFGR         REG32(0x40021004u)
#define RCC_AHBENR       REG32(0x40021014u)
#define RCC_APBENR2      REG32(0x40021018u)
#define RCC_APBENR1      REG32(0x4002101Cu)
#define RCC_CFGR3        REG32(0x40021030u)
#define RCC_CFGR4        REG32(0x400210E8u)
#define FLASH_ACR        REG32(0x40022000u)
#define HSI_FACTORY_TRIM REG32(0x1FFFF10Cu)
#define IOMUX_PKG_PIN_SEL REG32(0x40017C04u)

#define GPIOA_BASE       0x48000000u
#define GPIOC_BASE       0x48000800u
#define GPIOD_BASE       0x48000C00u
#define GPIO_MODER(port) REG32((port) + 0x00u)
#define GPIO_PUPDR(port) REG32((port) + 0x0Cu)
#define GPIO_BSRR(port)  REG32((port) + 0x18u)
#define GPIO_AFR(port)   REG32((port) + 0x20u)

#define TIM2_CR1         REG32(0x40000000u)
#define TIM2_EGR         REG32(0x40000014u)
#define TIM2_CCMR2       REG32(0x4000001Cu)
#define TIM2_CCER        REG32(0x40000020u)
#define TIM2_PSC         REG32(0x40000028u)
#define TIM2_ARR         REG32(0x4000002Cu)
#define TIM2_CCR4        REG32(0x40000040u)

#define UART1_CR1        REG32(0x40013800u)
#define UART1_CR2        REG32(0x40013804u)
#define UART1_CR3        REG32(0x40013808u)
#define UART1_BRR        REG32(0x4001380Cu)
#define UART1_ISR        REG32(0x4001381Cu)
#define UART1_ICR        REG32(0x40013820u)
#define UART1_RDR        REG32(0x40013824u)
#define UART1_TDR        REG32(0x40013828u)
#define UART_RX_READY    (1u << 5)
#define UART_TX_READY    (1u << 7)
#define UART_RX_ERRORS   0x0Fu /* PE, FE, NF, ORE; same write-one-to-clear bits in ICR */

#define SYSTICK_CTRL     REG32(0xE000E010u)
#define SYSTICK_LOAD     REG32(0xE000E014u)
#define SYSTICK_VAL      REG32(0xE000E018u)
#define SYSTICK_ELAPSED  (1u << 16)

enum {
    HCLK_HZ = 48000000u / 4u,
    UART_BAUD = 9600u,
    PWM_HZ = 4000u,
    PWM_PERIOD_COUNTS = HCLK_HZ / PWM_HZ,
    PWM_FIRST_VISIBLE_LEVEL = 8u,
    PWM_MIN_ON_COUNTS = (PWM_FIRST_VISIBLE_LEVEL * PWM_PERIOD_COUNTS + 127u) / 255u,
    FRAME_HEADER = 0xA0u,
    FRAME_SIZE = 3u,
    RX_GAP_MS = 20u,
    TX_QUEUE_SIZE = 64u,
};

typedef struct {
    uint8_t size;
    uint8_t brightness;
} FrameParser;

static void init_clock(void)
{
    RCC_CR |= 1u; /* HSI on */
    while ((RCC_CR & (1u << 1)) == 0u) {
    }

    /* Keep the HSI factory calibration when the stored complements agree. */
    uint32_t trim = HSI_FACTORY_TRIM;
    if (((trim ^ (trim >> 16)) & 0xFFFFu) == 0xFFFFu) {
        RCC_CR = (RCC_CR & ~0x3FFCu) | (trim & 0x3FFCu);
    }

    /* Set the flash interface prescaler before switching to HSI / 4. */
    RCC_CFGR4 = (RCC_CFGR4 & ~(0xFu << 11)) | (7u << 11);
    RCC_CFGR = (RCC_CFGR & ~((7u << 8) | (0xFu << 4) | 3u)) | (9u << 4);
    while ((RCC_CFGR & (3u << 2)) != 0u) {
    }
    FLASH_ACR &= ~7u; /* 0 wait states at 12 MHz */
    RCC_CFGR3 &= ~3u; /* UART1 clock source is PCLK (12 MHz). */

    RCC_AHBENR |= (1u << 17) | (1u << 19) | (1u << 20); /* GPIOA, GPIOC, GPIOD */
    RCC_APBENR1 |= (1u << 30) | 1u;          /* IOMUX, TIM2 */
    RCC_APBENR2 |= 1u << 14;                 /* UART1 */
    (void)RCC_APBENR2;

    /* SOP8: PA1 on pad 1, PD7 on pad 3, PC4 on pad 6. Keep PB5 as SWCLK. */
    IOMUX_PKG_PIN_SEL = (IOMUX_PKG_PIN_SEL & ~((3u << 7) | (3u << 3) | (3u << 1)))
                        | (1u << 7);
}

static void init_pwm(void)
{
    /* Drive PC4 high while preparing the timer so the LED starts off. */
    GPIO_BSRR(GPIOC_BASE) = 1u << 4;
    GPIO_MODER(GPIOC_BASE) = (GPIO_MODER(GPIOC_BASE) & ~(3u << 8)) | (1u << 8);

    TIM2_CR1 = 1u << 7;                       /* ARR preload */
    TIM2_PSC = 0u;
    TIM2_ARR = PWM_PERIOD_COUNTS - 1u;
    TIM2_CCR4 = 0u;
    TIM2_CCMR2 = (6u << 12) | (1u << 11);    /* CH4 PWM mode 1, CCR4 preload */
    TIM2_EGR = 1u;                           /* Load PSC, ARR and CCR4 */
    TIM2_CCER = (1u << 13) | (1u << 12);     /* CH4 enabled, active low */
    TIM2_CR1 |= 1u;

    GPIO_AFR(GPIOC_BASE) = (GPIO_AFR(GPIOC_BASE) & ~(0xFu << 16)) | (4u << 16);
    GPIO_MODER(GPIOC_BASE) = (GPIO_MODER(GPIOC_BASE) & ~(3u << 8)) | (2u << 8);
}

static uint32_t pwm_compare(uint8_t brightness)
{
    if (brightness == 0u) {
        return 0u;
    }

    /* Spread the 255 on levels across the measured visible PWM range. */
    const uint32_t span = PWM_PERIOD_COUNTS - PWM_MIN_ON_COUNTS;
    return PWM_MIN_ON_COUNTS + (((uint32_t)brightness - 1u) * span + 127u) / 254u;
}

static void init_uart(void)
{
    UART1_CR1 = 0u;
    UART1_CR2 = 0u;
    UART1_CR3 = 0u;
    UART1_BRR = HCLK_HZ / UART_BAUD;
    UART1_CR1 = (1u << 3) | (1u << 2) | 1u;  /* TX, RX, UART enabled, 8N1 */
    /* UART1 AF1: PA1 TX and PD7 RX with a pull-up on RX. */
    GPIO_PUPDR(GPIOD_BASE) = (GPIO_PUPDR(GPIOD_BASE) & ~(3u << 14)) | (1u << 14);
    GPIO_AFR(GPIOA_BASE) = (GPIO_AFR(GPIOA_BASE) & ~(0xFu << 4)) | (1u << 4);
    GPIO_AFR(GPIOD_BASE) = (GPIO_AFR(GPIOD_BASE) & ~(0xFu << 28)) | (1u << 28);
    GPIO_MODER(GPIOA_BASE) = (GPIO_MODER(GPIOA_BASE) & ~(3u << 2)) | (2u << 2);
    GPIO_MODER(GPIOD_BASE) = (GPIO_MODER(GPIOD_BASE) & ~(3u << 14)) | (2u << 14);
}

static bool accept_byte(FrameParser *parser, uint8_t byte)
{
    if (parser->size == 0u) {
        parser->size = byte == FRAME_HEADER ? 1u : 0u;
    } else if (parser->size == 1u) {
        parser->brightness = byte;
        parser->size = 2u;
    } else if (byte == (uint8_t)(FRAME_HEADER + parser->brightness)) {
        parser->size = 0u;
        return true;
    } else if (parser->brightness == FRAME_HEADER) {
        /* A new frame might have started at the previous byte. */
        parser->brightness = byte;
    } else {
        parser->size = byte == FRAME_HEADER ? 1u : 0u;
    }
    return false;
}

int main(void)
{
    init_clock();
    init_pwm();
    SYSTICK_LOAD = HCLK_HZ / 1000u - 1u;
    SYSTICK_VAL = 0u;
    SYSTICK_CTRL = (1u << 2) | 1u; /* Core clock, polled without an interrupt. */
    init_uart();

    FrameParser parser = {0};
    unsigned gap_ms = 0u;
    /* Announce the LED's power-on state once, using the normal brightness frame. */
    uint8_t tx_queue[TX_QUEUE_SIZE];
    tx_queue[0] = FRAME_HEADER;
    tx_queue[1] = 0u;
    tx_queue[2] = FRAME_HEADER;
    unsigned tx_head = FRAME_SIZE;
    unsigned tx_tail = 0u;
    const unsigned tx_mask = TX_QUEUE_SIZE - 1u;

    for (;;) {
        if ((SYSTICK_CTRL & SYSTICK_ELAPSED) != 0u && gap_ms != 0u && --gap_ms == 0u) {
            parser.size = 0u;
        }

        uint32_t status = UART1_ISR;
        if ((status & UART_TX_READY) != 0u && tx_tail != tx_head) {
            UART1_TDR = tx_queue[tx_tail];
            tx_tail = (tx_tail + 1u) & tx_mask;
        }

        if ((status & UART_RX_ERRORS) != 0u) {
            if ((status & UART_RX_READY) != 0u) {
                (void)UART1_RDR;
            }
            UART1_ICR = status & UART_RX_ERRORS;
            parser.size = 0u;
        } else if ((status & UART_RX_READY) != 0u) {
            uint8_t byte = (uint8_t)UART1_RDR;
            gap_ms = RX_GAP_MS;
            if (accept_byte(&parser, byte) && ((tx_tail - tx_head - 1u) & tx_mask) >= FRAME_SIZE) {
                TIM2_CCR4 = pwm_compare(parser.brightness);
                tx_queue[tx_head] = FRAME_HEADER;
                tx_queue[(tx_head + 1u) & tx_mask] = parser.brightness;
                tx_queue[(tx_head + 2u) & tx_mask] = byte;
                tx_head = (tx_head + FRAME_SIZE) & tx_mask;
            }
        }
    }
}
