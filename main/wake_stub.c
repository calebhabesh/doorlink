#include "wake_stub.h"

#include <stddef.h>
#include <stdint.h>

#include "board_pins.h"
#include "esp_attr.h"
#include "esp_private/esp_clk.h"
#include "esp_sleep.h"
#include "esp_wake_stub.h"
#include "hal/gpio_ll.h"
#include "hal/rtc_timer_ll.h"
#include "sdkconfig.h"
#include "soc/gpio_struct.h"
#include "soc/io_mux_reg.h"
#include "soc/rtc.h"

#if CONFIG_SMART_DOORBELL_WAKE_SLEEP_DIAGNOSTIC || \
    CONFIG_SMART_DOORBELL_PRODUCTION_APP

#define WAKE_STUB_TIMING_MAGIC UINT32_C(0x574b5431) /* "WKT1" */
#define WAKE_STUB_MAX_BOOT_MS  UINT32_C(60000)

RTC_DATA_ATTR static uint32_t s_wake_magic = 0;
RTC_DATA_ATTR static uint64_t s_wake_rtc_ticks = 0;

static inline void wake_stub_set_led(gpio_num_t pin)
{
    /*
     * These LL helpers are always-inline register accesses. Flash is not
     * mapped while the wake stub runs, so do not replace them with the
     * normal GPIO driver functions.
     */
    gpio_ll_set_level(&GPIO, (uint32_t)pin, 1);
    gpio_ll_output_enable(&GPIO, (uint32_t)pin);
    gpio_ll_func_sel(&GPIO, (uint8_t)pin, PIN_FUNC_GPIO);
}

void RTC_IRAM_ATTR esp_wake_deep_sleep(void)
{
    /* Espressif requires the default stub initialization to run first. */
    esp_default_wake_deep_sleep();

    /* EXT0 is the active-low doorbell input on GPIO2. D3 provides immediate
     * acknowledgement; the application owns GPIO48's gradual fade-in. */
    if ((esp_wake_stub_get_wakeup_cause() & RTC_EXT0_TRIG_EN) != 0) {
        s_wake_rtc_ticks = rtc_timer_ll_get_cycle_count(0);
        s_wake_magic = WAKE_STUB_TIMING_MAGIC;
        wake_stub_set_led(STATUS_LED_PIN);
    }
}

void wake_stub_install(void)
{
    /* Also creates an explicit reference so this strong weak-symbol override
     * is retained when the component archive is linked. */
    esp_set_deep_sleep_wake_stub(esp_wake_deep_sleep);
}

bool wake_stub_consume_boot_to_app_ms(uint32_t *out_ms)
{
    const bool valid_magic = (s_wake_magic == WAKE_STUB_TIMING_MAGIC);
    s_wake_magic = 0;
    if (!valid_magic) {
        return false;
    }

    const uint64_t now_ticks = rtc_timer_ll_get_cycle_count(0);
    const uint32_t slowclk_cal = esp_clk_slowclk_cal_get();
    if (slowclk_cal == 0 || now_ticks < s_wake_rtc_ticks) {
        return false;
    }

    const uint64_t delta_us =
        rtc_time_slowclk_to_us(now_ticks - s_wake_rtc_ticks, slowclk_cal);
    const uint64_t delta_ms = delta_us / 1000ULL;
    if (delta_ms > WAKE_STUB_MAX_BOOT_MS) {
        return false;
    }

    if (out_ms != NULL) {
        *out_ms = (uint32_t)delta_ms;
    }
    return true;
}

#else

void wake_stub_install(void)
{
}

bool wake_stub_consume_boot_to_app_ms(uint32_t *out_ms)
{
    (void)out_ms;
    return false;
}

#endif
