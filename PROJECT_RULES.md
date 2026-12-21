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

## Folder ownership

All Kotlin/Java packages are under `app/src/main/java/com/questoptimizer/`.

| Package | Owner | Responsibilities |
| --- | --- | --- |
| `com.questoptimizer.core.*` | Codex | ADB pairing, localhost ADB shell runner, foreground app watcher, hardware detection, engine implementations and background services |
| `com.questoptimizer.ui.*` | Claude Code | Jetpack Compose UI and activity |
| `com.questoptimizer.data.*` | Claude Code | Installed app scanner and Room/JSON profile storage |
| `com.questoptimizer.contract.*` | Shared | `OptimizerEngine`, `GameProfile`, `QuestModel` and other cross-team interfaces |

- Edit only your assigned packages unless the project collaborators explicitly request an exception. Shared contract edits require mutual agreement before editing.
- Coordinate changes to Gradle, the manifest, resources, and other shared project files with both collaborators to prevent conflicts. Edit these files only when explicitly asked.
- UI and storage consume the shared contract. Production ADB implementation details stay in the core package. Use `FakeOptimizerEngine` through `OptimizerEngine` while the real engine is being developed.
- Check the current Git status and preserve the other collaborator's changes, including uncommitted work. Stage only files within the agreed task scope.

## Local build

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 34.0.0. The application targets API 34 and requires API 32 or newer. Open the root project in Android Studio or run `./gradlew :app:assembleDebug` (`.\gradlew.bat :app:assembleDebug` on Windows).

Wireless pairing and shell transport are scaffolded with [LibADB Android](https://github.com/MuntashirAkon/libadb-android) and the Conscrypt TLS provider. The mock engine simulates operations without accessing the ADB daemon.
