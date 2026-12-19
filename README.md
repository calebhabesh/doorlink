# <img src="docs/media/doorlink-logo.svg" width="34" height="40" align="absmiddle" alt="" /> Doorlink

Living in an apartment without a concierge, you're often left guessing who's at the door, and asking questions like "did my package arrive?". Providing an interface for visitors to notify me of package deliveries and general presence is really convenient.

Doorlink is a self-hosted smart doorbell built around a custom ESP32-S3 board and a Raspberry Pi, with no cloud subscription required. When a visitor presses the button:

- The board wakes, captures a still image, and sends the event to a local gateway on the Pi.
- The doorbell plays its own chime. If configured, the gateway also has Home Assistant play a chime on the home's smart speakers.
- The gateway stores the media, updates the web dashboard, and sends ntfy notifications to household members.

Visitors can also leave a voice message, and the household can answer with a stored voice reply (turn-based, not a live call). A full parts and cost breakdown is in the [docs](docs/parts.md).

<p align="center">
  <img src="docs/media/finished-enclosure.jpg" alt="Assembled Doorlink Prototype Mounted on a Wall" width="420">
  <br>
  <em>See the <a href="#finished-doorbell-enclosure">labelled enclosure</a>.</em>
</p>

## Demo

https://github.com/user-attachments/assets/69bbac34-c78c-457d-b82e-8ea92b961eb2

Recorded at my door on 2026-10-24: phone video of the doorbell beside a screen recording of the dashboard, synced and uncut.

- **Part 1:** a button press, the photo arriving, the desktop alert, and the Home Assistant chime.
- **Part 2:** a visitor voice message and a Push to Talk reply played back at the door.

Each part ends with step timings from the gateway logs.

## Prototype Status

The assembled Rev C board is mounted at my door on battery power and in daily use. It is a working prototype, not a qualified outdoor product.

- **Each press:** the board wakes from deep sleep, captures a QXGA image, uploads it over Wi-Fi, updates the dashboard, sends notifications, and goes back to deep sleep.
- **Photo delivery:** the gateway stored a photo for all 50 visitor presses from 2026-09-14 to 2026-11-29, excluding the demo recording on 2026-10-24.
- **Speed:** a median of 2.9 s from the press alert reaching the gateway to the photo being stored.
- **Audio:** the microphone, speaker, and stored voice-reply path have been exercised on hardware.

### Battery Life

Battery life is still being measured.

- **Observed:** the single-cell battery was installed in mid-September at about three-quarters charge (roughly 78%) and ran 11 weeks on it, until a recharge on 2026-12-01. Its last reading before then was 3.55 V on 2026-11-29.
- **Projected:** about 12 weeks per charge, at an average draw under 1 mA, from the first four weeks and 97 presses (roughly 78% down to 46%). This rests on an approximate starting reading and voltage-based percentages, not a measured current or an observed runtime.
- **Measuring now:** the gateway stores a battery reading on every press. The first fully observed cycle began on 2026-12-02 after a full charge, and its measured runtime will replace the projection when it ends.

## Upgrades With the Enclosure Closed

The enclosure has stayed closed since the doorbell went up. Everything in this section was added remotely:

- **Firmware** now updates over Wi-Fi.
- **Photo and voice cleanup** run on the Pi, which keeps each original and stores a cleaned copy for the dashboard. Both are plain Java in the gateway, with no native libraries.

The gateway measured the figures below on the Pi in December 2026.

### Firmware Updates Over Wi-Fi

- **When:** the doorbell checks for a new release at the end of a visit, and skips updates below 3.5 V.
- **Signed:** images are signed with an RSA-3072 key that stays on my development machine. The Pi only hosts them, and the doorbell rejects any image without a valid signature.
- **Rollback:** two app slots give automatic rollback. A new image is kept only after a self-test that reaches the gateway.
- **Tested:** a bench run on 2026-12-01 covered an install, a rollback after a failed self-test, a corrupted image, and an image signed with another key.
- **In use:** versions 6 and 7 installed over Wi-Fi on 2026-12-02, and versions 9 to 12 on 2026-12-16. Version 8 rolled back to version 7 because the gateway did not yet accept its new self-test report; version 9 is the same firmware under a new number.

See [over-the-air updates](docs/firmware-architecture.md#over-the-air-updates) for the details.

### Photo Cleanup

- **Problem:** the OV5640 adds faint vertical column stripes and grain to every photo.
- **Fix:** the gateway estimates and subtracts each column's brightness offset, then removes speckle, grain, and colour noise.
- **Result:** across the 42 measurable photos on the Pi, the median stripe strength fell from 2.75 to 0.23, a median of 7.5% left. The worst photo kept 50%.
- **About the metric:** stripe strength measures brightness offsets that repeat down each column, so dark vertical edges and text in the scene count too. The after figures overstate what is left.
- **Limits:** very wide bands are only partly removed, dark areas can look slightly smooth, and motion blur is untouched.
- **Speed:** about 25 seconds per photo on the Pi 4, in the background.

### Shorter Exposure

- **Problem:** visitors move, so long exposures blur faces.
- **Fix:** since firmware 7, the gateway chooses the camera's exposure profile. The doorbell fetches it at the end of each visit and uses it on the next, without a reflash.
- **Test:** 13 presses at the door compared five profiles under the hallway's constant light. At 33 ms, none of the 3 test photos had a blurred face, against 2 of 6 at 50 ms. The test was small and the visitor mostly stood still, so it shows the trade-off rather than a blur rate.
- **Trade-off:** a shorter exposure needs more gain for the same brightness, and more gain means more stripes, both before and after cleaning. The 33 ms photos looked too noisy in daily use, so the doorbell now uses the profile between the two.

| Profile | Exposure | Gain | Stripes, before → after cleaning |
| --- | ---: | ---: | --- |
| Original | about 100 ms | 2x | 2.4 → 0.20 (median) |
| First choice | up to 33 ms | about 6x | 7.6 → 0.41 (median) |
| **Current** | up to 66 ms | about 3x | 5.0 → 0.26 (its first photo) |

For a same-scene comparison, two 33 ms photos taken minutes before that first 66 ms photo measured 7.9 to 8.5 before cleaning and 0.42 to 0.75 after.

### Voice Message Cleanup

- **Problem:** recordings from the hallway come in quiet, hissy, and echoey.
- **Fix:** the gateway
  - filters out rumble;
  - reduces noise and the hallway's echo, with spectral suppression tuned to its reverberation time of about 1 s;
  - turns down steady whistles;
  - fades out the click of the button being released;
  - levels speech to a consistent loudness.
- **Result** across 11 hallway recordings:
  - median speech level rose from -37.2 to -21.7 dBFS;
  - median speech-to-noise ratio rose from 16.2 to 24.4 dB;
  - echo after words is 2.6 to 3.9 dB quieter than without the echo stage;
  - a steady 2906 Hz whistle in 9 of the 11, about as loud as the hiss around it, now sits 8 to 13 dB below that hiss.
- **About the metric:** speech level is measured over the speaking parts of each clip, and noise over its quietest parts.
- **Speed:** 0.2 to 1 s per clip on the Pi.

## How It Fits Together

```mermaid
flowchart LR
    A[Doorbell PCB<br/>ESP32-S3 · camera · audio] -->|Wi-Fi| B[Raspberry Pi gateway<br/>Spring Boot]
    B --> C[(PostgreSQL<br/>events)]
    B --> D[(MinIO<br/>images and audio)]
    B --> E[Next.js dashboard]
    B --> F[ntfy notifications]
    A --> G[Local doorbell chime]
    B -->|Configured webhook| H[Home Assistant]
    H --> I[Smart speaker chimes]
    E -->|Stored voice replies| B
```

- **Camera first:** the firmware captures the image before joining Wi-Fi, then powers the camera down.
- **Turn-based audio:** the visitor microphone and doorbell speaker do not run as a full-duplex call.
- **Device commands:** the Raspberry Pi also runs Mosquitto (MQTT).
- **Always on:** the gateway is best run on a device that is reliably always on, which is why I chose a Raspberry Pi.

### Household Alerts

- **Smart speakers:** the gateway sends an HTTP webhook to a Home Assistant automation, which plays a chime on all configured smart speakers in the home. This supplements the doorbell's local chime.
- **Phones and computers:** household members receive ntfy notifications through a shared topic on ntfy.sh. Tapping a notification opens the Doorlink dashboard in their browser.

The home installation uses both. Their settings are in the [gateway environment configuration](docs/pi-deployment.md#gateway-environment), and the local development profile turns both off.

## Hardware Gallery

This is my first PCB layout and my first time hand-soldering surface-mount parts, including the ESP32-S3 module and ICS-43434 microphone. It took three revisions to get here: some scope creep, plus a few dumb mistakes that waited until after I ordered the boards to announce themselves.

| Rev A | Rev B | Rev C |
| :---: | :---: | :---: |
| [![KiCad 3D render of the Rev A board](docs/media/pcb-rev-a-3d.png)](docs/media/pcb-rev-a-3d.png) | [![KiCad 3D render of the Rev B board](docs/media/pcb-rev-b-3d.png)](docs/media/pcb-rev-b-3d.png) | [![KiCad 3D render of the Rev C board](docs/media/pcb-rev-c-3d.png)](docs/media/pcb-rev-c-3d.png) |

All three revisions were assembled by JLCPCB and tested before settling on Rev C. Images are KiCad 3D renders of each revision.

- **Rev A → Rev B:** the largest change, adding substantially more components.
- **Rev B → Rev C:** corrected the mirrored pin mapping on the 24-pin camera FPC connector, plus smaller optimizations.

| Rev C Schematic |
| :---: |
| [![Rev C Schematic](docs/media/schematic.png)](docs/media/schematic.png) |

<a id="finished-doorbell-enclosure"></a>

| Copper Layers (F.Cu and B.Cu) | Rev C Before ESP32 and Mic Soldering | Front Lid Marked Out | Finished Doorbell Enclosure (Labelled) |
| :---: | :---: | :---: | :---: |
| <a href="docs/media/pcb-copper-layers.png"><img src="docs/media/pcb-copper-layers.png" alt="PCB Copper Layers (F.Cu and B.Cu)" width="416"></a> | <a href="docs/media/rev-c-before-esp32-microphone.jpg"><img src="docs/media/rev-c-before-esp32-microphone.jpg" alt="Rev C Board Before ESP32 and Microphone Soldering" width="525"></a> | <a href="docs/media/front-lid-marked-out.jpg"><img src="docs/media/front-lid-marked-out.jpg" alt="Front ABS lid covered in masking tape with hand-drawn camera, PIR, button, LED, and speaker cutout positions" width="476"></a> | <a href="docs/media/finished-enclosure-labeled.jpg"><img src="docs/media/finished-enclosure-labeled.jpg" alt="Mounted doorbell with labels for the camera, motion sensor, status light, doorbell button, speaker grille, charge light, ABS enclosure, hidden left-side microphone port, and hidden underside USB-C port" width="873"></a> |

| Bench Bring-Up | Populated PCB | Enclosure Wiring |
| :---: | :---: | :---: |
| ![Board and Peripherals During Bench Testing](docs/media/bench-bringup.jpg) | ![Rev C PCB Fitted in the Open Enclosure](docs/media/assembled-pcb.jpg) | ![Board, Battery, Button, and Speaker During Enclosure Assembly](docs/media/wired-interior.jpg) |

### Key Parts

| Role | Part |
| --- | --- |
| Microcontroller | ESP32-S3-WROOM-1-N16R8 |
| Camera | OV5640 |
| Microphone | ICS-43434 |
| Amplifier | MAX98357A |
| Battery charger | MCP73871 |
| 3.3 V regulator | TPS63802 |

The [PCB overview](pcb/README.md) links the KiCad source and exact Rev C manufacturing files.

### Door Mounting

The enclosure is attached to my apartment door with two pairs of white Command Large picture-hanging strips, arranged vertically on its back.

- **Strength:** 3M rates four pairs for 16 lb (7.2 kg), so two pairs work out to about 8 lb (3.6 kg). That is several times the doorbell's weight, and more than enough to hold it securely in daily use.
- **No holes:** the strips are removable, so there is nothing for building management to object to.
- **Not tamper-proof:** someone determined enough could pull the doorbell off the door 😅.

## Explore the Project

| Area | Contents |
| --- | --- |
| [`main/`](main/) | ESP-IDF firmware and routed board pin map |
| [`config/firmware/`](config/firmware/) | Firmware build presets and archived camera configurations |
| [`gateway/`](gateway/) | Spring Boot event API, persistence, media storage, and notifications |
| [`dashboard/`](dashboard/) | Next.js event and intercom interface |
| [`pcb/`](pcb/) | KiCad project and manufacturing records |
| [`docs/parts.md`](docs/parts.md) | Main unit parts and CAD cost |
| [`docs/firmware-architecture.md`](docs/firmware-architecture.md) | Firmware flow and validation status |
| [`docs/hardware-bringup.md`](docs/hardware-bringup.md) | Detailed Rev C hardware test record |

### Dashboard Preview (Synthetic Data)

<p align="center">
  <a href="docs/media/dashboard-sample.webp"><img src="docs/media/dashboard-sample.webp" alt="Doorlink dashboard showing synthetic session data and a generated doorbell-camera view" width="900"></a>
</p>

This preview uses synthetic session data and a generated doorbell-camera view. My actual dashboard is hosted on a subdomain with authenticated access. The [demo](#demo) shows it in presentation mode, which hides sessions from before the recording.

## Run Locally

### Local Stack

Install Docker Compose, Java 21, and Node.js with npm. Then, from the repository root:

```bash
(cd dashboard && npm ci)
./scripts/run-dev.sh
```

- The gateway uses port 8081 and the dashboard runs at [localhost:3001](http://localhost:3001).
- On first run, enter the setup token printed by the launcher.
- Ctrl+C stops the stack.
- The credentials in `.env.dev` are for local development only.

### Firmware

Firmware builds require ESP-IDF.

1. Copy `main/config.example.h` to `main/config.h`, which git ignores.
2. Set your Wi-Fi and gateway values in it.
3. Build with the safe or production commands in [firmware architecture](docs/firmware-architecture.md).

Raspberry Pi deployment is documented in [docs/pi-deployment.md](docs/pi-deployment.md).

## License

- Software and written documentation: [MIT](LICENSE).
- KiCad hardware designs and manufacturing files under `pcb/`: [CERN-OHL-P-2.0](pcb/LICENSE).
- [Project photographs](docs/media/README.md): [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).
