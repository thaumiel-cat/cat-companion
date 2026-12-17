package dev.thaumiel.catcompanion

import android.content.Context
import android.content.res.AssetManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import dev.thaumiel.catcompanion.core.content.Registry
import dev.thaumiel.catcompanion.core.content.SourceFile
import dev.thaumiel.catcompanion.core.game.Game
import dev.thaumiel.catcompanion.core.persist.Save
import dev.thaumiel.catcompanion.core.persist.SaveFile
import dev.thaumiel.catcompanion.core.persist.SaveJson
import dev.thaumiel.catcompanion.core.timer.Phase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Owns the game for this process (what main.rs and App::persist do on the
 * desktop): loads content and the save, keeps save.json and timer.json up to
 * date, and keeps alarms and notifications in step with the timer.
 */
class GameStore(private val ctx: Context) {
    val reg: Registry
    var game: Game
        private set
    var loadNote: String? = null
        private set
    private var writable = true
    private val saveFile = File(ctx.filesDir, "save.json")
    private val stateFile = File(ctx.filesDir, "timer.json")
    val upstreamCommit: String

    /** Bumped when anything changes, so Compose redraws. */
    val rev = mutableIntStateOf(0)

    /** Bumped every animation tick, for the scene and the clock. */
    val frame = mutableLongStateOf(0)

    var inForeground = false
    var fast = false
        private set
    private var lastSync: List<Any?> = emptyList()

    /** While the process lives, a plain timer catches deadlines on time; alarms cover the rest. */
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val wake = Runnable { tick() }

    init {
        Save.APP_VERSION = BuildConfig.VERSION_NAME.removeSuffix("-debug")
        reg = loadRegistry(ctx.assets)
        upstreamCommit = runCatching { ctx.assets.open("content/upstream-commit.txt").bufferedReader().readText().trim() }.getOrDefault("?")
        val loaded = SaveFile.load(saveFile, reg)
        loadNote = loaded.note
        writable = loaded.writable
        game = Game(reg, loaded.save)
        restoreState()
        loadNote?.let { game.notify(it) }
    }

    fun now(): Long = SystemClock.elapsedRealtimeNanos()

    /** Advance the game to now and apply what changed. */
    fun tick() {
        game.tick(now())
        afterChange()
    }

    /** An animation frame: tick, and redraw the scene. */
    fun animate() {
        game.tick(now())
        frame.longValue++
        if (game.dirty || game.notices.isNotEmpty()) afterChange() else syncIfChanged()
    }

    /** Persist, post notices and re-arm alarms after any change. */
    fun afterChange() {
        if (game.dirty) persist()
        // Before the notices, so "focus complete" isn't silenced by our own rule.
        QuietMode.set(ctx, game.quietWanted)
        val notices = game.notices.toList()
        game.notices.clear()
        notices.forEach { Notifier.post(ctx, it, game.save.settings) }
        syncIfChanged()
        rev.intValue++
    }

    private fun syncIfChanged() {
        val n = now()
        val t = game.timer
        val key = listOf(t.phase, t.running, t.overtime, game.phaseEndsAt(n)?.div(1_000_000_000L), game.graceDeadline, inForeground, game.save.settings.notifications, game.quietWanted)
        if (key == lastSync) return
        lastSync = key
        // Before the "you left" warning, which the rule would otherwise silence.
        QuietMode.set(ctx, game.quietWanted)
        Alarms.set(ctx, Alarms.PHASE, game.phaseEndsAt(n))
        Alarms.set(ctx, Alarms.GRACE, game.graceDeadline)
        handler.removeCallbacks(wake)
        listOfNotNull(game.phaseEndsAt(n), game.graceDeadline).minOrNull()?.let { at ->
            handler.postDelayed(wake, ((at - n) / 1_000_000 + 100).coerceAtLeast(0))
        }
        val wallNow = System.currentTimeMillis()
        fun wallAt(nanos: Long) = wallNow + (nanos - n) / 1_000_000
        game.graceDeadline?.let { Notifier.showLeft(ctx, wallAt(it), game.save.settings.leaveGraceSecs) } ?: Notifier.cancelLeft(ctx)
        val end = game.phaseEndsAt(n)
        when {
            inForeground || end == null || t.phase == Phase.Idle -> Notifier.cancelCountdown(ctx)
            // Counting up from when the session reached its length.
            t.overtime -> Notifier.showOvertime(ctx, wallAt(n - (t.overtimeAt(n) / t.scale).toLong()))
            else -> Notifier.showCountdown(ctx, t.phase, wallAt(end))
        }
    }

    fun persist() {
        game.dirty = false
        if (writable) {
            runCatching { SaveFile.store(saveFile, game.save) }.onFailure {
                Log.e(TAG, "save failed", it)
                game.notify("Could not save: ${it.message}")
            }
        }
        val state = buildJsonObject {
            put("state", game.state())
            put("elapsed", now())
            put("wall_ms", System.currentTimeMillis())
            put("boot", bootCount())
            put("fast", fast)
        }
        runCatching {
            val tmp = File(stateFile.parentFile, "timer.json.tmp")
            tmp.writeText(state.toString())
            if (!tmp.renameTo(stateFile)) stateFile.writeText(state.toString())
        }.onFailure { Log.e(TAG, "timer state failed", it) }
    }

    private fun bootCount(): Int = Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun restoreState() {
        if (!stateFile.exists()) return
        runCatching {
            val o = Json.parseToJsonElement(stateFile.readText()) as JsonObject
            val savedElapsed = o["elapsed"]?.jsonPrimitive?.longOrNull ?: return
            val savedWall = o["wall_ms"]?.jsonPrimitive?.longOrNull ?: return
            val boot = o["boot"]?.jsonPrimitive?.intOrNull ?: -1
            val now = now()
            val rebooted = (boot != -1 && boot != bootCount()) || savedElapsed > now
            // After a reboot elapsedRealtime restarted: line the old instants up using the wall clock.
            val shift = if (rebooted) now - (System.currentTimeMillis() - savedWall).coerceAtLeast(0) * 1_000_000 - savedElapsed else 0L
            o["state"]?.jsonObject?.let { game.restore(it, shift) }
            fast = BuildConfig.DEBUG && o["fast"]?.jsonPrimitive?.booleanOrNull == true
            if (fast) game.setFast(true)
        }.onFailure { Log.e(TAG, "could not restore the timer", it) }
    }

    /** Debug builds only: everything runs 60x faster. */
    fun setFast(on: Boolean) {
        if (!BuildConfig.DEBUG) return
        fast = on
        game.setFast(on)
        game.dirty = true
        afterChange()
    }

    fun exportText(): String = SaveJson.encode(game.save)

    /** Replace the save with an imported one. Refused mid-session. */
    fun import(text: String): Result<String> = runCatching {
        if (game.timer.phase != Phase.Idle) error("Finish or abandon the current session first")
        val save = SaveJson.decode(text)
        save.sanitize(reg)
        val old = saveFile.takeIf { it.exists() }?.readBytes()
        if (old != null) File(ctx.filesDir, "save.json.before-import").writeBytes(old)
        game = Game(reg, save)
        writable = true
        game.dirty = true
        afterChange()
        "Imported: ${save.cats.size} cats, ${save.coins} coins, player level ${save.player.level}"
    }

    companion object {
        private const val TAG = "CatCompanion"

        /** The TOML content shipped in the APK under content/. */
        fun loadRegistry(assets: AssetManager): Registry {
            val files = mutableListOf<SourceFile>()
            val errors = mutableListOf<String>()
            fun walk(dir: String) {
                for (name in assets.list(dir).orEmpty().sorted()) {
                    val path = "$dir/$name"
                    if (name.endsWith(".toml")) {
                        val rel = path.removePrefix("content/")
                        runCatching { assets.open(path).bufferedReader().use { it.readText() } }
                            .onSuccess { files += SourceFile(rel, "builtin:$rel", it) }
                            .onFailure { errors += "builtin:$rel: ${it.message}" }
                    } else if (!name.contains('.')) walk(path)
                }
            }
            walk("content")
            return Registry.fromFiles(files.sortedBy { it.rel }, errors)
        }
    }
}
