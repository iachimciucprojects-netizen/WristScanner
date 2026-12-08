# WristScanner

**A metal detector on your wrist.** WristScanner turns the magnetometer in a Wear OS watch into a detector for steel and magnets. Move the watch slowly along a wall, a table or a bag: the beeps get faster and higher as you get closer, the watch taps your wrist with every beep, and right on top of the target the beeps become one steady tone.

[**⬇ Download APK**](https://github.com/iachimciucprojects-netizen/WristScanner/releases/latest/download/WristScanner-0.1.0.apk) · [**Install**](#install) · [**Report an issue**](https://github.com/iachimciucprojects-netizen/WristScanner/issues/new)

<p align="center">
  <img src="assets/screens.png" width="900" alt="Quiet with the hint, a faint trace, and a strong signal right on the target, on a TicWatch Pro 5">
</p>

From the same family as [WristEyes](https://github.com/iachimciucprojects-netizen/WristEyes), [Air Move](https://github.com/iachimciucprojects-netizen/AirMove), [DropBuddy](https://github.com/iachimciucprojects-netizen/DropBuddy), [FocusBuddy](https://github.com/iachimciucprojects-netizen/FocusBuddy), [AgentBuddy](https://github.com/iachimciucprojects-netizen/AgentBuddy), [WristDoom](https://github.com/iachimciucprojects-netizen/WristDoom) and [WristTheremin](https://github.com/iachimciucprojects-netizen/WristTheremin). Works fully offline, no account, no phone app. Plain Kotlin, no libraries, under 40 KB.

## How to use

| On the watch | What happens |
| --- | --- |
| Move the watch slowly over a surface | Faster, higher beeps and wrist taps near steel and magnets |
| Tap the screen | Zero on the current spot |
| Turn the crown | Sensitivity: **Тонко** (fine), **Обычно** (normal), **Грубо** (coarse) |

- The ring lights up with the signal, from sage through amber to red; a dim mark keeps the last peak.
- The big number is how far the field moved away from the background, in microtesla. **поле** under it is the whole field.
- **Тонко** finds a screw behind drywall or a steel stud, **Обычно** nails, tools and a fridge door, **Грубо** magnets.
- Zero away from metal, then scan. If it starts beeping in an empty spot, tap to zero again.

**What it can and can't find.** A magnetometer feels iron, steel and magnets. It barely sees copper, aluminium, gold or silver, so it won't find the copper wiring in a wall or a ring in the sand. It is a fun tool and a helper, not a replacement for a real wall scanner before you drill.

## How it works

- `MainActivity.kt` reads the uncalibrated magnetometer. The chip keeps learning its own offset, and near a magnet it would learn the magnet away, so the app takes that offset once and freezes it until you zero again.
- The detector watches the *strength* of the field, which doesn't change when you turn your wrist, and compares it with the background it zeroed on. The background slowly follows drift while nothing is found.
- The signal is scaled logarithmically, so the first microtesla already move the ring and the top still has room.
- `Beeper.kt` streams the beeps to an `AudioTrack` from its own thread and taps the wrist on every beep.
- `ScannerView.kt` draws the round face.

## Install

**Easiest:** [download WristScanner-0.1.0.apk](https://github.com/iachimciucprojects-netizen/WristScanner/releases/latest/download/WristScanner-0.1.0.apk), turn on Wi-Fi debugging on the watch (Settings → Developer options) and run:

```sh
adb install -r WristScanner-0.1.0.apk
```

No computer? Install it from your phone with an app such as Wear Installer or Bugjaeger.

## Build

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the local debug key, like the other apps in the family.

## License

MIT, see [LICENSE](LICENSE).
