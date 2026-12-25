# Kove TFT

> **Download the latest APK:** [Releases — `kove-tft.apk`](https://github.com/benzoxerxi/kove-tft/releases/latest)
> (debug-signed demo build, no telemetry/ingest credentials; always the newest release at the top)

Open-source Android toolkit for working with the **Kove 525X TFT** cluster:

- **BLE live telemetry** — speed, odometer, trip, fuel/range, tyre pressure, firmware, TUC state
- **Diagnostic console** — live logs, custom JSON commands, optional remote log sink
- **TFT Navigation mode** — our own map (maps.benzos.uk) rendered on a private 800×480
  virtual display and encoded to the dash; the phone screen can be locked or off
- **TFT screen mirroring** — phone screen over the bike's local-only Wi-Fi AP (H.264, 800×480@30fps)
- **Incoming call banner on the TFT** — in TFT Navigation mode the dash shows the caller
  (name/number) while phone-side answer/end keeps working; cluster-button answer/decline
  is wired but unverified on the 525X (see `docs/PROTOCOL.md` §6)
- **Android Auto (beta)** — an embedded Android Auto Projection receiver (loopback to the
  phone's Android Auto "head unit server") renders Google Maps / media on the TFT; see below
- **QR pairing** — reads the dashboard's SoftAP QR and fills SSID + password

## 0.9.9 highlights

- **Android Auto receiver embedded** (AGPL-3.0, ported from MOTO-HUB / headunit-revived):
  `MENU → Android Auto` connects to Android Auto's head-unit server (`127.0.0.1:5277`), runs the
  AAP TLS handshake + service discovery, and decodes AA's H.264 onto the 800×480 encoder surface
  so the dash shows Android Auto over the existing 15456 stream. View-only for now.
- **Intercom buttons as input** — FreedConn-style intercoms send standard AVRCP media keys
  (`MEDIA_PLAY`, `NEXT`, `PREVIOUS`); the app can hold an active `MediaSession` and capture them
  (verified on a FreedConn Hero; also AVRCP absolute volume for the long-press rocker).
- Diagnostics: GATT service/characteristic inventory in the log, heartbeat chunk logging,
  caller numbers masked, contact names never logged.
- AGPL-3.0 license (see License below).

## 0.9.1 highlights

- Reference ThinkerRide handshake on 17818 (`01 01`, `01 17`, `01 12` identity, `01 0E`,
  `01 11`, `INSIDENAVI 2/1`) sent ~120 ms after the dash's first packet, with per-packet
  delivery accounting and a 3 s fallback
- Encoder capped at 30 fps (`KEY_MAX_FPS_TO_ENCODER`) so the dash decoder is not overrun
- BLE writes serialised through a 250 ms paced queue; `ffe3` notifications subscribed;
  `MUSIC` button frames routed to the media handler from every transport
- Video drain loop survives a failed socket write; teardown joins encoder threads before
  releasing codec/surfaces; stale GATT callbacks ignored
- Privacy: caller numbers are logged masked, contact names never written to logs;
  debug builds never compile remote-ingest credentials

The repository contains a reusable library module (`:core`) and a demo app (`:app`).

> **Disclaimer:** This is an independent, community reverse-engineering project.
> It is **not affiliated with, endorsed by, or supported by Kove or ThinkerRide**.
> Protocol behaviour can change with dashboard firmware. Use at your own risk.

---

## Verified setup

| Item | Value |
|---|---|
| Bike | Kove 525X (5" non-touch TFT) |
| Firmware tested | `SV=2.0.4`, `TUC=…` activated (`tucs=1`), `productForm=8` |
| Phone | OnePlus Nord 6, Android 16/17 (OxygenOS) |
| Mirroring | 800×480 H.264 over local-only Wi-Fi, 30 fps |
| Projection trigger | **Long-press the `UP` button on the dash for ~2 s** |

The dashboard must already be activated (`tucs=1`). This project reads that state; it does not forge or bypass activation.

---

## Demo app quick start

```bash
git clone https://github.com/benzoxerxi/kove-tft.git
cd kove-tft
./gradlew :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

1. Install the APK and grant Bluetooth / Nearby devices / Location / Notifications (tap **SCAN** once).
2. At the bike: open the app — it auto-connects to the last Kove dash (or tap **SCAN** → `CQKY_…`).
3. Tap **QR** and scan the QR shown on the dashboard's Wi-Fi screen to fill SSID + password.
4. Tap **START MIRROR**, allow screen capture, then **long-press `UP` on the dash for ~2 seconds**.
5. Mirroring connects on TCP `17818` (control), `15456` (video), `15457` (heartbeat).

**Fullscreen FILL mode:** tap **FILL** before starting (phone must be landscape).
The phone screen is captured at its own aspect ratio and center-cropped with GLES to fill
`800×480`, so there are no letterbox bars on the TFT. In portrait the app logs a message
and falls back to the normal direct projection. FILL also hides the phone's system bars
while mirroring.

Tested mirror sizes: `800×480` (default), `1024×600`, `1280×640`, `800×640`.
If the bike's Wi-Fi network fails to join, check that Wi-Fi is enabled on the phone and that the dashboard is on its Wi-Fi/QR screen.

Optional build-time settings (for a self-hosted telemetry sink):

```bash
KOVE_INGEST_URL="https://example.com/api/kove/ingest" \
KOVE_INGEST_KEY="your-key" \
./gradlew :app:assembleDebug
```

The remote sink is **disabled by default**; nothing is uploaded unless both variables are set.
It `POST`s JSON with `X-Kove-Key: <key>` (telemetry, mirror state, log tail).

Release signing (optional):

```bash
KOVE_KEYSTORE=/path/to/release.keystore \
KOVE_KEYSTORE_PASSWORD=… KOVE_KEY_ALIAS=… KOVE_KEY_PASSWORD=… \
./gradlew :app:assembleRelease
```

---


### Interface

The app is **English-only**. The home screen is a full-screen "Night Watch Chart" map
(maps.benzos.uk in `minimal=1&lang=en&voice=0&couriers=0&notes=0&theme=dark&chart=binnacle`
mode) with machined graphite/ivory/amber overlays: a connection capsule, native English
destination search, a prominent "Send to TFT" action, and a MENU sheet for Mirror, Console,
Info and day/night theme. Couriers, notes, category chips and navigation voices are all
disabled. The map uses the custom binnacle dark/light styles and an amber route line.

## Use `:core` in your own app

The library module lives in [`core/`](core). It contains BLE, protocol parsing, local-only Wi-Fi,
TFT mirroring, QR parsing and log storage. It does not depend on Compose UI (only Compose runtime
for observable state properties).

### Add the module

Copy `core/` into your project (or add this repository as a Gradle composite/submodule) and:

```kotlin
// settings.gradle.kts
include(":core")

// app/build.gradle.kts
implementation(project(":core"))
```

> A JitPack / Maven publication can be added from the same module if you prefer a versioned artifact.

### Permissions

`core`'s manifest contributes the BLE, Wi-Fi and network permissions. Your app must also declare
the foreground-service permissions if it hosts mirroring itself:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

Request at runtime: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `NEARBY_WIFI_DEVICES`,
`ACCESS_FINE_LOCATION` (pre-Android 12 scans), and `POST_NOTIFICATIONS` on Android 13+.

`LogStore.shareLatest()` uses a `FileProvider` with authority `${applicationId}.files`.
If your app does not declare one, the file share falls back to sharing the log text.

### Minimal integration

```kotlin
import com.benzos.kovetft.core.KoveBle
import com.benzos.kovetft.core.KoveMirror
import com.benzos.kovetft.core.KoveQr

// 1. BLE telemetry
KoveBle.init(applicationContext)
KoveBle.onUpdate = { /* recompose / update UI */ }
if (KoveBle.hasScanPermissions(this)) {
    KoveBle.connectLast()        // or KoveBle.startScan(), then KoveBle.connect(device)
}

// Observe (Compose State, or read from callbacks):
val odoKm = KoveBle.odometerKm          // already in km
val speed = KoveBle.speed               // km/h
val range = KoveBle.enduranceKm
val connected = KoveBle.connected

// 2. Parse the dashboard Wi-Fi QR (camera UI is up to your app)
val (ssid, password) = KoveQr.parse(qrText) ?: return

// 3. Mirroring — host app owns the foreground service + MediaProjection consent
//    (Android 14+: service must be started with mediaProjection FGS type first)
KoveMirror.setSize(800, 480)
KoveMirror.onUpdate = { /* mirror state changed */ }
KoveMirror.start(applicationContext, mediaProjection, ssid, password)

// ... later
KoveMirror.stop()
KoveBle.disconnect()
```

The host app is responsible for obtaining `MediaProjectionManager` consent and for running the
capture in a foreground service (`connectedDevice|mediaProjection`) as required by Android 14+.
See `KoveTftService.kt` in the demo app for a complete implementation.

### What you get

| Object | Purpose |
|---|---|
| `KoveBle` | scan/connect, GATT notifications, JSON commands, polling, telemetry state |
| `KoveProtocol` | parses Kove JSON frames and decodes odometer/trip/firmware/TUC |
| `KoveWifi` | `WifiNetworkSpecifier` local-only link to `CQKY_…` (cellular default stays intact) |
| `KoveMirror` | TCP servers `17818/15456/15457`, OEM control handshake, H.264 encoder, optional `setFill(true)` GLES center-crop |
| `KoveQr` | SoftAP QR parser |
| `LogStore` | in-memory console + JSONL file logs |
| `KoveRemote` | optional HTTP telemetry/log sink (off unless configured) |

---

## Protocol notes

See [`docs/PROTOCOL.md`](docs/PROTOCOL.md) for the protocol details verified on a 525X
(BLE frames, telemetry items, 17818 control bootstrap, H.264 video handshake, projection trigger).

## Limitations

- Built for the Kove 525X TFT; other Kove models / firmware generations may differ.
- The TFT is not a touch screen — you interact with the mirrored phone UI on the phone itself.
- Mirroring requires the dashboard Wi-Fi AP and the `UP` long-press trigger.
- Focused on diagnostics and screen mirroring; it does not modify the odometer or bypass activation.
- The optional HTTP sink is a simple example endpoint and is not hardened for public internet exposure.

## License

**GNU Affero General Public License v3.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

The Android Auto Projection receiver (`core/src/main/java/io/motohub/...`) is ported from
[headunit-revived](https://github.com/andreknieriem/headunit-revived) via
[MOTO-HUB](https://github.com/vincenzobpt/MOTO-HUB) (AGPL-3.0). The Android Auto head-unit TLS
identity in `core/src/main/res/raw/` comes from headunit-revived (AGPL-3.0). If you redistribute
this app or run a modified version as a network service, publish the complete corresponding
source under the same license and keep the `NOTICE` attributions.
