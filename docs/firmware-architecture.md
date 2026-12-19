# Firmware architecture

The firmware uses controlled C++ for event orchestration while retaining C for
the proven hardware and ESP-IDF-facing layers. Exceptions and RTTI are disabled.
The default build remains the core-only safe image; production mode is an
explicit, isolated configuration.

## Runtime path

`app_main.cpp` selects either a diagnostic image or `DoorbellController`.
Production mode (Firmware v12) follows this bounded session sequence:

1. `BOOTING`: `wake_stub.c` captures the RTC slow-clock tick count in
   `RTC_DATA_ATTR` (`rtc_timer_ll_get_cycle_count(0)`) on EXT0 wake, which
   `wake_stub_consume_boot_to_app_ms()` converts to `bootToAppMs` at
   `DoorbellController::run()` entry. The controller reapplies the retained
   camera/audio-safe GPIO state, releases sleep holds without a pad glitch,
   resolves the NVS brownout latch (`ESP_RST_BROWNOUT` -> `audio/cam_ovl_safe`,
   cached in `RTC_DATA_ATTR`), classifies the wake, and performs a fast
   8-sample GPIO1 battery ADC read (`200 us` spacing).
2. `LOCAL_CHIME`: `chime_policy.hpp` selects the guarded camera-overlap
   attenuation (`9 dB` when battery `>= 3,750 mV` and unlatched, else `12 dB`
   safe fallback) and passes it to
   `chime_player_set_camera_overlap_attenuation_db()` before starting the
   remastered chime asset. One playback claim, including rapid repress
   retriggers, has a 15-second wall limit and a 1.5-second zero-progress I2S
   limit.
3. `CAPTURING`: with RF off (`PWR-01`), enable GPIO42/U9 (`20 ms` rail settle,
   preceded by a `20 ms` stagger—`40 ms` total—when the low-power overlap chime
   owns `AMP_EN`),
   initialize the OV5640 via vendored `components/esp32-camera` with the
   driver's original startup delays and a deferred `esp_camera_start()` after
   orientation, full-readout, AEC, and gain-ceiling setup (one retry if it
   fails), capture a frame whose white balance has settled (see below), as QXGA (`2048x1536` default,
   `frame_size_mode = 0`) or gateway-selected `xga-fast` (`1024x768` 2x2
   binned, `frame_size_mode = 1`), copy the JPEG to owned PSRAM, return the
   frame, deinitialize the driver, and disable U9 (`PWR-02`). Diagnostic SCCB
   register dumps (`log_sensor_diag()` and `0x5306`/`0x5308` readback) are
   gated behind `ESP_LOG_DEBUG` so production `WARN` builds avoid redundant
   I2C reads while keeping `read_aec_state()`.
4. `CONNECTING` / `TRIGGERING`: connect Wi-Fi after shutter close using pre-start
   static IP (`esp_netif_dhcpc_stop()`, `esp_netif_set_ip_info()`,
   `esp_netif_set_dns_info()` before `esp_wifi_start()`), `WIFI_STORAGE_RAM`
   (preserving PHY calibration in NVS), and the `RTC_DATA_ATTR` AP
   BSSID/channel cache (`s_ap_cache`). With nothing cached, or when the cached
   access point fails, it scans every channel and joins the strongest match. Post the authenticated session/press trigger to
   `/api/events/trigger` with optional per-stage timing telemetry
   (`bootToAppMs`, `batteryReadMs`, `cameraInitMs`, `cameraCaptureMs`,
   `wifiConnectMs`, `pressToTriggerMs`, `wifiAuthMode`, `overlapAttenDb`,
   `telemetryFlags`, and `wifiDetail`).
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

Repository layout keeps firmware sources under `main/` with the vendored
camera driver in `components/esp32-camera/`, Spring Boot gateway under
`gateway/`, Next.js dashboard under `dashboard/`, and local Docker Compose
infrastructure (`docker-compose.yml`) at the repository root.

| Layer | Language | Responsibility |
| --- | --- | --- |
| `DoorbellController` | C++ | State machine, event type, brownout latch, telemetry assembly, shutdown orchestration |
| `controller_logic.hpp` | C++ | Hardware-free decisions the controller uses: shared-deadline retries, button debouncing, session limits, recording budgets, wake classification, and the per-state Wi-Fi/camera power flags |
| `chime_policy.hpp` | C++ | Hardware-free Press 1 camera-overlap attenuation (`9 dB` target vs `12 dB` low-battery/brownout fallback) and telemetry flag logic |
| `camera_tuning_logic.hpp` | C++ | Hardware-free gateway settings JSON parsing (`frameSizeMode` optional) and NVS format `1`/`2` blob encoding/decoding |
| `CameraService` / `CapturedImage` | C++ | RAII ownership of the PSRAM JPEG, RTC/NVS tuning cache (`CAM2`), and one capture retry |
| `ConnectivityManager` | C++ | Bounded Wi-Fi/upload lifecycle, trigger telemetry forwarding, and shutdown guard |
| `IntercomService` / `intercom_protocol` | C++ | Signed command validation, fragment assembly, URL policy, and bounded playback |
| `AudioService` / `chime_player` | C++ / C | Deadline-bound I2S ownership, capture, playback, runtime overlap attenuation, and fail-safe teardown |
| `PowerManager` / `wake_stub` | C++ / C | Wake classification, RTC slow-clock wake timestamping, stuck-input handling, and deep-sleep entry |
| `camera_capture` / `components/esp32-camera` | C | Vendored OV5640 driver (original delays, deferred `esp_camera_start()`), QXGA/XGA capture, white-balance check, and guaranteed frame/driver/power cleanup |
| `camera_power`, `ov5640_mode_fix`, `battery_monitor`, `wifi_bringup` | C | Auditable hardware sequencing, fast 8-sample ADC read, pre-start static IP + RTC AP cache Wi-Fi bringup, and diagnostics |

There is no inheritance hierarchy, exception path, or RTTI dependency.
Follow-up turn metadata is bounded heap state and visitor WAV/JPEG payloads use
PSRAM where available. ESP-IDF errors remain `esp_err_t`. The chime is raw
44.1 kHz 16-bit signed little-endian stereo PCM in
`main/assets/doorbell_chime.pcm` (deterministically remastered from the original
asset by `scripts/remaster-chime.py`), embedded with `EMBED_FILES`. Camera tuning
persists in NVS format `2` (8 bytes, including `frame_size_mode`) while
decoding legacy format `1` (7 bytes) blobs transparently.

## Host tests and CI

`controller_logic.hpp`, `intercom_protocol`, `ota_logic.hpp`,
`camera_tuning_logic.hpp`, and `chime_policy.hpp` take time, pin levels,
voltages, and payloads as inputs and include no FreeRTOS or ESP-IDF driver
headers, so `./scripts/test-firmware-guards.sh` compiles them for a PC with
warnings as errors, using the stub headers in `tests/firmware/host/`, and runs
`tests/firmware/`. The host suite covers retry deadlines and backoff, button
debounce and release detection, session idle and hard limits, recording budgets,
wake classification, `PWR-01` state-flag invariants, OTA decisions, `frameSizeMode`
and v1/v2 NVS blob compatibility, and `chime_policy` overlap attenuation clamping.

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
  on timer/channel 0. Each press starts the ring, and only the end of the
  session, sleep, or an update restart stops it. Until version 11 the recording
  tasks also stopped it, so after a first tap it went out when the chime ended;
  version 8's shorter chime (1.79 s instead of 2.96 s) moved that to the end of
  the 1.8 s fade-in, and the pulse disappeared.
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

Both configurations build with ESP-IDF 6.0.1. In Firmware v8,
`config/firmware/sdkconfig.production.defaults` disables `CONFIG_SPIRAM_MEMTEST`
(skipping the 8 MiB PSRAM read/write test on every deep-sleep wake), selects
240 MHz CPU (`CONFIG_ESP_DEFAULT_CPU_FREQ_MHZ_240=y`), enables `-O2` performance
optimization (`CONFIG_COMPILER_OPTIMIZATION_PERF=y`), and sets
`CONFIG_LOG_DEFAULT_LEVEL_WARN=y` (`CONFIG_LOG_DEFAULT_LEVEL=2`) while
preserving `CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE=y`,
`CONFIG_BOOTLOADER_SKIP_VALIDATE_IN_DEEP_SLEEP=y`, RSA app signing, and
`CONFIG_ESPTOOLPY_FLASHMODE_DIO=y`. For reference, the signed v7 release image
was 1,708,032 bytes (~1.63 MiB, leaving ~59% of a 4 MiB OTA slot free), and
v8's remastered chime asset trims ~206 KB of embedded PCM.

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
  `ESP_OTA_IMG_PENDING_VERIFY` before anything else. In Firmware v8,
  `OtaService::confirm_or_roll_back(CameraService &, ConnectivityManager &)`
  runs a two-step self-test:
  1. While Wi-Fi RF is off (`PWR-01`), run a bounded 1-frame capture
     (`camera.capture(test_image, 4000)`), release `test_image.reset()`, and
     verify `!camera_power_is_enabled()` (disabling if needed). If capture fails
     or camera power remains active, it immediately rolls back without enabling
     Wi-Fi.
  2. With camera power off, join Wi-Fi and require the gateway to acknowledge an
     `installed` report (carrying `detail` such as
     `self_test_passed:cam_1820ms:awb_0563_0400_0699`: capture time and the
     red, green, and blue white-balance gains in hex, `0400` = 1.0x),
     then mark the image valid. On failure or `CONFIG_SMART_DOORBELL_OTA_TEST_FAIL_SELF_TEST`,
     it marks the image invalid and reboots into the previous one.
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

The production controller takes a calibrated 8-sample +BATT reading (`200 us`
spacing in Firmware v8; previously 16 samples × 2 ms) from GPIO1 before starting
the speaker, camera, or radio. The gateway keeps one reading per wake in
`battery_readings`, which the storage limit never deletes, and System Health charts
it with a coarse, explicitly estimated one-cell Li-ion percentage. A charge is
inferred when a reading rises at least 150 mV above the previous one; drain rate
and time left are least-squares estimates over the current charge's
voltage-derived percentages, not fuel-gauge measurements. The gateway sends one
ntfy alert per charge when a reading falls below 3.60 V. The firmware still has
no low-battery cutoff, and charger state and thermistor temperature are not
reported.

**White balance.** The camera is powered off between photos, so its automatic
white balance starts from nothing on every press, and a photo taken before it
settles is green. Versions 8 and 9 cut the driver's startup delays from about
700 ms to 110 ms and took green photos; version 10 restores them. As a guard,
`camera_white_balance.h` compares the sensor's live gains (`0x3400`-`0x3405`)
before and after each frame and gives up at most three frames (about 224 ms
each) until a correction is applied and steady, then keeps the photo either way.
`telemetryFlags` bit 6 (`0x40`) means it waited for another frame, and bit 7
(`0x80`) that white balance had still not settled. Shortening the startup delays
again needs a check of photo colour, not only of a valid JPEG.

The current production flow supersedes the USB-validated trigger-first order:
the first frame (QXGA default, or optional gateway-selected `xga-fast`) is
captured before Wi-Fi starts, then its owned JPEG is uploaded before the
controller waits for a held-button recording. Repress lifecycle work may remain
ordered for persistence, but only the press reserved for immediate controller
handling can dispatch remote alerts; all others are registered with alerts
permanently suppressed. Repress local acknowledgements remain opportunistic and
are never queued behind microphone or homeowner audio. EXT0 is re-armed only
after session close, cleanup, and the existing button-release guard.

**Firmware v12 validation status:** Version 9 is version 8's firmware under a new
number. Version 8 was installed over the air on 2026-12-16 and rolled back to
version 7 because the gateway rejected its self-test report, and a doorbell
never reinstalls a version it rolled back. The software behavior is covered by
the firmware host tests (`./scripts/test-firmware-guards.sh`), gateway tests
(`./mvnw -B test`, including `PhotoDenoiser` bit-identical parallelization and
`/trigger` fast-path telemetry), and ESP-IDF v6.0.1 production build/release
verification. Version 9 installed over the air on the door-mounted board on
2026-12-16 and passed its self-test (`cam_fast`, 1,187 ms), but its photo was
green (see White balance above), so its camera timings are not valid targets.

Its first press, on battery at 4.04 V, measured `bootToAppMs` 44,
`batteryReadMs` 2, `cameraInitMs` 153, `cameraCaptureMs` 1,201,
`wifiConnectMs` 190 (cached reconnect, `WPA2_PSK`), and `pressToTriggerMs`
1,455, with `-9 dB` overlap and no brownout, low-battery, or camera-fallback
flag.

Version 10 installed over the air the same evening and passed its self-test
(2,198 ms, white-balance gains `0541/0400/0701`). Its first three presses, on
battery at 4.04 V, took photos with normal colour:

| Measurement | Press 1 | Press 2 | Press 3 |
| --- | --- | --- | --- |
| Camera profile | sharp | sharp | balanced |
| `cameraInitMs` | 743 | 743 | 743 |
| `cameraCaptureMs` | 2,203 | 2,202 | 2,196 |
| `wifiConnectMs` | 71 | 153 | 2,250 |
| `pressToTriggerMs` | 2,337 | 2,418 | 4,509 |
| `telemetryFlags` | `0x42` | `0x42` | `0x44` |

Every press gave up at least one frame while white balance settled (`0x40`).
Press 3 missed the cached Wi-Fi reconnect (`0x04`) and fell back to a normal
scan, which added about 2 s. Three presses are not a distribution: typical
latency, how often the cached reconnect misses, `-9 dB` stability at lower
battery voltage, and measured hallway chime loudness are still **pending
measurement**. Version 7 recorded no timings, so there is no measured
before-and-after comparison.

Version 11 changes only when the button ring turns off. It installed over the
air the same evening and passed its self-test (2,192 ms, gains
`0541/0400/0728`). The host tests do not cover the ring; its pulse was confirmed
by eye on the door-mounted board. Its first press took 4,763 ms to trigger
because the cached Wi-Fi reconnect missed again (`wifiConnectMs` 2,503). Across
the seven timed presses on versions 9 to 11 it missed twice, adding about 2 s
each time. Version 11 does not report the disconnect reason.

The access points' own logs narrowed it down. The network is a mesh whose two
units share one name and channel. Quick reconnects to the unit that heard the
doorbell at -71 to -74 dBm failed 2 of 4 times, and to the one at -61 to -65 dBm
0 of 3. An update restart clears the cache, and the `WIFI_FAST_SCAN` used until
version 11 joins the first unit that answers and ignores `sort_method`, so the
weaker one could be remembered.

Version 12 uses `WIFI_ALL_CHANNEL_SCAN` whenever nothing is cached or the cached
reconnect fails, so it joins and remembers the strongest unit. The quick
reconnect itself is unchanged. It also reports each connection:
`wifi_connect_detail.h` writes one line per first press, stored in
`events.wifi_detail` and logged by the gateway, with the access point used (the
last two bytes of its address), its signal, and the number of failed attempts,
then for a failed quick reconnect the access point tried, the ESP-IDF
`wifi_err_reason_t` code, its signal, and the time it took. For example
`ap=a1b2,rssi=-58,fails=1,tried=c3d4,reason=2,tried_rssi=-71,after=312`.
Version 12 installed over the air on 2026-12-16 and passed its self-test
(2,192 ms, gains `0541/0400/0725`). The access points' logs show it joined the
stronger unit after the update restart, and its first press reconnected to that
unit in 101 ms (-62 dBm, no failed attempts) and triggered in 2,365 ms. One
press does not show that the misses are gone, and what a full scan costs after
one is still **pending measurement**.

Version 13 raises the TCP send buffer from 5,760 to 23,040 bytes
(`CONFIG_LWIP_TCP_SND_BUF_DEFAULT`), from 4 full packets in flight to 16. In an
upload recorded at the Pi on 2026-12-19, a 346 KB photo took 12.6 s and never
had more than 5,760 bytes unacknowledged. After one lost packet, the three
behind it reached the Pi as two, so it sent two duplicate acknowledgements. lwIP
resends early only after three, so that upload stalled for 2.5 s. The larger
buffer does nothing about interference on the Wi-Fi channel. Its internal memory
use on the device is **pending measurement**.

Version 13 installed over the air on 2026-12-19 and passed its self-test
(2,190 ms, gains `0541/0400/0728`). Its five presses that afternoon uploaded 141
to 148 KB each at 126.5, 29.7, 60.0, 18.8, and 180.3 KB/s. Two version 12 presses
the same afternoon managed 27.6 and 34.4 KB/s. That does not show the buffer
helped: the fastest press never had more than 5,760 bytes in flight. Of the 16.7 s
those five uploads took, 7.7 s went on waiting to resend lost packets. The access
point marked 52 to 95% of the doorbell's packets as retries and never showed it
in power-saving mode.

Version 14 lowers `CONFIG_LWIP_TCP_TMR_INTERVAL` from 250 to 100 ms. lwIP counts
its resend wait in steps of twice that interval, so on this link the wait stayed
near 1.0 to 1.5 s, although 99% of the 703 round trips recorded that day took
under 0.3 s. Modelled on those round trips, the median wait falls from 1.25 to
0.50 s, with needless resends on 0.04% of them. It does not prevent the losses.

A sixth version 13 press, the one that installed version 14, managed 13.2 KB/s.
Version 14 passed its self-test on 2026-12-19 (2,196 ms, gains
`051a/0400/0720`). Its first press, made from inside the apartment, managed
8.7 KB/s: 238 KB took 27.2 s, close to the 30 s upload limit. The next four,
made standing in front of the doorbell, uploaded 141 to 142 KB each at 173.7,
64.0, 146.2, and 21.1 KB/s. Later in an upload most resends came within 0.6 s,
but two waits lasted 1.1 and 2.0 s. The shorter wait needs several clean replies
to take hold, so a loss at the start still waits about 1.4 s, doubling if the
resend is lost too. Alerts were not delayed: all five left 2.4 s after the press.
These presses are too few, and their conditions too different, to show that
either change made uploads faster. Why some uploads lose packets is still
unknown: background noise on the channel was similar after fast and slow ones.
