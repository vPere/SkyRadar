# Sky Radar — live air traffic on a military-style PPI scope

Two apps from one codebase:

- **Watch** (`wear` flavor, `com.skyradar.wear`): standalone Wear OS app built for the OnePlus Watch 3
  (466×466). The round scope fills the screen; the crown zooms.
- **Phone** (`phone` flavor, `com.skyradar.phone`): the same scope on top (left in landscape), with
  zoom buttons, unit switches, a details card for the selected aircraft and a list of nearby contacts.

Both plot **real aircraft around you** on a green-phosphor plan-position indicator: rotating beam,
phosphor decay, range rings, bearing bezel, history trails, velocity leaders and data tags.

## Data

| What | Source | Notes |
| --- | --- | --- |
| Live positions | `https://api.adsb.lol/v2/point/{lat}/{lon}/{nm}` | primary, no key |
| Live positions | `https://opendata.adsb.fi/api/v2/lat/{lat}/lon/{lon}/dist/{nm}` | automatic fallback |
| Origin / destination | `https://api.adsbdb.com/v0/callsign/{callsign}` | looked up when you select a flight; only the callsign is sent |
| Airports on the scope | bundled `app/src/main/assets/airports.csv` | [OurAirports](https://ourairports.com/data/) (public domain): 3,245 large/medium airports with scheduled service |

The scope centre is your location (GPS fix on launch, then every ~60 s). The feed is polled every
5 s (10 s at the two largest ranges) only while the app is on screen; between polls each contact is
dead-reckoned from its ground speed and track.

Routes come from a crowdsourced database keyed **by callsign only**, so they can be wrong (callsigns
reused for other routes, stale entries). Each route is checked against the aircraft's actual
position: below 10,000 ft it must be within 80 NM of the origin or destination, on the ground
within 15 NM, it must be roughly on the way between them, and a cruising aircraft far from its
destination can't be heading away from it. Routes that fail are shown in amber as **UNVERIFIED**.

## Reading the scope

- A contact only appears when the beam sweeps over it, then fades until the next pass. After a
  range or unit change, or coming back to the app, the scope clears and repaints under the beam.
  (The phone's contact list is a plain table and isn't sweep-gated.)
- **Green square**: civil. **Dim dot**: on the ground.
- **Red diamond with a pulsing red beacon**: military airframe, shown as hostile. The feeds tag these
  in the aircraft database (`dbFlags` bit 0, in both adsb.lol and adsb.fi). The HUD adds a red
  `HOS nn` count next to `TGT`.
- **Amber, flashing ring**: emergency (squawk 7500/7600/7700 or an emergency status).
- Ground stations (airport tower / site-monitor beacons: surface/obstacle emitter category `C*`,
  squawk 7777, type `TWR`/`GND`, or callsigns like `TWR`, `…TOWER`, `7777X…`) are **hidden**: they're
  dropped from the feed before anything is drawn or listed. (`Aircraft.isGroundStation` decides; the
  magenta-triangle rendering is still in `RadarPainter` if you ever want them back.)
- **Cyan ring + code** (e.g. `BCN`): airport. Large airports have a bigger ring and win label space.
- Line from the blip: where it will be in 1 minute. Dots behind it: position every ~12 s.
- Tag: callsign, then altitude with ↑/↓ for climb/descent. Feet: hundreds, ATC style (`350` = FL350).
  Metres: rounded to 10 m (`10670`).

## Controls

| Input | Watch | Phone |
| --- | --- | --- |
| Range | rotate crown (clockwise = in), haptic tick per step | `+` (more range) / `−` (less) in the scope's bottom corners, or pinch |
| Next range | tap the `RNG` readout | tap the `RNG` readout |
| Select a contact | tap it: full-screen data page with route; tap or Back to close | tap it on the scope or in the list: details card above the list; `RELEASE` to clear |
| Settings | long-press: altitude FT/M, speed KT/KM/H, distance NM/KM, tags on/off, north marker | `SET` in the scope's top-right corner |

**North marker** (setting `NORTH`, off by default): the scope is always drawn north-up; this adds a
white `N` triangle on the bezel pointing to real north as measured by the device compass, so you can
turn the picture to match the world around you. It's corrected for magnetic declination, works
lying flat or (phone) held upright, and the compass only runs while the setting is on.

On the phone everything below the scope is contacts: the selected contact's details, then all
contacts in range, nearest first.

Ranges: 10 / 20 / 40 / 80 / 160 / 300 / 400 km, or 5 / 10 / 20 / 40 / 80 / 160 / 250 NM. Settings are saved.

## Build

```powershell
.\gradlew.bat :app:assembleWearDebug :app:assemblePhoneDebug
```

APKs: `app\build\outputs\apk\wear\debug\app-wear-debug.apk` and
`app\build\outputs\apk\phone\debug\app-phone-debug.apk`. Toolchain: AGP 9.0.1, Gradle 9.1.0,
Kotlin 2.3.20, compileSdk 36; minSdk 30 (watch) / 26 (phone). `gradle.properties` pins the Gradle
JDK to the JDK 17 in `~/.gradle/jdks`.

If Gradle fails with `Unable to establish loopback connection`, the JDK can't use AF_UNIX sockets in
that shell. Force TCP loopback, then build again:

```powershell
$env:JAVA_TOOL_OPTIONS="-Djdk.net.unixdomain.tmpdir=C:\no_such_dir"
```

## Install

Phone: enable USB debugging, plug it in, then
`adb install -r app\build\outputs\apk\phone\debug\app-phone-debug.apk`.

Watch (wireless debugging):

1. Watch: Settings → System → About → Versions, tap **Build number** 7×.
2. Settings → Developer options: enable **ADB debugging** and **Wireless debugging**.
3. Wireless debugging → **Pair new device**, then on the PC:
   ```powershell
   adb pair <watch-ip>:<pairing-port>
   adb connect <watch-ip>:<connection-port>
   adb install -r app\build\outputs\apk\wear\debug\app-wear-debug.apk
   ```

Open **Sky Radar** and allow location.
