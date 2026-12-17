#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

void wake_stub_install(void);

/**
 * @brief Consumes the RTC slow-clock timestamp captured in esp_wake_deep_sleep()
 *        and converts the elapsed time until app entry into milliseconds.
 *
 * Clears the stored RTC wake marker on every call so non-EXT0 boots or
 * subsequent reads never reuse a stale timestamp.
 *
 * @return true when a valid EXT0 wake timestamp in [0, 60000] ms was consumed.
 */
bool wake_stub_consume_boot_to_app_ms(uint32_t *out_ms);

#ifdef __cplusplus
}
#endif
