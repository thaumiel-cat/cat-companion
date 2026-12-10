# Cat Companion for Android

The Android version of the Cat Companion terminal focus timer, written in
Kotlin and Jetpack Compose. It has the same rules, the same content (the
`assets/` TOML files) and the same `save.json` format. Screens are drawn as an
ASCII grid in a monospace font, like the terminal.

Leaving the app during a focus session works like Focus Friend. Locking the
phone is fine. Switching to another app starts a grace period (10 s by default)
and shows a "Your cat noticed you left!" notification. If you come back in
time, the cat reacts. If you don't, the session is abandoned.

Turn on Settings → "Silence other apps" and other apps' notifications stop
sounding and vibrating while you focus, so a buzz is never mistaken for the
timer. It needs Do Not Disturb access, which the app asks for.

During a focus session the cat runs side-on through an outdoor strip that
matches the scene (a park pond for the apartment, a star for the space
station), with the scenery scrolling behind it. A progress track fills as it
goes, just above the time left, and it reaches the goal as the timer ends. A line above it alternates
"put your phone down" nudges with quotes, each credited to who said it. On
breaks the cat sleeps; with no session running it plays with its toy.

When it plays, the camera pulls back so the whole room is its playground. It
stalks the laser dot, wiggles and pounces in an arc, gallops after it when it
skips across the floor, and springs straight up when it lands on a wall.
A toy on the floor gets pounced on, pinned and batted away. A lure on a wand
gets batted at from the hind legs and leapt at as the wand sweeps around.

## Screenshots

| Home | Focus session | Session complete |
| --- | --- | --- |
| <img src="docs/screenshots/home.png" width="240" alt="Home screen: the cat sitting in the Cosy Apartment above a 25:00 timer"> | <img src="docs/screenshots/focus.png" width="240" alt="Focus session: the cat running to the park pond while the timer counts down"> | <img src="docs/screenshots/levelup.png" width="240" alt="Level-up dialog listing coins, XP and an achievement"> |

| Cats | Shop | Awards |
| --- | --- | --- |
| <img src="docs/screenshots/cats.png" width="240" alt="Cats tab: cat level, accessory slots and camo progress"> | <img src="docs/screenshots/shop.png" width="240" alt="Shop tab: cat preview and list of cats to buy"> | <img src="docs/screenshots/awards.png" width="240" alt="Awards tab: achievement list with progress bars"> |

## Building

The easiest way is Android Studio (2026.2 or newer): open the repo folder and
run the `app` configuration. The app targets and compiles against **Android 17
(API 37)**, and Studio installs that SDK platform if it is missing.

CI builds the same way Studio does. It runs Gradle on JetBrains Runtime 25,
the JDK bundled with Studio, and installs the API 37.1 platform and build-tools
36. It then fails the build unless the APK reports `targetSdkVersion 37`
(`scripts/check-apk.sh`). The setup is in `.github/actions/android-env`. Each
CI run uploads the debug APK as an artifact.

From a terminal, point `JAVA_HOME` at Studio's `jbr` folder (any JDK 17+
works), and set `sdk.dir` in `local.properties` or set `ANDROID_HOME`:

```sh
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # also runs the :core tests
./gradlew lint
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds install as `dev.thaumiel.catcompanion.debug`, so they sit next to
a release install. Tap the version in Settings → About 7 times to turn on fast
mode (60× time), the `--fast` equivalent. This only works in debug builds.

## Releases

Pushing a `v1.2.3` tag runs `.github/workflows/release.yml`. It builds a
release APK signed with the release key from the repo secrets, checks the
signature, and attaches `cat-companion-v1.2.3.apk` to the GitHub release. For
Obtainium, add the repo URL; the default APK filter works.

`versionName` comes from the tag and `versionCode` is
`major*10000 + minor*100 + patch`. If the signing variables are missing,
Gradle refuses to build a release. It never falls back to the debug key.

## Architecture, for a Rust reader

Kotlin quick map: `class` ≈ a struct with methods; `data class` ≈ a struct
with `#[derive(Clone, PartialEq, Debug)]`; `sealed interface` + subclasses ≈
an `enum` with data; `object` ≈ a module-level singleton; `T?` ≈ `Option<T>`
(`?.` and `?:` are `map` and `unwrap_or`); `val` is `let` and `var` is `let mut`.

There are two Gradle modules. Think of them as two crates in a workspace.

| Module | Like | Contents |
| --- | --- | --- |
| `core/` | a lib crate with no platform deps | All game rules, content loading, save format, timer, scene renderer. Plain JVM, so its tests run in seconds without a phone. |
| `app/` | the bin crate | The Android shell: lifecycle, notifications, alarms, Compose screens. |

### `core` ↔ Rust modules

All paths are under `core/src/main/kotlin/dev/thaumiel/catcompanion/core/`.

| Kotlin | Rust | Notes |
| --- | --- | --- |
| `Rng.kt` | `rng.rs` | Same xorshift, so seeded tests match. |
| `timer/Timer.kt` | `timer.rs` | Same state machine. `Instant` becomes `Long` nanoseconds from `SystemClock.elapsedRealtimeNanos()`, which keeps counting while the phone sleeps. |
| `persist/Save.kt` | `persist.rs` (the structs, defaults, `sanitize`) | |
| `persist/SaveJson.kt` | what serde does for `persist.rs` | Hand-written JSON read/write. It keeps unknown fields, fills in defaults for missing ones, and checks the format version. Output matches serde_json's pretty print. |
| `content/Model.kt`, `Registry.kt`, `Resolve.kt`, `Art.kt` | `content/*.rs` (cat, items, scene, camo, meta, art) | TOML → `Registry`, with the same validation errors. |
| `economy/*.kt` | `economy/*.rs` | One file per Rust file: XP and coins, progression, prestige, achievements, camos. |
| `render/Grid.kt` | ratatui's `Buffer` + `Style` | A grid of chars with a style per cell. |
| `render/Scene.kt` | `render/mod.rs` (`draw_view`) + `render/sprite.rs` | The room, cat, toys and features drawn into a `Grid`. |
| `render/CatSprite.kt`, `render/cat/` | none (Android-only) | Cats: parts stacked per pose (`Parts.kt`), coat patterns (`Fur.kt`), characters and colours (`Paint.kt`), cached per pose and size, drawn as the grid's fine layer. |
| `render/Run.kt` | none (Android-only) | The focus-session run: scrolling outdoors, goal, progress track and messages, all worked out from the timer so pausing freezes it. |
| `render/Romp.kt`, `Anim.kt`, `Particles.kt`, `Fx.kt` | `render/romp.rs`, `anim.rs`, `particles.rs`, `fx.rs` | Animation and camo effects. `Anim.kt` also has the Android-only reactions and speech bubble. `Romp.kt` is Android's own: toy play choreographed side on, with leaps on arcs, across the zoomed-out room. |
| `render/Theme.kt` | `theme/mod.rs` | Themes from `themes.toml`. "terminal" and "auto" map to the system light/dark colours. |
| `game/Game.kt` | `app.rs` | The `App` struct minus terminal I/O: screens, popups, shop and collection actions, settings, and leave detection (`onBackground`, `onForeground`, the grace deadline). `tick(now)` plays the role of the main loop's tick. |

The tests in `core/src/test` port the Rust unit tests. There are also tests for
the leave rules and for restoring after process death or a reboot.

### `app` ↔ Rust

All paths are under `app/src/main/kotlin/dev/thaumiel/catcompanion/`.

| Kotlin | Rust | What it does |
| --- | --- | --- |
| `CatApp.kt` | `main.rs` | Runs once per process. Creates the notification channels and the `GameStore`, and starts `FocusMonitor`. |
| `GameStore.kt` | the main loop in `app.rs` + `persist::save` | Owns the one `Game`. Loads content from the APK's assets and `save.json`. After each change it writes `save.json` and `timer.json`, posts notifications and sets alarms. `rev` and `frame` are counters the UI watches so it knows when to redraw. |
| `FocusMonitor.kt` | none | Leave detection. The app went to the background: if the screen is off it's a lock, otherwise it's an app switch. Also listens for an unlock that lands in another app. |
| `Notifier.kt` | `notify.rs` | Notifications: "noticed you left" with a countdown, the background timer countdown, and focus done / break over. The `bell` setting becomes vibration. |
| `QuietMode.kt` | none | "Silence other apps": a Do Not Disturb rule (a mode on Android 15+) switched on while focusing with the app open or the phone locked, and off on breaks, when paused and during the grace countdown. Alarms, media and repeat callers get through. Needs Do Not Disturb access and Android 10+. |
| `Alarms.kt` | none | `AlarmManager` wake-ups at the phase end and the grace deadline, so these happen while the app is closed. Also re-arms after a reboot or update. |
| `ui/App.kt` | `ui/mod.rs` | Header, bottom navigation, toasts, popups, and an animation ticker that runs only while visible. |
| `ui/AsciiGrid.kt` | the ratatui `Terminal` backend | Draws a `core` `Grid` as one monospace `Text`, picking the grid size from the available space, and the cat on top as a second `Text` at half the size. |
| `ui/HomeScreen.kt`, `CollectionScreen.kt`, `ShopScreen.kt`, `OtherScreens.kt` | `ui/home.rs`, `collection.rs`, `shop.rs`, `achievements.rs`, `settings.rs`, `prestige.rs` | One function per screen. Compose re-runs a function when the state it reads changes, so there is no explicit `draw()` call. |
| `ui/Popups.kt`, `Widgets.kt`, `Palette.kt` | `ui/widgets.rs`, `theme/mod.rs` | Popups, panels, buttons, and theme → Compose colours. `theme/detect.rs` is replaced by Android's dark-mode flag. |

### Time and process death

Android can kill the app at any time. The timer only stores timestamps, so
nothing has to keep running. The game state is written to `timer.json` on
every change, along with the `elapsedRealtime`, wall-clock time and boot count
at the moment of writing. On the next start it's loaded back. After a reboot,
`elapsedRealtime` starts again at zero, so the saved timestamps are shifted by
the wall-clock time that passed. Any events that fell due in the meantime
(focus done, break over, grace expired) are applied at the moment they really
happened, as when the Rust timer catches up after a suspend.

### Content and save

`assets/` is copied from the desktop repo (`scripts/sync-assets.sh`, with the
commit recorded in `assets/.upstream-commit`), except `bases/`, `cats/`,
`accessories/`, `cat_parts/` and `outdoors/`, which are Android-only: cats are hand-drawn
region masks turned into high-resolution ASCII (`core/.../render/cat/`), drawn
in finer text over the room. A base holds the body, heads and raised paws,
`cat_parts/` the ears and tails; a cat picks `ears`, `tail` and `size` and adds
colours and a fur `pattern`; an accessory adds `[fine]` art. Bases also hold
four `[[run]]` gallop frames, and tails a `[tail.run]` frame.
`cat_parts/moves.toml` holds the side-on poses for playing (walk, stalk,
crouch, leap, land, pin, rear, jump), shared by every base. It is generated by
`scripts/gen_moves.py` from a small skeleton (a torso that tilts, legs solved
to where the paws go, the running head), so edit the script, not the file.
`outdoors/<scene>.toml` holds each scene's run strip (sky layers, ground and
goal), and `outdoors/messages.toml` the nudges and credited quotes.
`./gradlew :core:test --tests '*CatPreviewTest*'` writes
`core/build/cat-preview.html` to look at them all.
The sync script keeps those folders and lists upstream changes in them to merge
by hand. Gradle packs `assets/` into the APK,
and nothing about cats, toys or themes is hard-coded. Settings → Export and
Import move `save.json` between the phone and the desktop. Android-only
settings are stored as extra fields, which the desktop version keeps as
unknown fields. Auto Backup includes `save.json` only.

See [PLAN.md](PLAN.md) for the milestones and the decisions about rules that
change on a phone.
