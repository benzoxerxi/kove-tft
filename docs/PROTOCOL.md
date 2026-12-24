# Kove 525X TFT — protocol notes

Community notes for interoperability, verified against a Kove 525X with firmware
`SV=2.0.4` (`UC=…_DA=240527_FL=01_SV=2.0.4_TUC=…`, `CQKY…` dashboard).
These notes are not copied from vendor source; fields were observed on the wire.

> Firmware differs between models (e.g. 450 Rally vs 525X). Treat everything here as
> "worked on the tested unit", not a vendor specification.

## 1. BLE link

- Advertised name/SSID: `CQKY_<id>` (same string for BLE and SoftAP).
- Service: `0000e0ff-3c17-d293-8e48-14fe2e4da212`
  - `0000ffe1-0000-1000-8000-00805f9b34fb` — write (phone → dash)
  - `0000ffe2-0000-1000-8000-00805f9b34fb` — notify/read (dash → phone)
  - `0000ffe3-…` — also notified: subscribed in addition to `ffe2` and logged; any
    `MUSIC` / button JSON arriving here is routed to the media handler
- Request MTU 247 and high connection priority after connect.
- GATT allows one outstanding write at a time: writes are serialised through a queue with
  >=250 ms pacing (a second back-to-back `writeCharacteristic` returns false and the packet
  is lost).
- On the tested 525X, UTF-8 JSON written directly to `ffe1` is accepted (no extra framing).
  Older community notes describe a 104-byte `0xFE seq payload 0xFF` framed variant on some
  units — useful if your firmware ignores raw writes.

### Useful messages

Telemetry arrives as `msg_id: 10` items:

| item | fields | notes |
|---|---|---|
| 1 | `current`, `max`, `average` | speed km/h |
| 2 | `total`, `subtotal` | **0.1 km units** → divide by 10 |
| 3 | `tire_pressure`, `remaining_oil`, `endurance` | tyre, fuel bars/oil, range km |
| 6 | `version`, `sysversion`, `mcuversion`, `btversion` | firmware strings |

Examples:

```json
{"msg_id":10,"item":2,"total":97120,"subtotal":2166}
```

`total=97120` → 9,712.0 km; `subtotal=2166` → 216.6 km trip.

Commands seen/used:

```json
{"msg_id":13}                                            // request version
{"msg_id":25,"msg_type":24,"msg_source":2,"status":1}     // heartbeat, every ~5 s
{"msg_id":27,"func":"PAIR","act":"get_pairinfo"}
{"msg_id":27,"func":"TUC","act":"GET"}                    // TUC + activation state
{"msg_id":25,"msg_type":23,"msg_source":2,"status":1}     // mirror flag
{"msg_id":25,"msg_type":21,"msg_source":2,"status":1}     // DVR/record flag
```

TUC reply carries the dashboard activation state:

```json
{"msg_id":27,"func":"TUC","act":"SEND","tuc":"…","tucs":1}
```

`tucs=1` means activated. The OEM BLE handshake also uses `msg_id 24` (link info),
`msg_id 26` (product type) and `msg_id 54` (vehicle status) on some firmwares.

## 2. Local-only Wi-Fi

- The dash is a SoftAP with no internet. SSID is `CQKY_…`; the phone gets
  `192.168.10.x`, dash is `192.168.10.1`.
- The password is only on the dashboard's QR screen. On the tested 525X the QR is
  positional:

  ```
  http://g.thinkerride.com?CQKY_e964ad955&81316044&ap=1
  ```

  Field 1 = SSID, field 2 = password (8–63 alphanumerics), `ap=1`.
  `KoveQr.parse()` also accepts `ssid=…&pwd=…` style QR codes.
- Android: use `WifiNetworkSpecifier` + `ConnectivityManager.requestNetwork()` with a
  callback. The requested network has no `NET_CAPABILITY_INTERNET`, so the phone keeps
  cellular as its default route; bind the mirror sockets to the local network.
- Required permissions include `CHANGE_NETWORK_STATE` (without it, `requestNetwork` throws
  `SecurityException`), `ACCESS_NETWORK_STATE`, `NEARBY_WIFI_DEVICES`,
  `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`.
- Allow ~10–30 s for the system "Device connection" prompt; if Wi-Fi is off or the dash AP
  is not accepting, `onUnavailable` fires and the session should stop cleanly.
- If the phone is already manually connected to the bike AP, bind using the existing
  system Wi-Fi network instead of calling `requestNetwork`.

## 3. TCP channels (phone = server)

| Port | Purpose |
|---|---|
| 17818 | device control |
| 15456 | H.264 video |
| 15457 | projection heartbeat |
| 18888 | DVR (not used) |
| 19000 | OTA (not used) |

Bind the listening sockets to the phone's `192.168.10.x` address. The dash dials in.

### 17818 — control

Two frame formats share the socket:

- **Binary:** `type:u8 | sub:u8 | len:u32 BE | payload[len]`
- **JSON envelope:** `0xEE 0xFD | len:u32 BE | UTF-8 JSON | 0xFF`
- **Raw JSON** (`{...}`) is also accepted by the dash in our tests.

Bootstrap (reference ThinkerRide / MOTO-HUB sequence used by `KoveControl`):

1. On accept send only the opening query (JSON envelope):
   `{"msg_id":27,"func":"TUC","act":"GET"}`
2. ~120 ms after the dash's first control packet, send the binary handshake burst:
   - `01 01 00 00 00 00` — request firmware version
   - `01 17 00 00 00 04 00 00 00 02` — device type = phone (2)
   - `01 12 00 00 01 00` + 256-byte zero-padded UTF-8 identity — send link info
   - `01 0E 00 00 00 00` — request product type
   - `01 11 00 00 00 00` — request MAC
   - `{"msg_id":27,"func":"INSIDENAVI","query":2}` and `query:1`
3. Replies: firmware `01 02` (~1 kB ASCII, e.g. `UC=…_SV=2.0.4_TUC=…`), product `01 0F`
   + 4-byte int (tested: `8`), MAC `01 12` + ASCII MAC.
   The older 4-packet variant (`01 0C` link-info, no `01 12`) also got version/video
   replies on a 525X, but handshake/button reports did not arrive with it.
4. If no firmware reply arrives within 3 s, the client retries product/MAC/INSIDENAVI
   queries. Writes must run off the main thread (Android throws
   `NetworkOnMainThreadException` for socket I/O on main).

Steady state: binary heartbeat `02 01 00 00 00 00` (both directions, about 1 Hz; the
dash echoes it). Heartbeat on 15457 is `02 01 00 00 00 00` every ~450 ms.

### 15456 — H.264 video

First 69 bytes:

```
flag:u8 = 0x00
platform: 64 bytes, "android" + zero padding
width:  u16 BE
height: u16 BE
```

Then raw Annex-B H.264 NAL units (`00 00 00 01` start codes) at 30 fps. Resolution is
derived from the dash profile (tested: 800×480; other presets: 1024×600, 1280×640,
800×640). `KoveMirror` uses Baseline profile, CBR, 1-second I-frames and
`KEY_MAX_FPS_TO_ENCODER=30` (`KEY_FRAME_RATE` alone is only a hint: a Surface-fed encoder
otherwise runs at the virtual display's ~60 fps and can overrun the dash decoder), and
sends SPS/PPS before frames after each (re)connect. Text sent on 15456 is also decoded
and scanned for `MUSIC` button frames.

**Aspect-ratio fill:** `MediaProjection` letterboxes when the phone aspect differs from the
TFT. With `KoveMirror.setFill(true)` (phone landscape), the source VirtualDisplay is sized
to the phone's aspect ratio, sampled through an OGLES external texture and drawn with a
centered crop onto the 800×480 encoder surface (`KoveFill`). Portrait or GL init failure
falls back to the direct letterboxed projection.

### Projection trigger

**Long-press `UP` on the dashboard for ~2 seconds** after the phone is streaming/listening.
The dash then dials 15456 and 15457. This is a rider action on the dash itself, not a
network message. In the tested session the dash connected to 17818 first, completed the
bootstrap, and only dialed video after the long-press.

## 4. Observed values (tested 525X)

- `productForm = 8`
- `tuc = 700018a…`, `tucs = 1`
- `ODO = 9712.0 km`, `TRIP = 216.6 km`, `endurance ≈ 205–210 km`, `fuel bars = 4`
- Messages `MSG_ID 10 item 1/2/3/6`, `msg_id 27 TIRE`, `msg_id 27 ADAS` observed on the BLE
  feed; unknown fields are ignored by this client.

## 5. Safety / ethics

- This project only reads telemetry and streams the phone screen. It does not change the
  odometer, inject fake telemetry, or bypass dashboard activation.
- Do not operate the phone while riding; mount it and set up before moving.
- No vendor APK, decompiled source, logos or proprietary assets are included in this repo.
- Call metadata stays on-device unless remote upload is explicitly configured; caller
  numbers are logged masked and contact names are not written to logs.

## 6. Handlebar / cluster buttons (unverified)

A `MUSIC` control JSON of the form
`{"func":"MUSIC","act":"control","status":N}` (`0/1` play-pause, `2` previous, `3` next)
is the reference format for handlebar media keys. The client parses it on every transport
(17818 control JSON, 15457 heartbeat text, BLE `ffe2`/`ffe3`, 15456 text) and dispatches
Android media key events; while a call is ringing/active it first hands the status to the
call handler. **No button frame has been observed on a 525X yet** — the physical cluster is
ESC / ENT / UP / DOWN (not SET/BACK), so treat these mappings as a hypothesis to verify
against a live log, not as documented behaviour.
