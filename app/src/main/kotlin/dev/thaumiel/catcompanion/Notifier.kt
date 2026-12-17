package dev.thaumiel.catcompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.thaumiel.catcompanion.core.game.Notice
import dev.thaumiel.catcompanion.core.persist.Settings
import dev.thaumiel.catcompanion.core.timer.Phase
import dev.thaumiel.catcompanion.ui.MainActivity

/** System notifications: they replace the desktop's bell and D-Bus/toast notifications. */
object Notifier {
    private const val LEAVE = "leave"
    private const val TIMER = "timer"
    private const val EVENTS = "events"
    private const val ID_LEAVE = 1
    private const val ID_TIMER = 2

    /** One overtime notice, replaced each minute rather than stacking. */
    private const val ID_OVERTIME = 3
    private var nextId = 100

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(LEAVE, "Leaving during focus", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Warns you when you switch apps during a focus session"
                },
                NotificationChannel(TIMER, "Running timer", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows the time left while the app is in the background"
                    setShowBadge(false)
                },
                NotificationChannel(EVENTS, "Session results", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Focus complete, break over, mastery camos"
                },
            ),
        )
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun allowed(ctx: Context) = nm(ctx).areNotificationsEnabled()

    /** "Your cat noticed you left!", counting down to [deadlineWallMs]. */
    fun showLeft(ctx: Context, deadlineWallMs: Long, graceSecs: Int) {
        if (!allowed(ctx)) return
        val n = Notification.Builder(ctx, LEAVE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Your cat noticed you left!")
            .setContentText("Come back within $graceSecs seconds or the session is abandoned.")
            .setCategory(Notification.CATEGORY_REMINDER)
            // Re-posted whenever the timer state syncs: only the first post may buzz.
            .setOnlyAlertOnce(true)
            .setWhen(deadlineWallMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setTimeoutAfter((deadlineWallMs - System.currentTimeMillis()).coerceAtLeast(1000))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        nm(ctx).notify(ID_LEAVE, n)
    }

    fun cancelLeft(ctx: Context) = nm(ctx).cancel(ID_LEAVE)

    /** The ongoing countdown while the app is in the background. */
    fun showCountdown(ctx: Context, phase: Phase, endWallMs: Long) {
        if (!allowed(ctx)) return
        val n = Notification.Builder(ctx, TIMER)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (phase == Phase.Focus) "Focusing" else phase.label)
            .setContentText(if (phase == Phase.Focus) "Your cat is keeping you company" else "Rest your eyes")
            .setWhen(endWallMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openApp(ctx))
            .build()
        nm(ctx).notify(ID_TIMER, n)
    }

    /** The ongoing notification in overtime: counts up from [sinceWallMs], when the session reached its length. */
    fun showOvertime(ctx: Context, sinceWallMs: Long) {
        if (!allowed(ctx)) return
        val n = Notification.Builder(ctx, TIMER)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Overtime")
            .setContentText("Still focusing: open the app and tap Finish")
            .setWhen(sinceWallMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openApp(ctx))
            .build()
        nm(ctx).notify(ID_TIMER, n)
    }

    fun cancelCountdown(ctx: Context) = nm(ctx).cancel(ID_TIMER)

    fun post(ctx: Context, notice: Notice, settings: Settings) {
        if (settings.bell && notice.kind != Notice.Kind.Mastery) vibrate(ctx)
        // The session is over: its overtime nagging is stale.
        if (notice.kind == Notice.Kind.FocusDone || notice.kind == Notice.Kind.Abandoned) nm(ctx).cancel(ID_OVERTIME)
        if (!settings.notifications || !allowed(ctx)) return
        val n = Notification.Builder(ctx, EVENTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setStyle(Notification.BigTextStyle().bigText(notice.text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        nm(ctx).notify(if (notice.kind == Notice.Kind.Overtime) ID_OVERTIME else nextId++, n)
    }

    /**
     * The desktop's bell. Marked as an alarm: Android silently drops other
     * vibrations from background apps, and a session usually ends with the
     * screen off, woken by [Alarms]. Unmarked, the buzz was lost then.
     */
    private fun vibrate(ctx: Context) {
        val v = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(VibratorManager::class.java).defaultVibrator else @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 180, 120, 180), -1)
        if (Build.VERSION.SDK_INT >= 33) {
            v?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v?.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}
