# Quest Optimizer project rules

## Hardware detection and profile limits

Detect the headset using `android.os.Build.DEVICE`, normalized with `Locale.ROOT` to lowercase. Match the entire device identifier and return the corresponding shared `QuestModel`.

| Device identifier | Headset | `QuestModel` |
| --- | --- | --- |
| `hollywood` | Meta Quest 2 | `QUEST_2` |
| `eureka` | Meta Quest 3 | `QUEST_3` |
| `panther` | Meta Quest 3S | `QUEST_3S` |
| Any other value | Unrecognized | `UNKNOWN` |

The project uses conservative, initial profile limits. Width and height are independent integer render-texture dimensions in pixels per eye. These limits are application policy and must be validated on each supported headset before production use.

| Headset | Width / height (each) | Refresh rate (Hz) | CPU level | GPU level | Foveation level |
| --- | --- | --- | --- | --- | --- |
| Quest 2 | 1024–2560 | 72, 90, 120 | 0–5 | 0–5 | 0–4 |
| Quest 3 | 1024–3072 | 72, 90, 120 | 0–5 | 0–5 | 0–4 |
| Quest 3S | 1024–3072 | 72, 90, 120 | 0–5 | 0–5 | 0–4 |
| Unknown | Disable profile application | Disable | Disable | Disable | Disable |

- The UI must restrict entry to these ranges. The real engine must independently reject invalid profiles before issuing any ADB commands, including profiles loaded from storage.
- Use the refresh rate allowlist exactly. Confirm that the headset, firmware, and running app support the requested rate and performance levels. Reject unsupported values and surface errors to the UI.
- Treat these ceilings as bounds, not recommended defaults or guarantees of stable performance. Avoid assuming that maximum resolution, refresh rate, and CPU/GPU levels can run together. Use conservative per-game profiles and verify sustained performance and thermal behavior on-device.
- Preserve the actual device defaults for reset. Keep ADB operations limited to the local headset, and never log pairing codes or private keys.

## Project structure

All Kotlin/Java packages are under `app/src/main/java/com/questoptimizer/`.

| Package | Responsibilities |
| --- | --- |
| `com.questoptimizer.core.*` | ADB pairing, localhost ADB shell runner, foreground app watcher, hardware detection, engine implementations and background services |
| `com.questoptimizer.ui.*` | Jetpack Compose UI and activity |
| `com.questoptimizer.data.*` | Installed app scanner and Room/JSON profile storage |
| `com.questoptimizer.contract.*` | `OptimizerEngine`, `GameProfile`, `QuestModel` and other interfaces between components |

- Codex can develop across the entire project, including all packages, Gradle, the manifest, resources, and project documentation.
- Keep production ADB implementation details in the core package. UI and storage consume the shared contract. Use `FakeOptimizerEngine` through `OptimizerEngine` for development and previews.
- When changing contracts or stored profile formats, update the affected callers and preserve compatibility with existing profiles.
- Check the current Git status, preserve existing user changes, and stage only files within the requested task scope.

## Local build

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 34.0.0. The application targets API 34 and requires API 32 or newer. Open the root project in Android Studio or run `./gradlew :app:assembleDebug` (`.\gradlew.bat :app:assembleDebug` on Windows).

The real wireless ADB engine uses [LibADB Android](https://github.com/MuntashirAkon/libadb-android) and the Conscrypt TLS provider. The mock engine simulates operations without accessing the ADB daemon.
