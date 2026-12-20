# WLED Mapper (Android)

Measures the physical positions of the LEDs on a WLED strip with your phone's camera, converts them
into a 2D grid and uploads the resulting `ledmap.json` directly to the WLED controller.
Alternatively, you paint regions on a photo of your motif, and each one becomes a WLED segment of its own.

Kotlin · Jetpack Compose · Material 3 · CameraX · OkHttp · kotlinx.serialization · minSdk 26

## Screenshots

Regions on a tablet in landscape: each color becomes its own WLED segment, the dashed line shows the direction of
the effects.

![Region editor on a tablet: a tree with the regions Tree, Star and Trunk](docs/images/regions-tablet.png)

| 2D grid | Export | Regions on a phone |
|---|---|---|
| ![Suggested grid with the LEDs of the tree](docs/images/grid.png) | ![Upload to WLED](docs/images/export.png) | ![Region editor on a phone](docs/images/regions-phone.png) |

The motif in the screenshots is an illustration with example data.

## Requirements

- Android phone with a camera, Android 8.0 (API 26) or newer, on the same network as the WLED controller
- WLED 0.14 or newer, 0.15 recommended (see [Notes](#notes))
- For building: Android Studio, or the Android SDK 35 with JDK 17 or newer

The user interface is available in English and German and follows the system language (English for all other
languages). You can also choose the language yourself with the language button at the top of the Setup tab. The labels below are quoted from the English version.
The app talks to the controller over plain HTTP on the local network. Camera frames are analyzed on the
device. The only image stored is one photo per scan, used as background for the regions. It stays in the app's
private storage on the device.

## Download

Prebuilt APKs are available on the [releases page](https://github.com/relax81/WLED-Mapper-Android/releases).
To install one, open it on your phone and allow installation from unknown sources.

## Building

1. Open the folder in Android Studio (File → Open) and wait for the Gradle sync.
2. Connect your phone via USB or wireless debugging and press **Run**,
   or use the command line: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Unit tests for the mapping algorithm: `./gradlew testDebugUnitTest`.

Releases: pushing a tag `v<versionName>` runs the [release workflow](.github/workflows/release.yml), which builds a
signed APK and attaches it to a GitHub release. It needs the repository secrets `KEYSTORE_BASE64` (the PKCS12
keystore, Base64 encoded) and `KEYSTORE_PASSWORD`; the key alias is `wled-mapper`. Without the environment variable
`WLED_KEYSTORE_FILE`, `./gradlew assembleRelease` produces an unsigned APK.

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
4. **Regions** (instead of the 2D map): Divide the motif into areas such as trunk, tree and star, no matter how
   the strip is routed.
   - Create a project from the last scan. The photo taken at the end of the scan is the background;
     **Retake photo** on the Scan tab replaces it, e.g. with the room light on.
   - Assign LEDs with the brush, the lasso or by tapping. Two fingers zoom. If LEDs are very close together,
     a magnifier opens; **Strip** selects an LED together with its neighbors on the strip.
   - For each region, choose the direction in which effects run: bottom to top, left to right, from the center
     outwards, along a line you draw, or like the strip.
   - **Send to WLED** stores the regions as a preset with one segment per region.

   Projects are saved on the device. On tablets the editor also works in landscape.

## Notes

- Before calibration, scanning and the "Before upload" test, the app switches WLED to 1D
  and disables a loaded `ledmap.json`, because WLED would otherwise remap the indices. The upload sets up
  the 2D matrix and segment 0 again to match the grid. This behavior was checked against the WLED 0.15
  sources. On WLED 0.14 an existing `ledmap.json` cannot be disabled and has to be deleted before
  scanning.
- Regions use a 1D `ledmapN.json` (N = 1 to 8) that sorts the LEDs by region, and a preset that selects it. Existing
  ledmaps and presets on the controller are not overwritten. Regions need WLED in 1D mode, so they and the 2D map
  cannot be active at the same time.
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
| `data.regions` | Saved region projects and the scan photo |
| `domain.regions` | `RegionMapper`: order of the LEDs inside the regions, 1D ledmap and segments |
| `domain.mapping` | `LedMapConverter` (grid + BFS collision resolution), test gradient |
| `ui` / `ui.screens` / `ui.theme` | `MainViewModel`, `RegionsViewModel`, setup, scan, grid and region screens, theme |

## Support

The app is free. If it is useful to you, you can support its development on Ko-fi.

[![Support me on Ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/leif3d)

## License

[MIT](LICENSE)

This is an independent project and is not affiliated with the [WLED project](https://github.com/wled/WLED).
