package dev.thaumiel.catcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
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
 */
class FocusMonitor(private val ctx: Context, private val store: GameStore) : DefaultLifecycleObserver {
    private var unlockReceiver: BroadcastReceiver? = null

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
                val leave = store.game.onUnlockedElsewhere(store.now())
                Log.i(TAG, "unlocked while away -> $leave")
                if (leave is Leave.Grace) store.afterChange()
            }
        }
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(r, filter)
        unlockReceiver = r
    }

    private fun unwatchUnlock() {
        unlockReceiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        unlockReceiver = null
    }

    companion object {
        private const val TAG = "CatFocus"
    }
}
