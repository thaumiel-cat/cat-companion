# Cat Companion for Android: plan

A Kotlin + Jetpack Compose rewrite of the terminal game
[cat-companion-tui](https://github.com/thaumiel-cat/cat-companion-tui) (Rust,
ratatui). The rules, the content and the save file are the same; the screens
are adapted for touch.

## Architecture

Two Gradle modules:

| Module | Kind | What it holds | Rust counterpart |
| --- | --- | --- | --- |
| `core/` | plain Kotlin (JVM) library, no Android | timer, economy, save format, content loading, RNG | `src/timer.rs`, `src/economy/`, `src/persist.rs`, `src/content/`, `src/rng.rs` |
| `app/` | Android app | Compose UI, the game loop, leave detection, notifications, export/import | `src/app.rs`, `src/ui/`, `src/render/`, `src/notify.rs`, `src/theme/` |

`core` has no Android dependency, so its tests run on the plain JVM in seconds
and are a line-by-line port of the Rust unit tests.

```
core/src/main/kotlin/dev/thaumiel/catcompanion/core/
  Rng.kt                  src/rng.rs
  timer/Timer.kt          src/timer.rs        (times are elapsedRealtime nanos)
  persist/Save.kt         src/persist.rs      (data model + sanitize)
  persist/SaveJson.kt     serde's job: read/write save.json, keep unknown fields
  economy/Economy.kt      src/economy/mod.rs
  economy/Progression.kt  src/economy/progression.rs
  economy/Prestige.kt     src/economy/prestige.rs
  economy/Achievements.kt src/economy/achievements.rs
  economy/Camos.kt        src/economy/camos.rs
  content/*.kt            src/content/*.rs    (TOML -> Registry)

app/src/main/java/dev/thaumiel/catcompanion/
  MainActivity.kt         entry point, bottom navigation
  GameViewModel.kt        src/app.rs: owns Registry, Save, Timer, chain; ticks
  FocusMonitor.kt         leave detection (ProcessLifecycleOwner + PowerManager)
  Notifications.kt        src/notify.rs + the grace-period notification
  TimerStore.kt           timer state that survives process death
  SaveStore.kt            save.json in app storage, atomic write, export/import
  ui/                     one file per screen, plus the ASCII grid renderer
```

### Content

`assets/` at the repo root is a copy of the desktop repo's `assets/`, and a
Gradle task copies it into the APK's assets. Nothing is hard-coded in Kotlin.
`assets/.upstream-commit` records which desktop commit it came from;
`scripts/sync-assets.sh` refreshes it.

### Time

The timer is the Rust state machine, fed `SystemClock.elapsedRealtimeNanos()`
instead of `Instant`. That clock keeps counting in deep sleep. Because the
timer only compares timestamps, nothing is lost when the app is dozing or
killed: the timer's state (with the `elapsedRealtime` and wall-clock time it
was saved at) is written to `timer.json` on every change and when the app goes
to the background, and restored on start. After a reboot `elapsedRealtime`
restarts from zero, so the wall clock is used to work out how much time passed.

A foreground service is not used: the timer doesn't need to run code while the
app is away, only to know how long it was gone. While the app is in the
background a notification shows a live countdown (the system draws it), and an
`AlarmManager` alarm posts "focus complete / break over" when the phase ends:
exact if the user allows exact alarms (Settings links to the permission),
otherwise as close as Doze allows. The session itself is paid out when the app
next opens, timed at the moment it ended, as the Rust timer does.

### Leave detection

`ProcessLifecycleOwner` reports when the whole app goes to the background.
During a running focus session:

- `PowerManager.isInteractive == false`: the screen turned off (the phone was
  locked). Allowed; the timer keeps running.
- Otherwise the user switched apps. A grace period starts (default 10 s,
  Settings), with a notification "Your cat noticed you left!" that opens the
  app. Coming back within it: the cat reacts, nothing else. Not coming back:
  the session is abandoned under the normal abandon rules (half XP, no coins,
  chain ends). If the app process dies during the grace period, the deadline
  is in `timer.json`, and the abandon is applied on the next start.

No usage-stats, accessibility or app-blocking permissions are used.

### Save

`save.json` in the app's files directory, same schema as `src/persist.rs`
(format version 3), written atomically (`save.json.tmp`, fsync, rename).
`SaveJson` writes exactly what serde_json writes (field order, 2-space pretty
printing, number and time formats), so a desktop save round-trips byte for
byte. Unknown fields are kept at every level where the Rust version keeps
them. Android-only settings live in `settings` as new fields, which the desktop
version keeps as unknown fields.

Export/import uses the system file picker (`CreateDocument` /
`OpenDocument`). Auto Backup includes `save.json` only.

## Milestones

1. Plan (this file).
2. Core logic, tests first: port the Rust unit tests for timer, economy,
   progression, prestige, achievements, camos, save; then the logic.
3. Content: load every TOML file; tests that every file parses and the
   registry matches the Rust checks.
4. Save compatibility: a fixture written by the Rust code loads and writes
   back byte for byte, unknown fields included.
5. Home screen and timer, leave detection, notifications.
6. Collection, Shop, Achievements, Settings, Prestige.
7. Release pipeline: signing from GitHub secrets, a `v*` tag builds a signed
   APK and attaches it to the release; export/import; Auto Backup.
8. Polish: animations, particles, cat reactions.

## Decisions

- **Separate repository.** The prompt asked for an `android/` folder in the
  desktop repo. The owner chose a new private repo,
  `thaumiel-cat/cat-companion-android`, instead (the desktop repo became
  `cat-companion-tui`). So the Gradle project is at the repo root, and
  `assets/` is a synced copy rather than the same folder: a git submodule of a
  private repo would need an extra CI token. `assets/.upstream-commit` and
  `scripts/sync-assets.sh` keep the copy honest.
- **Work happens on the `android` branch**; nothing is pushed to `main`.
- **Package name `dev.thaumiel.catcompanion`**, to be confirmed before the
  first release build.
- **Quitting** is not a thing on Android. Swiping the app away or the system
  killing it does not abandon the session (on the desktop, quitting
  mid-focus abandons). Leaving for another app does, after the grace period.
- **Locking the phone during a break or while paused** changes nothing.
  Leave detection only applies to a *running focus* session. Leaving while
  paused is fine, since pausing already ends the chain.
- **Leaving during the grace period and coming back** does not count as a
  pause, so the uninterrupted chain continues.
- **Custom content folder**: not supported on Android in the first version
  (no user-visible folder like `~/.config`). The registry loader takes a list
  of files, so it can be added later.
- **Desktop notifications / terminal bell** → Android notifications (with
  sound per the channel). The `bell` setting maps to vibrating on the
  notification.
- **Themes**: the "terminal" theme (the terminal's own colours) becomes the
  system light/dark colours; "auto" follows the system dark mode, as
  `CAT_COMPANION_MODE` would.
- **Cat size** (`art_size`): on a phone the largest tier that fits the width
  is chosen, unless set in Settings, as on the desktop.
- **Fast mode** (`--fast`) is a hidden debug-build option for testing.
- **app_version** in the save is the Android `versionName`.
- **Accessibility**: the whole ASCII scene has a text description for screen
  readers; buttons are real buttons.
