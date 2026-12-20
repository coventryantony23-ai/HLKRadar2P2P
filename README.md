# HLK Radar P2P

One Android app for HLK-LD2410C radars, other Bluetooth sensors and the phone's camera,
with a remote link between **Phone A** (station, at home) and **Phone B** (viewer, anywhere).

## Features

**Sensors**
- Several **HLK-LD2410C** radars at once (one Bluetooth connection each), with live radar view, distance zones (far / rose / red), password, rename and "Bluetooth off".
- Other **Bluetooth sensors** in the open **BTHome v2** format (door/window, motion, temperature & humidity, buttons; e.g. Shelly BLU, thermometers with BTHome firmware). Encrypted BTHome is not supported.
- **Camera motion** – use the app without a radar: drag a detection area (rose) and a red box on the camera picture.
- **Rules**: "when sensor X is red [for N s] and sensor Y … [between times] → beep / alarm / photo / video / alert Phone B".

**Alerts & history** (as before)
- Beeps per zone with tones, volume, speaker/headphones output, shared or per-radar settings.
- 30-day log of every sensor, graph with zone bands and your own colours, filters by sensor and zone, CSV export, recording schedule.

**Remote (Phone A ↔ Phone B)**
- Pair with a **QR code** or a **6-digit code** (Phone A must allow it). Each viewer gets its own key; Unlink really cuts it off.
- Live **status and alerts** on Phone B (notification), alert photos downloaded automatically.
- **Remote alarm** on Phone A: siren, beeps or a spoken message at full alarm volume, flashing screen and torch, auto-stop.
- **Live view and talk** directly phone to phone (**WebRTC**): flip camera, hold-to-talk or full call.
- **Photos** and **video recording** from Phone A, saved on Phone B and/or Phone A (switches). Recordings are picture only (no sound).
- Phone A settings: auto-answer or ask, allow remote alarm, camera PIN, auto photo / auto video on red, keep media on A, privacy hours, dedicated station mode.

## Connection ("meeting point")

The phones need a small relay only to find each other; picture and sound go directly phone to phone.
All relay messages are end-to-end encrypted (AES-256-GCM).

| Option | Setup |
|---|---|
| **Free relay** (default) | Nothing. Uses the public ntfy.sh server. Best for testing; rate-limited, no guarantees. |
| **Firebase** | Create a free Firebase project → Realtime Database → copy its URL into Remote › Connection. Rules: `{"rules": {"hlk": {".read": true, ".write": true}}}` (messages are encrypted). |
| **Own server** | Run `server/relay.js` (Node + `ws`) behind HTTPS, enter `wss://…` in the app. |

**TURN:** mobile networks often block direct links. If live view says it can't connect, add a TURN server (e.g. a free tier from a hosted TURN provider, or your own coturn) in Remote › Connection on **both** phones.

## Tips for Phone A
- Keep it on a charger, with the app open (Dedicated station mode keeps the screen on).
- Allow notifications, camera and microphone. Turn off battery limits for the app.

## Build
GitHub Actions builds a debug APK on every push to `main`: see **Actions › Artifacts**, or the `apk` branch (`HLK-Radar-P2P.apk`).
Locally: Android Studio (JDK 17) or `./gradlew assembleDebug`.
