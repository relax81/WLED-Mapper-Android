# WLED Mapper (Android)

Measures the physical positions of the LEDs on a WLED strip with your phone's camera, converts them
into a 2D grid and uploads the resulting `ledmap.json` directly to the WLED controller.

Kotlin · Jetpack Compose · Material 3 · CameraX · OkHttp · kotlinx.serialization · minSdk 26

## Requirements

- Android phone with a camera, Android 8.0 (API 26) or newer, on the same network as the WLED controller
- WLED 0.14 or newer, 0.15 recommended (see [Notes](#notes))
- For building: Android Studio, or the Android SDK 35 with JDK 17 or newer

The user interface is available in English and German and follows the system language (English for all other
languages). You can also choose the language yourself with the language button at the top of the Setup tab. The labels below are quoted from the English version.
The app talks to the controller over plain HTTP on the local network. Camera frames are analyzed on the
device and never stored.

## Download

Prebuilt APKs are available on the [releases page](https://github.com/relax81/WLED-Mapper-Android/releases).
To install one, open it on your phone and allow installation from unknown sources.

## Building

1. Open the folder in Android Studio (File → Open) and wait for the Gradle sync.
2. Connect your phone via USB or wireless debugging and press **Run**,
   or use the command line: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Unit tests for the mapping algorithm: `./gradlew testDebugUnitTest`.

## Using the app

1. **Setup → Connection**: Pick your WLED controller from the mDNS list or enter its IP
   address. The LED count is read from the controller.
   **Setup → Camera**: Mount the phone so it cannot move (tripod) and tap **Auto-calibrate**. Calibration
   measures the ambient light and three test LEDs and adjusts the (fixed) exposure time by itself. The red
   mask shows areas above the threshold; with all LEDs off, nothing should be red.
2. **Scan**: Start the scan. Each LED lights up white on its own, and its position is the median of several
   frames. If the Wi-Fi connection drops, the scan pauses, shows a banner and automatically resumes at the
   same index. With **Auto-skip** turned off, you can place undetected LEDs by tapping on the image.
3. **Grid & Export**: After the scan, a grid size is suggested based on the LED spacing and applied.
   **Test** runs a chase (rows/columns/gradient) on the real LEDs: before the upload using the
   app's own mapping, after the upload using the ledmap.json on the controller.
   **Export** uploads the map directly to WLED, or shares/saves the JSON file.

## Notes

- Before calibration, scanning and the "Before upload" test, the app switches WLED to 1D
  and disables a loaded `ledmap.json`, because WLED would otherwise remap the indices. The upload sets up
  the 2D matrix and segment 0 again to match the grid. This behavior was checked against the WLED 0.15
  sources. On WLED 0.14 an existing `ledmap.json` cannot be disabled and has to be deleted before
  scanning.
- Preview and image analysis share the `ViewPort` of the PreviewView through a `UseCaseGroup`. This keeps
  the overlay and touch coordinates aligned on narrow displays, too (FILL_CENTER crop).
- With automatic exposure, exposure and white balance are locked through Camera2 interop
  (`CONTROL_AE_LOCK`, `CONTROL_AWB_LOCK`) while scanning.

## Package structure

| Package | Contents |
|---|---|
| `data.wled` | `WledRepository` (HTTP API, upload), `WledDiscovery` (NSD), models |
| `data.settings` | Persistence of settings and scan progress |
| `camera` | `LedDetectorAnalyzer` (Y plane analysis), AE/AWB lock, coordinate transformation |
| `text` | `UiText`: translatable messages from the ViewModel and data layer |
| `domain.mapping` | `LedMapConverter` (grid + BFS collision resolution), test gradient |
| `ui` / `ui.screens` / `ui.theme` | `MainViewModel`, setup, scan and grid screens, theme |

## License

[MIT](LICENSE)

This is an independent project and is not affiliated with the [WLED project](https://github.com/wled/WLED).
