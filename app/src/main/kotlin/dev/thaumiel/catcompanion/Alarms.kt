package dev.thaumiel.catcompanion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Wakes the app when a phase ends or a leave countdown runs out, so the
 * reward or the abandon happens on time with the app in the background
 * (there is no foreground service). Exact when the user allows it.
 */
object Alarms {
    const val PHASE = 1
    const val GRACE = 2

    private fun intent(ctx: Context, which: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, which,
        Intent(ctx, AlarmReceiver::class.java).setAction("dev.thaumiel.catcompanion.ALARM_$which"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Ring at elapsed-realtime [atNanos], or cancel when null. */
    fun set(ctx: Context, which: Int, atNanos: Long?) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = intent(ctx, which)
        if (atNanos == null) {
            am.cancel(pi)
            return
        }
        // A little after the end, so the tick sees it finished.
        val at = atNanos / 1_000_000 + 250
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.store.tick()
    }
}

/** After a reboot or an update the alarms are gone: tick, which sets them again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            context.store.tick()
        }
    }
}
