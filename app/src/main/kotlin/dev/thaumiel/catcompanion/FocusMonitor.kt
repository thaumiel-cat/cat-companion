package dev.thaumiel.catcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.thaumiel.catcompanion.core.game.Leave

/**
 * Leave detection, like Focus Friend: watches the whole app going to the
 * background and back (ProcessLifecycleOwner).
 *
 * - Screen off when the app went away: the phone was locked. Allowed.
 * - Screen on: the user switched apps. A grace countdown starts, with a
 *   notification; back in time is fine, otherwise the session is abandoned.
 * - Unlocking the phone straight into another app (USER_PRESENT while we're
 *   in the background) starts the same countdown.
 *
 * USER_PRESENT can arrive a moment before our own activity comes back on
 * unlock (it is shown over the lock screen during focus, and a fingerprint or
 * face unlock wakes and unlocks at once). Acting on it straight away started
 * the countdown and buzzed the high-priority "you left" notification, which
 * onStart then cancelled: a vibration with nothing left to show for it. So the
 * broadcast is only acted on if we're still in the background a moment later,
 * the same settling time ProcessLifecycleOwner gives onStop.
 */
class FocusMonitor(private val ctx: Context, private val store: GameStore) : DefaultLifecycleObserver {
    private var unlockReceiver: BroadcastReceiver? = null
    private val handler = Handler(Looper.getMainLooper())
    private val unlockedElsewhere = Runnable {
        if (store.inForeground) return@Runnable
        val leave = store.game.onUnlockedElsewhere(store.now())
        Log.i(TAG, "unlocked while away -> $leave")
        if (leave is Leave.Grace) store.afterChange()
    }

    override fun onStart(owner: LifecycleOwner) {
        store.inForeground = true
        unwatchUnlock()
        store.game.tick(store.now())
        val saved = store.game.onForeground(store.now())
        if (saved) Log.i(TAG, "back in time")
        store.afterChange()
    }

    override fun onStop(owner: LifecycleOwner) {
        store.inForeground = false
        val now = store.now()
        store.game.tick(now)
        val screenOn = ctx.getSystemService(PowerManager::class.java).isInteractive
        val leave = store.game.onBackground(now, screenOn)
        Log.i(TAG, "background: screenOn=$screenOn -> $leave")
        if (store.game.timer.focusing && store.game.timer.running) watchUnlock()
        store.afterChange()
    }

    private fun watchUnlock() {
        if (unlockReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (store.inForeground) return
                handler.removeCallbacks(unlockedElsewhere)
                handler.postDelayed(unlockedElsewhere, UNLOCK_SETTLE_MS)
            }
        }
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(r, filter)
        unlockReceiver = r
    }

    private fun unwatchUnlock() {
        handler.removeCallbacks(unlockedElsewhere)
        unlockReceiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        unlockReceiver = null
    }

    companion object {
        private const val TAG = "CatFocus"

        /** How long after an unlock we must still be in the background for it to count as leaving. */
        private const val UNLOCK_SETTLE_MS = 1000L
    }
}
