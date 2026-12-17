#pragma once

#include <cstdint>

#include "services/camera_service.hpp"
#include "services/connectivity_manager.hpp"

namespace doorbell {

/**
 * Installs signed firmware from the gateway into the idle OTA slot and decides
 * whether a freshly installed image is kept. Decisions that do not touch flash
 * or the network are in ota_logic.hpp.
 *
 * Rule this service maintains: an image in ESP_OTA_IMG_PENDING_VERIFY never
 * enters deep sleep. With CONFIG_BOOTLOADER_SKIP_VALIDATE_IN_DEEP_SLEEP the
 * bootloader reloads the last image on a deep-sleep wake without consulting
 * otadata, so a pending image would otherwise keep running until a full reset.
 */
class OtaService final {
public:
    enum class CheckResult : std::uint8_t {
        NoUpdate,
        Installed,
        Failed,
    };

    /** True when this boot runs an installed image that is not yet confirmed. */
    bool running_image_pending() const;

    /**
     * Self-test for a pending image: while RF is off, it verifies a 1-frame
     * camera capture and ensures camera power is disabled; then it joins Wi-Fi
     * and requires the gateway to acknowledge an "installed" report. On success
     * the image is marked valid and this returns; otherwise the device rolls
     * back and reboots.
     */
    void confirm_or_roll_back(CameraService &camera,
                              ConnectivityManager &connectivity) const;

    /** Rolls back (reboots) if the running image is still pending. */
    void refuse_sleep_while_pending() const;

    /**
     * End-of-session check while Wi-Fi is still up. Returns Installed once a
     * verified image is set as the next boot partition; the caller restarts.
     */
    CheckResult check_and_install(const ConnectivityManager &connectivity) const;
};

}  // namespace doorbell
