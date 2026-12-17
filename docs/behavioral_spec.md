# Smart Doorbell Production Interaction Contract

This is the locked production behavior for Firmware v11 on the Rev C door-mounted
device. It defines product behavior; hardware-dependent timing, door-mounted
latency, and hallway chime loudness still require measurement and validation on
the assembled door-mounted board after OTA installation.

## Non-negotiable hardware rules

- `PWR-01`: Wi-Fi RF and `CAM_PWR_EN`/GPIO42 are never active together.
- `PWR-02`: Camera rails and `AMP_EN`/GPIO44 are disabled immediately after use.
- `MEM-01`: the camera frame is copied to owned PSRAM before its driver buffer is
  returned and U9 is disabled.
- `AUDIO-01`: local chime, visitor microphone, and homeowner reply are
  half-duplex users of the shared I2S bus.
- `SLEEP-01`: a button still held at shutdown is handled by the GPIO2
  wake-on-release guard; it must not cause a wake loop or another visitor event.

## Visitor session

The first debounced button press creates a random 32-character `sessionId` and
press ID `<sessionId>-1`. More button-down edges before session expiry create
ordered press IDs `<sessionId>-2`, `<sessionId>-3`, and so on.

The session ends at the earlier of:

- 60 seconds since the last visitor/PTT activity; or
- 90 seconds since the first press.

The firmware owns this end time. The first alert sends the time left, and
each activity that moves the end sends `POST /api/events/sessions/{id}/deadline`
with the new time left. The dashboard's reply-window badge counts down to that
moment, and the gateway accepts homeowner replies until then. The status LED
(D3) is lit from the wake until that moment, and the button ring stops with it.
The ring fades up on the first press, then pulses for the whole session. It
stays at full brightness while the button is held and returns to pulsing on
release; neither a short tap nor the end of a recording turns it off.
Closing the session, any firmware update check, and sleep follow with both
lights off. Firmware explicitly closes the session before sleep when the
gateway is reachable. If that close request is lost, the gateway treats the
session as ended at the last reported end time. Firmware that reports no end
time falls back to an estimate of the same 60/90-second limits from what the
gateway saw.

Every press is persisted with its own idempotency key. The first press dispatches
the indoor/Home Assistant chime immediately after the initial shutter closes.
Each fresh repress independently requests the whole-home chime; the gateway
drops requests during its playback cooldown instead of retaining a trailing
request. Represses that cannot be handled promptly remain persisted but are
ineligible for a delayed chime.

## First press

1. GPIO2 must remain stable for 20 ms.
2. Perform a fast 8-sample battery ADC read (200 us spacing) on GPIO1, then start
   the ring LED and the complete remastered local chime on the guarded
   camera-overlap profile (9 dB attenuation when battery >= 3,750 mV and no
   brownout latch is active; otherwise 12 dB).
3. Keep RF quiesced and start the initial snapshot (QXGA 2048x1536 by default,
   or 1024x768 2x2 hardware-binned XGA when the gateway selects `xga-fast`)
   without waiting for the camera-safe chime to finish, using the
   OV5640 driver's original startup delays. Keep the first complete frame whose
   white balance has settled, giving up at most three frames for it; do not
   spend frame periods on fixed convergence discards.
4. Return the camera frame, disable U9, connect Wi-Fi (using pre-start static IP
   and the RTC BSSID/channel cache with normal-scan fallback), and send the
   authenticated gateway trigger (including optional per-stage telemetry).
5. Upload the owned JPEG immediately, without waiting for button release or a
   visitor recording to finish.
6. If the visitor is still holding when the complete chime releases I2S, start
   the microphone immediately and record until release or the 15-second cap.
   Attach any retained WAV to the existing press in a separate upload.
7. Open the bounded homeowner reply window after the visitor turn finishes.

A visitor recording is retained only when it contains at least 1.0 second of
microphone audio. Releasing during the first chime, or before one second of
post-chime microphone audio, is a normal short press and creates no empty WAV.

## Later presses

- Restart LED acknowledgement on every valid down-edge.
- Start an onboard acknowledgement chime when I2S is idle. Never queue a
  delayed chime behind visitor microphone or homeowner playback. If a local
  chime is already audible, rewind its live stream at the next PCM chunk
  boundary so every valid physical down-edge gets prompt audible feedback.
- Treat repress chimes as interruptible: a visitor still holding after 1,200 ms
  stops the repress chime cleanly and receives the microphone. A tap may let
  its acknowledgement chime finish.
- Until that same down-edge has remained continuously held for 1,200 ms, it
  cannot reserve the microphone or stop a local chime. A newer down-edge
  invalidates every older pending hold classification, so an old tap cannot
  mistake the new press for its own continued hold.
- Retain visitor microphone audio only after the one-second recording threshold
  is crossed. Release creates one logical recording.
- A release followed by another hold creates another ordered press/recording.
- Keep the initial snapshot for the active session. Do not repower the camera
  for a repress: its RF-off capture boundary would make the global chime and
  intercom unavailable during the refresh. The next session takes a new image.
- Each repress launches a separate immediate gateway request from its physical
  edge while RF is available, independently of camera/media lifecycle work.
  A request already in flight causes the new edge to be dropped rather than
  queued. Later lifecycle or media work persists the press with
  `dispatchAlerts=false` and cannot manufacture a delayed whole-home chime.
- There is no three-press product limit. The 60/90-second session bounds and
  memory/queue limits are the safety boundary.

Recordings stay in bounded RAM through their upload attempt; firmware does not
write visitor audio to flash.

## Half-duplex arbitration

The first press starts a complete chime. A later deliberate 1,200 ms hold may
reclassify the active local stream as interruptible so the visitor can claim
the microphone. Established visitor/homeowner turns remain protected except at
the 90-second hard deadline:

1. The first local chime completes unless a subsequent held repress explicitly
   yields it to the microphone.
2. A repress acknowledgement may play only while I2S is otherwise idle; a
   sustained visitor hold or arriving homeowner WAV interrupts it cleanly.
   The repress does not claim the microphone window until its own continuous
   1,200 ms hold qualification completes.
3. An active visitor recording completes on release or at 15 seconds.
4. A homeowner reply received during visitor capture is queued.
5. The microphone is off while the queued homeowner WAV plays through the
   speaker.
6. An already-playing homeowner reply completes; a new visitor hold waits for
   I2S and records afterward if the visitor is still holding.
7. Session cleanup overrides queued work at the hard deadline.

Dashboard PTT records a stored 16 kHz mono PCM WAV; it is not a live phone call.
The gateway reports `ARMING` when it publishes the device command and reports
reply delivery only after the ESP32 playback acknowledgement.

## Speaker and camera power arbitration

The production speaker paths apply 6 dB of digital attenuation by default to
support the 4-ohm enclosure speaker without demanding the full-scale current
used during the failed integrated test. Repress chimes and homeowner replies both
use this 6 dB setting and a 15 ms linear fade-in/fade-out envelope. These values
are build-time configurable through
`CONFIG_SMART_DOORBELL_SPEAKER_ATTENUATION_DB` and
`CONFIG_SMART_DOORBELL_SPEAKER_RAMP_MS`. The embedded chime asset
(`main/assets/doorbell_chime.pcm`, deterministically remastered by
`scripts/remaster-chime.py`) is 44.1 kHz 16-bit signed LE stereo PCM trimmed to
~1.79 s with high-pass filtering, presence boost, dynamic compression/limiting,
and `-0.5 dBFS` peak normalization.

The initial camera capture runs before Wi-Fi startup so network latency cannot
move the shutter toward button release. Its owned JPEG is also uploaded before
joining a held-button recording. Gateway triggers remain idempotent per physical
`pressId`, and the gateway dispatches async Home Assistant chime and ntfy
notifications ahead of synchronous PostgreSQL writes while acknowledging and
persisting each press without waiting for Home Assistant. Whole-home webhook
delivery uses a 1.5-second leading-edge cooldown: the first request dispatches
immediately, requests during the cooldown are dropped, and the first request
after expiry dispatches immediately. No trailing webhook is retained, so rapid
presses cannot become a delayed playback burst. Repress uploads never act as
fallback chime requests.

The first press evaluates `chime_policy.hpp` against the wake's battery reading
and NVS brownout latch (`audio/cam_ovl_safe`, latched on `ESP_RST_BROWNOUT` and
cached in `RTC_DATA_ATTR`) to claim the guarded camera-overlap profile before
playback starts: 9 dB target attenuation when battery is at least 3,750 mV and
unlatched, or 12 dB fallback otherwise. Because this bounded profile is armed
before claiming I2S, RF shutdown and camera startup do not wait for the
complete waveform. Represses during the boundary restart the same complete quiet
waveform. If that low-power chime already owns `AMP_EN`, camera rail enable
waits for its 15 ms ramp plus a 5 ms guard (20 ms stagger) before adding the
camera load. Camera startup still refuses overlap with any unverified speaker
owner. Visitor microphone and homeowner playback retain I2S priority. Transient
I2S DMA backpressure during camera work is retried in place and is not treated as
the end of the chime.

Normal session expiry stops button monitoring first, then allows an already
audible local chime to drain before entering sleep. Firmware force-stops that
playback only when it remains active past the bounded four-second shutdown
deadline, which indicates a wedged audio path rather than an ordinary session
transition.

## Persisted and UI model

```text
Visitor session
├── Press 1
│   ├── optional snapshot
│   └── zero or more visitor recordings
├── Press 2
│   └── zero or more visitor recordings
└── homeowner reply turns
```

`sessionId`, `pressId`, `recordingId`, and reply `messageId` are stable retry
keys. The gateway emits lifecycle SSE updates (`session-started`,
`press-started`, `press-ended`, `session-updated`, and `session-closed`). Active
Event, Event Log, and Calendar render one grouped session, with an ordered
conversation timeline instead of one card per upload.

Legacy event rows remain readable during rollout; rows with the historical
`<sessionId>-<pressNumber>` pattern are grouped into closed sessions.

## Production constants

| Constant | Value |
| --- | ---: |
| GPIO2 stable debounce | 20 ms |
| Battery ADC read | 8 samples, 200 us spacing |
| Minimum retained visitor audio | 1,000 ms |
| Maximum visitor recording | 15,000 ms |
| Repress chime-to-microphone handoff | 1,200 ms |
| Production speaker attenuation (repress / PTT) | 6 dB |
| Speaker fade-in/fade-out | 15 ms |
| Camera-overlap chime | Full remastered waveform (~1.79 s) at 9 dB target attenuation (12 dB if < 3,750 mV or brownout latched) |
| Camera rail settle / overlap stagger | 20 ms settle / 20 ms overlap stagger (15 ms ramp + 5 ms guard) |
| Initial snapshot resolution | QXGA (2048x1536) default; optional `xga-fast` (1024x768 2x2 binned) |
| Discarded first-snapshot convergence frames | 0 fixed; up to 3 while white balance settles |
| Repress edge-request timeout | 750 ms, no waiting queue |
| Whole-home chime cooldown | 1,500 ms, leading edge, no queue |
| Session idle limit | 60,000 ms |
| Session absolute limit | 90,000 ms |
| Browser homeowner reply limit | 20,000 ms |

## Failure behavior

- Wi-Fi failure never prevents the complete first local chime or LED
  acknowledgement.
- The first chime is not stopped merely because time elapsed. A physical
  repress may restart its live stream from sample zero; a deliberate held
  repress may yield it to the microphone after 1,200 ms.
- After the final quick press, the restarted chime is allowed to complete.
  Repress chimes may also yield to homeowner WAV or safe shutdown.
- Camera failure leaves the early session/press alert intact and cuts camera
  power; the dashboard may show snapshot pending.
- A lost trigger or media response is retried with stable identifiers, so it
  does not create another notification or recording.
- Quiet speech is retained; firmware does not use voice-activity detection to
  discard it.
- The 15-second recording cap does not bypass stuck-button wake-on-release
  protection.
