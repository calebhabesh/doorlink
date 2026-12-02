# Firmware architecture

The firmware uses controlled C++ for event orchestration while retaining C for
the proven hardware and ESP-IDF-facing layers. Exceptions and RTTI are disabled.
The default build remains the core-only safe image; production mode is an
explicit, isolated configuration.

## Runtime path

`app_main.cpp` selects either a diagnostic image or `DoorbellController`.
Production mode follows this bounded session sequence:

1. `BOOTING`: reapply the retained camera/audio-safe GPIO state, release the
   sleep holds without a pad glitch, and classify the wake.
2. `LOCAL_CHIME`: start the bounded low-power camera-overlap chime profile. One
   playback claim, including rapid repress retriggers, has a 15-second wall
   limit and a 1.5-second zero-progress I2S limit.
3. `CAPTURING`: with RF off, enable GPIO42/U9, initialize the OV5640, capture QXGA, copy the
   JPEG to owned PSRAM, return the frame, deinitialize the driver, and disable
   U9.
4. `CONNECTING` / `TRIGGERING`: connect Wi-Fi after shutter close and post the
   authenticated session/press trigger.
5. `UPLOADING`: independently POST available JPEG and visitor WAV media under
   stable per-press identifiers. All retries share one stage wall deadline.
6. `VISITOR_RECORDING`: if GPIO2 remains held after the first chime, or on any
   later press, retain 1-15 seconds of release-driven microphone audio.
7. `PTT_SESSION`: accept only HMAC-authenticated MQTT commands for the active
   random session, reject replay IDs, and queue homeowner playback behind any
   active visitor capture. Media and acknowledgement URLs must match the exact
   configured gateway origin and route; redirects are disabled.
8. `SHUTTING_DOWN`: explicitly close the gateway session, release media, stop
   Wi-Fi, drive the load gates and I2S pads safe, latch those states, configure
   wake sources, and enter deep sleep.

Camera and Wi-Fi are deliberately non-overlapping high-load phases. The camera
frame never survives camera-driver shutdown; only the owned PSRAM copy does.
The event ID also makes a retry after a lost HTTP response idempotent at the
gateway and gives media a stable object key.

## Ownership and boundaries

| Layer | Language | Responsibility |
| --- | --- | --- |
| `DoorbellController` | C++ | State machine, event type, shutdown orchestration |
| `controller_logic.hpp` | C++ | Hardware-free decisions the controller uses: shared-deadline retries, button debouncing, session limits, recording budgets, wake classification, and the per-state Wi-Fi/camera power flags |
| `CameraService` / `CapturedImage` | C++ | RAII ownership of the PSRAM JPEG |
| `ConnectivityManager` | C++ | Bounded Wi-Fi/upload lifecycle and shutdown guard |
| `IntercomService` / `intercom_protocol` | C++ | Signed command validation, fragment assembly, URL policy, and bounded playback |
| `AudioService` / `chime_player` | C++ / C | Deadline-bound I2S ownership, capture, playback, and fail-safe teardown |
| `PowerManager` | C++ | Wake classification, stuck-input handling, and deep-sleep entry |
| `camera_capture` | C | OV5640 configuration and guaranteed frame/driver/power cleanup |
| `camera_power`, `ov5640_mode_fix`, bring-up modules | C | Auditable hardware sequencing and diagnostics |

There is no inheritance hierarchy, exception path, or RTTI dependency.
Follow-up turn metadata is bounded heap state and visitor WAV/JPEG payloads use
PSRAM where available. ESP-IDF errors remain `esp_err_t`. The chime is raw
16-bit mono 44.1 kHz PCM in `main/assets/doorbell_chime.pcm`, embedded with
`EMBED_FILES`.

## Host tests and CI

`controller_logic.hpp` and `intercom_protocol` take time, pin levels, and
payloads as inputs and include no FreeRTOS or driver headers, so
`./scripts/test-firmware-guards.sh` compiles them for a PC with warnings as
errors, using the stub headers in `tests/firmware/host/`, and runs
`tests/firmware/`. The controller tests cover retry deadlines and backoff,
button debounce and release detection, session idle and hard limits, recording
budgets, wake classification, and that no controller state can power the camera
while Wi-Fi RF is active (PWR-01).

`.github/workflows/ci.yml` runs those tests with GCC and Clang, builds the
production firmware in the `espressif/idf:v6.0.1` image with
`main/config.example.h`, runs the gateway tests, and lints, type-checks, and
builds the dashboard on every push to `main` and every pull request.

## Wake behavior

- GPIO2 `DOORBELL_IN`: EXT0, active low, routed 10 kOhm pull-up and debounce
  capacitor.
- GPIO3 `PIR_WAKE`: EXT1, active high, routed 100 kOhm pulldown through the
  populated Rev C R30 path.
- A held button or still-high PIR is excluded from that sleep cycle to prevent
  a rapid wake loop. A 30-second timer is enabled so the input can be checked
  again.
- Cold boot, timer-recovery wake, and unknown wake causes enter sleep without
  taking a picture.
- GPIO48 uses a non-blocking LEDC fade on timer/channel 1. Camera XCLK remains
  on timer/channel 0.
- Before deep sleep, GPIO42, GPIO44, and GPIO4-7 are individually held in their
  safe state. ESP32-S3's global digital deep-sleep hold is enabled for the two
  non-RTC load gates. Wake code programs the same safe state before releasing
  the latches.

## Builds

Safe core-only build:

```bash
idf.py build
```

Signed production release, built from a fresh `sdkconfig` and the committed
defaults:

```bash
./scripts/firmware-release.sh build
```

Do not reuse an old `sdkconfig.production`: values already set in an existing
sdkconfig override the defaults, so a pre-OTA file silently builds without
rollback or signature checking. The release script deletes its build directory
first and refuses to sign an image missing those options. For a quick unsigned
compile check, use a fresh sdkconfig path as CI does:

```bash
idf.py -B build-ci -D SDKCONFIG=build-ci/sdkconfig \
  -D 'SDKCONFIG_DEFAULTS=sdkconfig.defaults;config/firmware/sdkconfig.production.defaults' build
```

Both configurations build with ESP-IDF 6.0.1. The production image is about
1.63 MiB (padded and signed: 1,708,032 bytes) and leaves about 59% of a 4 MiB
OTA slot free.

## Over-the-air updates

Flash layout (`partitions.csv`): nvs at 0x9000 (unchanged from the factory
layout), otadata at 0xF000, phy_init at 0x11000, and two 4 MiB app slots,
ota_0 at 0x20000 and ota_1 at 0x420000. PHY calibration lives in NVS, so the
old phy_init offset does not matter.

- **Version:** a plain integer in `version.txt`, embedded as the app version.
  Pre-OTA builds report a git-describe string, which counts as 0.
- **Authenticity:** `CONFIG_SECURE_SIGNED_APPS_NO_SECURE_BOOT` with the RSA
  scheme. `esp_ota_end()` accepts an image only if it carries a valid signature
  from the key in the running app's own signature block. No eFuses are burned.
  The private key stays on the Arch machine at
  `~/.config/smart-doorbell/firmware-signing-key.pem`; the Pi only hosts files.
  The gateway manifest is untrusted: the version is re-read from the signed
  image before it is selected for boot.
- **Check:** at the end of a visitor session, after the gateway session is
  closed and while Wi-Fi is still up, the controller fetches
  `/api/firmware/manifest`. It downloads only if the offer is newer, is not the
  version it last rolled back from, has failed fewer than two times since the
  last reset, fits the slot, and this wake's battery reading is at least
  3.5 V. The erase, download, and verification share a 120-second deadline. A
  button press during an install is not handled. The status LED and button
  ring are already off by then, because they show only the visitor session.
- **Rollback:** the bootloader has `CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE`. The
  first boot after an install is a software reset, so the controller checks for
  `ESP_OTA_IMG_PENDING_VERIFY` before anything else. The self-test joins
  Wi-Fi and needs the gateway to acknowledge an `installed` report. It then
  marks the image valid, or marks it invalid and reboots into the previous one.
  With `CONFIG_BOOTLOADER_SKIP_VALIDATE_IN_DEEP_SLEEP`, a deep-sleep wake
  reloads the last image without consulting otadata, so `sleep()` also refuses
  to sleep on a pending image and rolls back instead. A crash or watchdog reset
  before confirmation is a normal reset, and the bootloader rolls back.
- **Limit:** rollback cannot rescue a confirmed image that later fails to arm
  its button wake. USB only enumerates while the chip is awake, so keep
  `PowerManager::enter_deep_sleep()` small and change it with care.
- **Reporting:** the manifest request carries the running and rolled-back
  versions, and installs and failures are posted to `/api/firmware/report`.
  System Health shows both, with the published version.

Publish a release for the doorbell to pick up at its next press:

```bash
./scripts/build-pi-production.sh --firmware-only --deploy
```

## Validation status

Implemented and independently proven hardware operations include QXGA capture,
camera shutdown, battery-only Wi-Fi upload, gateway persistence, dashboard
display, notifications, and isolated GPIO2 button and GPIO3 PIR wakes followed
by return to deep sleep. An RTC-fast wake stub gives immediate visual acknowledgement on D3
before the bootloader; GPIO48 begins its nonblocking ring animation as soon as
the application starts. Cold boots still validate the
application image. The pre-fast-trigger production controller has completed QXGA capture, HTTP
upload, cleanup, and return to deep sleep from both button and PIR triggers on
hardware; notification delivery and Doorlink display were observed for both
event types. The fast-trigger/idempotent-upload flow was USB-validated on Rev C
on 2026-08-05. Corrected PIR and button events received HTTP `200` for the early
trigger in approximately 1.2-1.6 seconds, fully stopped Wi-Fi before camera
startup, completed isolated QXGA capture, uploaded under the same event ID, and
returned to deep sleep. The gateway stored one event per ID and did not invoke
the chime again during upload. Production now leaves PIR event wake disabled
unless `CONFIG_SMART_DOORBELL_ENABLE_PIR_EVENTS` is explicitly selected. The
isolated GPIO48 diagnostic and production path both validated an off-to-full
1.8-second fade, 2.5-second hold, and 1.8-second fade-out without delaying Wi-Fi
or camera work. Camera
convergence remains the dominant image-delivery delay.
Deep-sleep current remains unmeasured. The earlier fixed-duration visitor audio
and stored PTT playback path passed hardware tests; release-driven capture and
multi-press arbitration are implemented and build-tested but still require an
instrumented board validation pass.

The over-the-air update work passed a bench run on 2026-12-01 with the
enclosure closed, following the sequence in `firmware-release-checklist.md`:

- The one-time USB flash installed version 1, which then ran the core flows:
  photo, repress, held-button voice message, homeowner replies and sleep.
- Version 2 installed over the air (download and verification took 8.3 s),
  confirmed itself after the restart, and ran after the next deep-sleep wake.
- Version 3, built to fail its self-test, rolled back to version 2 by itself.
  Version 2 did not fetch version 3 again.
- A corrupted version 4 failed its checksum twice (`verify_failed`), and the
  third offer was skipped without a download.
- Version 5, signed with another key, was rejected at the signature check.
- The low-battery skip was not run on hardware: the battery was charging at
  3.8 V. Host tests cover it.

Test images used versions 2 to 5, so the first real release is version 6.
Version 6 installed over the air on 2026-12-02 and confirmed itself after the
restart; version 7, which adds gateway-selected camera profiles, followed the
same day.
In the same run the status LED went out at the session end the doorbell had
reported. The gateway received each close within about 0.2 s of that time.

The 2026-08-23 pre-enclosure hardening pass added strict fragmented-MQTT
assembly, HMAC-SHA256 command authentication and replay rejection, gateway-only
URL policy, redirect suppression, shared wall deadlines for retries, bounded
I2S stall handling, a bounded greeting-task join with fail-safe sleep, and
deep-sleep GPIO retention. The host guard tests, all 42 gateway tests, and a
clean ESP-IDF 6.0.1 production build pass. This revision has not yet been
flashed or battery-cycle tested; see `firmware-release-checklist.md`.

The production controller also takes a calibrated 16-sample +BATT reading from
GPIO1 before starting the speaker, camera, or radio. The gateway keeps one
reading per wake in `battery_readings`, outside the event retention policy, and
System Health charts it with a coarse, explicitly estimated one-cell Li-ion
percentage. A charge is inferred when a reading rises at least 150 mV above the
previous one; drain rate and time left are least-squares estimates over the
current charge's voltage-derived percentages, not fuel-gauge measurements. The
gateway sends one ntfy alert per charge when a reading falls below 3.60 V. The
firmware still has no low-battery cutoff, and charger state and thermistor
temperature are not reported.

The current production flow supersedes the USB-validated trigger-first order:
the first QXGA frame is captured before Wi-Fi starts, then its owned JPEG is
uploaded before the controller waits for a held-button recording. Repress
lifecycle work may remain ordered for persistence, but only the press reserved
for immediate controller handling can dispatch remote alerts; all others are
registered with alerts permanently suppressed. Repress local acknowledgements
remain opportunistic and are never queued behind microphone or homeowner audio.
This revision is compiler- and gateway-test-verified and still needs
flashed-board timing validation. EXT0 is re-armed only after session close,
cleanup, and the existing button-release guard.
