# Firmware release checklist

This is the final pre-enclosure acceptance gate for the Rev C production
firmware. Passing the software checks makes the image a release candidate; it
does not replace current, temperature, supply-droop, or battery-life
measurements on the assembled device.

## Verified in the development checkout

- Fragmented MQTT messages are accepted only when every offset and total is
  contiguous, consistent, and leaves room for the terminator.
- Gateway commands use protocol `v1`, a unique UUID, and HMAC-SHA256 over every
  field consumed by firmware. Altered, unsigned, and recently replayed commands
  are rejected.
- Reply media and acknowledgement URLs must use the exact scheme, host, and
  port from `GATEWAY_API_URL`, plus the expected API path shape. Query strings,
  fragments, escapes, traversal, user-info, and redirects are rejected.
- One chime claim has a 15-second wall limit and a 1.5-second no-progress limit.
  Microphone capture, HTTP playback, stage retries, and the greeting task join
  use finite deadlines. A missed task join proceeds to safe sleep rather than
  returning with a live stack reference.
- `CAM_PWR_EN`, `AMP_EN`, I2S WS/SCK, speaker data, and microphone data are
  latched in their safe states through deep sleep and released glitch-free on
  wake.
- Production samples the populated GPIO1 battery divider before high-current
  peripherals start and reports calibrated millivolts on both the early event
  trigger and media upload. Dashboard percentage is an estimate; it is not a
  measured state of charge or a low-battery cutoff.

Run the reproducible software gates. CI (`.github/workflows/ci.yml`) runs the
same tests and production build on every push, but with
`main/config.example.h`, so build locally with the real `main/config.h` before
flashing:

```bash
./scripts/test-firmware-guards.sh

cd gateway
./mvnw test

cd ..
./scripts/firmware-release.sh build
```

The release build refuses uncommitted changes to firmware sources, so the
image on the device can always be traced to a commit. The device that was
installed until 2026-12-01 ran an uncommitted build; its exact flash contents
are backed up outside git in `build-device-backup/2026-12-01/`.

## Over-the-air releases

1. Commit the change and raise `version.txt`. The doorbell installs only a
   higher number, and never the version it last rolled back from.
2. Deploy the gateway first if the firmware depends on gateway changes. A new
   or changed update-report `detail` is one: a new image is kept only if the
   gateway acknowledges its self-test report, so add the exact string to
   `FirmwareControllerTest` first. Version 8 rolled back on 2026-12-16 because
   the gateway rejected the colon in its report.
3. Publish: `./scripts/build-pi-production.sh --firmware-only --deploy`.
4. Press the doorbell. Updates install at the end of the session when the
   battery reads at least 3.5 V. System Health's Firmware Updates section
   shows the running version and the last result.
5. Keep `~/.config/smart-doorbell/firmware-signing-key.pem` backed up. Images
   signed by any other key are refused, and replacing the key requires a USB
   flash.

Bench-test images come from the same script with
`DOORBELL_FIRMWARE_VERSION=N` and `DOORBELL_FIRMWARE_TEST=fail-self-test`,
`corrupt`, or `wrong-key`. Publish them only during a bench test, then publish
a real release over them.

## One-time USB flash to the OTA layout

The OTA-capable bootloader, partition table, and app must be installed once
over USB. This needs the plug in the orientation that carries data, an awake
window from one button press, and an untouched cable:

```bash
./scripts/firmware-release.sh build
./scripts/firmware-release.sh flash-usb
```

`flash-usb` keeps NVS and erases otadata. If the link drops, rerun it: once
esptool has the chip in download mode, the chip stays awake until reset.

Bench sequence after that flash, all with the enclosure closed:

1. Core flows on the new image: first press, photo, repress, held-button voice
   message, homeowner reply, and return to sleep.
2. N to N+1: publish version 2, press, and confirm the install, the restart,
   the `installed` report, and a normal press on version 2.
3. Rollback: publish a `fail-self-test` image as version 3, press, and confirm
   the device returns to version 2, reports `rolled_back`, and does not fetch
   version 3 again. It forgets this once a different version is offered and
   downloaded into that slot.
4. Refusal: publish `corrupt` and `wrong-key` images under new version numbers
   and confirm each is refused (`verify_failed`) and retried at most twice.
5. Low battery: confirm an offer is skipped below 3.5 V (bench supply or a
   partly discharged battery). Not run in the 2026-12-01 bench run, where the
   battery was charging; host tests cover it.
6. Deep-sleep wakes after each case run the expected image.

## Rollout order

The hardened firmware deliberately rejects commands from an older gateway.

1. Confirm the Pi and `main/config.h` use the same high-entropy
   `GATEWAY_API_KEY`.
2. Deploy and restart the gateway first:
   `./scripts/build-pi-production.sh --gateway-only --restart`.
3. Install the firmware: over the air for an OTA-capable device, or with
   `./scripts/firmware-release.sh flash-usb` for the one-time layout change.
4. Confirm a dashboard PTT start/cancel/reply round trip. The device log must
   show the MQTT subscription and normal playback, with no
   `unauthenticated intercom command` message for gateway-generated commands.

## Required physical acceptance before sealing

1. On USB power, run one complete press, QXGA capture, image upload, optional
   held-button recording, reply playback, session expiry, and return to sleep.
2. Repeat a complete cycle on battery only with the final camera, 4-ohm
   speaker, button, PIR harness state, and enclosure cable routing fitted.
3. During the battery cycle, check 3.3 V droop/reset behavior, image integrity,
   amplifier and regulator temperature, and camera shutdown. Exercise at least
   one repress during the bounded camera-overlap chime.
4. Confirm System Health shows a plausible battery voltage from that event and
   compare it with TP4 using a multimeter. Record the pair; the earlier 4.028 V
   firmware / 4.05 V meter result is only one calibration point.
5. Measure awake and deep-sleep current. Battery life remains unqualified until
   those values are recorded; do not infer it from the earlier one-cycle test.
6. Verify `CAM_PWR_EN` and `AMP_EN` remain low in deep sleep. If practical,
   confirm I2S WS/SCK are also low rather than floating.
7. Power-cycle twice from battery and confirm GPIO2 wakes once per press, the
   held-input guard does not create a wake loop, and every cycle returns to
   deep sleep.

Record the measurements in `docs/hardware-bringup.md`. Only then treat this
firmware and the assembled battery unit as production-signed-off.
