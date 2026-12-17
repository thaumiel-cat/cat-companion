# Cat Companion for Android: plan

A Kotlin + Jetpack Compose rewrite of the desktop terminal game (Rust,
ratatui). The rules, the content and the save file are the same; the screens
are adapted for touch.

## Architecture

Two Gradle modules:

| Module | Kind | What it holds | Rust counterpart |
| --- | --- | --- | --- |
| `core/` | plain Kotlin (JVM) library, no Android | timer, economy, save format, content loading, RNG, game state, scene renderer | `src/timer.rs`, `src/economy/`, `src/persist.rs`, `src/content/`, `src/rng.rs`, `src/app.rs`, `src/render/` |
| `app/` | Android app | Compose UI, lifecycle, alarms, notifications, export/import | `src/main.rs`, `src/ui/`, `src/notify.rs`, `src/theme/` |

`core` has no Android dependency, so its tests run on the plain JVM in seconds
and are a line-by-line port of the Rust unit tests. The game rules, including
leave detection and the scene renderer, are in `core`; `app` only connects them to
Android. [README.md](README.md) maps every file to its Rust module.

### Content

`assets/` at the repo root is a copy of the desktop repo's `assets/`, and a
Gradle task copies it into the APK's assets. Nothing is hard-coded in Kotlin.
`assets/.upstream-commit` records which desktop commit it came from;
`scripts/sync-assets.sh` refreshes it.

Since 2026-12-08 `bases/`, `cats/` and `accessories/` diverge from the
desktop, and `cat_parts/` is Android-only: the owner wanted coloured breeds,
more detail and more idle animation (tail swish, yawning, grooming). A
first attempt drew cats as a posable 3D rig in pixels; the owner found it
looked strange and chose high-resolution ASCII instead, in a stylised,
furry-art 3/4 view. Cats are now hand-drawn region masks (body, heads,
ears, tails, paws) stacked per pose and turned into characters, drawn as a
second text layer at half the font size over the room (2x2 fine cells per
room cell). Breeds pick ears and a tail; only breeds with big tails get the
plume. The sync script keeps those folders and prints upstream changes to
merge by hand.

Since 2026-12-09 the cats are drawn in a flat "sticker" style: one dense
character per cell in each region's flat colour, a solid outline in the
theme's text colour, and fewer, bolder coat marks. With colour off each region
and the marks get their own character instead. The app lifts fixed colours
that would be too dark (or too light) to read on the theme's background,
except coat marks, which keep their ink. On light themes (since 2026-12-17)
it instead saturates every fixed colour and darkens it, hue kept, to a solid
contrast with the background (marks only get the saturation), so pale coats
don't wash out; dim cells are less see-through there.

`outdoors/` (Android-only, same date) gives every scene a strip for the focus
run: scrolling sky layers, a ground and a goal. A missing strip is reported as
a content error, and the run falls back to a plain meadow.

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
exact, through `USE_EXACT_ALARM` (granted at install on Android 13+; on 12
`SCHEDULE_EXACT_ALARM`, which Settings links to if it was revoked). The alarm also pays the session out, timed
at the moment it ended, as the Rust timer does after a suspend.

A focus session that reaches its length doesn't end by itself: it runs on in
overtime, counting up, and buzzes (alarm, one notification replaced in place)
every minute until Finish. Overtime earns full coins and XP. It stops itself
at twice the planned length, credited at that moment. Abandoning or leaving
during overtime finishes the session instead, since its length was earned.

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

During a focus session the activity is `setShowWhenLocked(true)`, like a
navigation app: waking the phone shows the cat and the timer instead of the
lock screen. Going anywhere else from there still needs the PIN, and then
counts as switching apps. Back is swallowed during focus, so the only way out
from inside the app is Abandon (or Finish, in overtime).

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
  desktop repo. The owner chose a new repo instead, first named
  `cat-companion-android` and renamed to `thaumiel-cat/cat-companion` on
  2026-12-08 to make it the main one.
  So the Gradle project is at the repo root, and `assets/` is a synced copy
  rather than the same folder: a git submodule of a private repo would need an
  extra CI token. `assets/.upstream-commit` and `scripts/sync-assets.sh` keep
  the copy honest.
- **Work happens on the `android` branch**; nothing is pushed to `main`.
- **Package name `dev.thaumiel.catcompanion`**, confirmed by the owner on
  2026-12-08. It can never change once released; debug builds use
  `dev.thaumiel.catcompanion.debug`.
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
- **The next phase starts when the previous one really ended**, not when the
  app noticed. A break that ended an hour ago while the phone slept is over;
  the timer catches up through every event in between (at most 16 per tick).
- **The alarm pays out.** When a focus session ends while the app is closed,
  the alarm receiver applies the result and posts the notification. Coins and
  XP are there before the app opens, and the result popup waits for it.
- **Unseen result popups are saved** in `timer.json`, so a "Focus complete"
  popup isn't lost if Android kills the app before you see it.
- **A second wake-up runs inside the app process** at the grace deadline and
  phase end, besides the alarm. Without exact-alarm permission Android delayed
  the alarm by about 8 s on the emulator, so the abandon came late. When the
  process is gone, the alarm is still the backup, and the deadline is applied
  at its real time either way.
- **Exact alarms come from `USE_EXACT_ALARM`.** Android 14+ denies
  `SCHEDULE_EXACT_ALARM` by default, and the inexact fallback was held by Doze
  until the screen came on: the session-end buzz only came then. The app isn't
  on Play, so the timer-app permission is fine. Settings still offers "Allow
  exact alarms" if `canScheduleExactAlarms()` is ever false (Android 12 with
  the permission revoked).
- **Unlocking straight into another app counts as leaving.** If the phone was
  locked during focus (allowed) and is then unlocked while another app is in
  front (`ACTION_USER_PRESENT`), the grace period starts then.
- **Coming back within 2 s gets no reaction**, so a notification shade pull or
  a mis-tap doesn't make the cat comment every time.
- **Grace period choices**: 3, 5, 10, 15, 20, 30, 45, 60, 90 or 120 s, default
  10, stored as an Android-only setting.
- **The `bell` setting is labelled "Vibrate when done"** on Android.
- **Touch controls replace keys.** Tapping the clock while idle opens a
  custom-length dialog (the TUI's number input), and tapping the cat pets it. In the shop, the first tap selects (previews) and the second
  activates, like moving the cursor and pressing Enter.
- **Prestige** is reached from the ★ in the header, not a bottom tab, because five
  tabs is the most that fit.
- **Import is refused during a session** and the old save is kept as
  `save.json.before-import`.
- **Cats level faster than on the desktop.** A cat reaches level 50 in about
  4 focus hours instead of about 25 (`xpToNext` is `35 + level`). The cat's
  unlocks are spread by focus time instead of sitting in levels 3–10: tail
  flicks at 8 (end of the first 25-minute session), neck slot 16, face 25,
  back 34, variant 42, each at most an hour of focus after the last. The save
  format is unchanged; a desktop save just levels on the desktop curve there.
  Player levels are not affected.
- **The cat runs during focus, sleeps on breaks, and plays only when idle.**
  The owner turns the screen off while focusing; seeing the cat running when
  they pick the phone up is the reminder to put it down. The run, the goal
  and the message line are worked out from the timer alone, so nothing new is
  saved: the scene freezes while paused, and the cat reaches its goal in the
  last 4 s. Messages change every 90 s, alternating nudges written for the app
  with quotes from real people, each credited with its source.
- **No toy romps, no Play button, no camera.** The desktop's romps (and a
  side-on walk-over-and-swat version with the room zooming out) looked tacky
  on a phone, so toys are decoration: a cat with a playable toy out sometimes
  bats at it where it sits (the in-place play pose), and the shop previews a
  toy the same way. Tap the cat to pet it.
