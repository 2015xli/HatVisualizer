# HatVisualizer

Background audio visualizer, track-title/clock display, and capacitive button
controller for the **Android Things 1.0 Starter Kit** (**NXP PICO i.MX7D** +
**Pimoroni Rainbow HAT**).

It captures the system output mix via Android's `Visualizer(0)` API and drives
the Rainbow HAT's 7 APA102 RGB LEDs and 4-character HT16K33 alphanumeric
display while running quietly behind whatever app is playing. It has been tested with
[AirPlay Server](https://github.com/jqssun/android-airplay-server)
(`io.github.jqssun.airplay`) as the audio source.

---

## Demo

![HatVisualizer cycling styles with scrolling track text on the Rainbow HAT](docs/demo.gif)

| Full Setup (AirPlay + Rainbow HAT) | Style 1: Spectrum (`STY1`) |
|---|---|
| ![Starter kit running AirPlay with scrolling display and small LEDs off](docs/setup.jpg) | ![7-band rainbow spectrum with scrolling track text](docs/style-spectrum.jpg) |

| Style 2: Volume Meter (`STY2`) | Style 3: Color Pulse (`STY3`) | Clock Mode (`CLOK`) |
|---|---|---|
| ![Volume meter bar with scrolling track text](docs/style-meter.jpg) | ![All 7 LEDs pulsing magenta with scrolling track text](docs/style-pulse.jpg) | ![Clock mode showing 2.19 after pressing Button C](docs/display-clock.jpg) |

---

## Features

- **Real-time 7-band FFT audio visualizer** on the Rainbow HAT's APA102 LED arc
  with automatic gain control and fast-rise / slow-fall smoothing.
- **3 visualization styles** (Button A), **4 brightness steps including off**
  (Button B), and **AUTO / clock-only display toggle** (Button C), persisted in
  `SharedPreferences`.
- **Scrolling track title** on the 4-character 14-segment HT16K33 display read
  from an active `MediaSession`, automatically falling
  back to a 12-hour clock (`HH.MM` with blinking decimal point) after 5 seconds
  of silence or when notification access is not yet enabled.
- **Headless foreground service (no launcher Activity)** so it never pauses the
  media app (see [Why There Is No Activity](#why-there-is-no-activity)).
- **Auto-start at boot** via `BootReceiver`.

---

## Hardware & Pin Mapping

Tested on **NXP PICO i.MX7D** running **Android Things 1.0 (Android 8.1,
API 27)** with the **Pimoroni Rainbow HAT**.

| Rainbow HAT Component | Bus / Pin | Configuration | Role |
|---|---|---|---|
| 7 × APA102 RGB LEDs | `SPI3.1` | `MODE2`, 1 MHz, 8 bits/word | Spectrum / meter / pulse visualizer |
| 4-char 14-segment display (HT16K33) | `I2C1` (`0x70`) | Osc `0x21`, on `0x81`, bright `0xE0 \| 2` | Scrolling track name, clock, notices |
| Capacitive Button A | `GPIO6_IO14` | `DIRECTION_IN`, `ACTIVE_LOW`, `EDGE_BOTH` | Cycle style (`STY1`–`STY3`) |
| Capacitive Button B | `GPIO6_IO15` | `DIRECTION_IN`, `ACTIVE_LOW`, `EDGE_BOTH` | Cycle brightness (`DIM1`–`DIM3`, `OFF`) |
| Capacitive Button C | `GPIO2_IO07` | `DIRECTION_IN`, `ACTIVE_LOW`, `EDGE_BOTH` | Toggle display (`AUTO` / `CLOK`) |
| Small Red LED (A) | `GPIO2_IO02` | `DIRECTION_OUT_INITIALLY_LOW` | Kept off |
| Small Green LED (B) | `GPIO2_IO00` | `DIRECTION_OUT_INITIALLY_LOW` | Kept off |
| Small Blue LED (C) | `GPIO2_IO05` | `DIRECTION_OUT_INITIALLY_LOW` | Kept off |

---

## Architecture & Source Layout

```mermaid
flowchart LR
    Boot["BOOT_COMPLETED"] --> BR["BootReceiver"]
    BR --> VS["VisualizerService"]
    ADB["adb am start-foreground-service"] --> VS
    App["Any media app"] --> Mix["System audio mix (session 0)"]
    Mix --> Viz["Android Visualizer FFT"]
    Viz --> VS
    VS -- "SPI3.1" --> LEDs["7x APA102 Rainbow LEDs"]
    VS -- "I2C1 0x70" --> Disp["HatDisplay (HT16K33)"]
    Btns["Buttons A / B / C (GPIO)"] --> VS
    App -- "MediaMetadata" --> MSM["MediaSessionManager"]
    MSM --> VS
    TL["TrackListener (grants access)"] -.-> MSM
```

| File | Purpose |
|---|---|
| `app/src/main/java/com/example/hatviz/VisualizerService.java` | Foreground service owning the `Visualizer(0)` FFT loop, APA102 SPI writes, GPIO buttons/LEDs, display timer, `MediaSession` lookup, and `SharedPreferences`. |
| `app/src/main/java/com/example/hatviz/HatDisplay.java` | Minimal I2C driver for the HT16K33 4-character 14-segment display with an ASCII `0x20`–`0x5A` font table (59 entries) and accent-stripping normalizer. |
| `app/src/main/java/com/example/hatviz/BootReceiver.java` | Receives `ACTION_BOOT_COMPLETED` (null-intent guarded) and starts `VisualizerService` as a foreground service. |
| `app/src/main/java/com/example/hatviz/TrackListener.java` | Empty `NotificationListenerService`; enabling it grants permission to call `MediaSessionManager.getActiveSessions(...)`. |
| `app/src/main/AndroidManifest.xml` | Declares permissions, `com.google.android.things` library, and the 3 exported components (`VisualizerService`, `BootReceiver`, `TrackListener`) with no Activity. |
| `app/build.gradle` | Module config: `compileSdk = 35`, `minSdk = 27`, `targetSdk = 27`, `compileOnly 'com.google.android.things:androidthings:1.0'`, `ExpiredTargetSdkVersion` lint disabled. |
| `build.gradle` / `settings.gradle` | AGP `8.13.2` and `foojay-resolver-convention` `0.10.0`. |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle `8.13` distribution URL. |
| `gradle/gradle-daemon-jvm.properties` | Pins Gradle daemon JVM to `toolchainVersion=21`. |

---

## Design Details

### Why There Is No Activity

An activity would cover the media app's screen. An earlier build with one made
AirPlay Server crash, because it tried to enter Picture-in-Picture, which
Android Things does not support. The app therefore runs only as a foreground
service, started by `BootReceiver` or `adb`.

### Audio FFT & LED Rendering

1. **Capture:** Attaches `new Visualizer(0)` (global output mix) at
   `Visualizer.getCaptureSizeRange()[1]` and `Visualizer.getMaxCaptureRate()`
   (FFT only, waveform disabled). The callback receives `rate` in milliHertz,
   converted via `rate / 1000`.
2. **Band binning:** Splits the FFT into 7 bands using 8 edges (in Hz):
   `{40, 100, 250, 600, 1500, 3500, 8000, 18000}`. For each band, takes the
   maximum bin magnitude `Math.hypot(fft[2 * k], fft[2 * k + 1])`.
3. **AGC & smoothing:**
   - Automatic gain: `peak = Math.max(20f, Math.max(max, peak * 0.99f))`
   - Fast rise, slow fall: `level[b] = Math.max(now[b] / peak, level[b] * 0.8f)`
   - Gamma curve: `v = level[b] * level[b]`
4. **Styles (Button A):**
   - `0` (`STY1`): **Spectrum** — 7 rainbow bands (red → violet).
   - `1` (`STY2`): **Volume meter** — bar graph driven by `average * LEDS * 1.3f`.
   - `2` (`STY3`): **Color pulse** — slowly cycling HSV hue
     (`(System.currentTimeMillis() / 50f) % 360`) pulsed by `average * average`.
5. **Brightness (Button B):** Multiplies `v` by `DIM[dim]` from
   `{0.15f, 0.4f, 1.0f, 0f}`. The APA102 global brightness field is set to
   `0xE0 | 1` (lowest hardware step).
6. **APA102 SPI frame:** 4 start bytes (`0x00`), 7 LED frames of
   `[0xE0 | 1, B, G, R]`, and 4 end bytes (`0xFF`).
7. **Silence detection:** `lastSound` updates whenever `max > 3`.

### 14-Segment Display & Controls

- A `Handler(Looper.getMainLooper())` tick runs every `300 ms`.
- **Button notice (1 s):** Shows `STY1`–`STY3`, `DIM1`–`DIM3`, `OFF`, `CLOK`,
  or `AUTO`.
- **Track scrolling:** Shown when `!clockOnly`, audio was heard within the last
  5 seconds (`now - lastSound < 5000`), and `TrackListener` has notification
  access. Formats as `"    " + HatDisplay.clean(artist + " - " + title)` (NFD
  accent stripping, upper-case ASCII `0x20`–`0x5A`, other chars mapped to
  spaces).
- **Clock fallback:** 12-hour `hhmm` (leading zero replaced with a space) with
  a blinking decimal point on digit index `1` (`HH.MM`).
- **Persistence:** `style`, `dim`, and `clock` are saved to
  `SharedPreferences("hat", MODE_PRIVATE)`.

### Boot & Permissions

- `android.permission.RECORD_AUDIO` — required for `Visualizer(0)`. On Android
  Things 1.0, dangerous permissions are auto-granted **after a reboot** or
  immediately when installed with `adb install -g`.
- `android.permission.MODIFY_AUDIO_SETTINGS` — audio effect configuration.
- `android.permission.FOREGROUND_SERVICE` — only needed from Android 9; unused on 8.1.
- `android.permission.RECEIVE_BOOT_COMPLETED` — starts service on boot.
- `com.google.android.things.permission.USE_PERIPHERAL_IO` — SPI, I2C, and GPIO.
- `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` — guards
  `TrackListener` so only the system can bind to it.
- All three components (`VisualizerService`, `BootReceiver`, `TrackListener`)
  are explicitly `android:exported="true"`:
  - `VisualizerService` needs it so `adb shell am start-foreground-service`
    (which runs as `uid 2000`) can start it without `Permission Denial`.
  - `TrackListener` specifies it explicitly for Android 12+ readiness.

### Key Constants (`VisualizerService.java`)

| Constant | Default | Description |
|---|---|---|
| `SPI_BUS` | `"SPI3.1"` | Rainbow HAT APA102 bus on PICO i.MX7D |
| `FLIP` | `false` | Set `true` to reverse bass/treble direction |
| `EDGES` | `{40, 100, 250, 600, 1500, 3500, 8000, 18000}` | 7 frequency band edges (Hz) |
| `COLORS` | R, O, Y, G, C, B, V | Per-band RGB tuples |
| `DIM` | `{0.15f, 0.4f, 1.0f, 0f}` | Brightness presets cycled by Button B |

---

## Build, Install & Run

### Prerequisites

- **Android Studio** (or Gradle 8.13+ installed locally — note that this repo
  does not include `gradlew`/`gradlew.bat` scripts).
- **JDK 21** (pinned by `gradle/gradle-daemon-jvm.properties`, resolved with the
  Foojay toolchain resolver; AGP 8.13 itself only needs JDK 17).
- **Android SDK Platform 35** (`local.properties` must point `sdk.dir` to your
  local SDK).
- **Board:** PICO i.MX7D running Android Things 1.0 (Android 8.1, API 27).
- **An audio source app on the board**, such as
  [AirPlay Server](https://github.com/jqssun/android-airplay-server).

---

## Device Setup

### Audio Output

These are observations from one PICO i.MX7D setup.

- **USB audio takes priority over the AUX (3.5 mm) jack.** With both connected,
  only the USB device plays.
- **USB-to-Toslink adapter** into an AV receiver works well. Earphones can stay
  in the AUX jack, and play when the USB adapter is removed.
- **AUX-to-RCA splitter** into the receiver also works, with slightly lower
  volume and quality than USB.
- **USB-to-HDMI adapter (DisplayLink):** no second display appears
  (`adb shell dumpsys display` lists only one), so HDMI video does not work.
  The adapter's audio is detected as a USB sound card
  (`USB3 TO HDMI` in `adb shell cat /proc/asound/cards`).

### AirPlay Server at Boot

AirPlay Server starts its own server at boot (its **Start server at boot**
setting, on by default), so HatVisualizer does not launch it. Open it once after
installing.

### Build

Open the project in Android Studio, sync Gradle, and build `:app:assembleDebug`
(if deploying directly from Android Studio, set the Run Configuration's
**Launch** option to **Nothing**, since there is no launcher Activity).

Output APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

### Verify Board OS Version

```cmd
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
```

Expected for Android Things 1.0: `8.1.0` and `27`.

### Install & Start (Windows `cmd` or Linux/macOS shell)

```cmd
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```

Enable `TrackListener` once so the display can read the playing track's name
(check any existing value first so you don't overwrite another listener; join
multiple entries with `:`):

```cmd
adb shell settings get secure enabled_notification_listeners
adb shell settings put secure enabled_notification_listeners com.example.hatviz/com.example.hatviz.TrackListener
```

Start the service once after installing. This is **required for auto-start**:
Android does not send the boot event to an app that has never been started.

```cmd
adb shell am start-foreground-service com.example.hatviz/.VisualizerService
```

Stop the service:

```cmd
adb shell am stopservice com.example.hatviz/.VisualizerService
```

### Restart & Shut Down the Board

```cmd
adb reboot
adb shell reboot -p
```

The first command restarts the board. The second shuts it down: wait about 10
seconds after the screen goes dark, then unplug power. Plug power back in to
start it again.

### Logs & Debugging

**Windows Command Prompt (`cmd`):**

```cmd
adb logcat -v time HatViz:I AndroidRuntime:E *:S
```

**Filter an existing dump on Windows (`cmd` / PowerShell):**

```cmd
adb logcat -d -b all -v time | findstr /i "HatViz FATAL audioserver AudioFlinger"
```

```powershell
adb logcat -d -b all -v time | Select-String -Pattern "HatViz|FATAL|audioserver|AudioFlinger"
```

**Linux / macOS:**

```bash
adb logcat -d -b all -v time | grep -iE "HatViz|FATAL|audioserver|AudioFlinger"
```

Healthy startup output looks like:

```text
I HatViz  : SPI buses: [SPI3.0, SPI3.1]
I HatViz  : Visualizer running
I HatViz  : loudest=42
```

---

## Troubleshooting

- **The media app crashes with a picture-in-picture error:**
  Do not launch another activity over it. Start the visualizer with
  `adb shell am start-foreground-service com.example.hatviz/.VisualizerService`.
- **`Start failed` in the log:**
  Check the exception below it. If `new Visualizer(0)` failed, `RECORD_AUDIO`
  may not be granted yet. Reinstall with `adb install -r -g app/build/outputs/apk/debug/app-debug.apk`,
  run `adb shell pm grant com.example.hatviz android.permission.RECORD_AUDIO`,
  or reboot the board.
- **`Permission Denial` when running `adb shell am start-foreground-service`:**
  Ensure `android:exported="true"` is present on `.VisualizerService` in
  `app/src/main/AndroidManifest.xml` (or run `adb root` first).
- **`loudest=0` continuously while music should be playing:**
  Confirm audio is actually playing through the system output mix (and that
  the media app did not crash). Run `adb shell dumpsys media.audio_flinger` during
  playback to inspect active tracks.
- **Display only shows the clock while music plays:**
  Verify `TrackListener` is enabled via
  `adb shell settings get secure enabled_notification_listeners` and that
  Button C hasn't toggled `CLOK` (press Button C to switch back to `AUTO`).
- **Gradle sync error: `Incompatible Gradle JVM version` (Java 25 vs Gradle 8.9):**
  This project is configured for **Gradle 8.13** + **AGP 8.13.2** with
  **JDK 21**. Make sure Android Studio's Gradle JDK is set to `21`.
- **IDE lint error on `targetSdk = 27` (`ExpiredTargetSdkVersion`):**
  Google Play's minimum `targetSdk` rule does not apply to sideloaded Android
  Things apps; it is already disabled in `app/build.gradle`.
