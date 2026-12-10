package dev.thaumiel.catcompanion

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import dev.thaumiel.catcompanion.ui.MainActivity

/**
 * "Silence other apps" during focus: a Do Not Disturb rule (a "mode" on
 * Android 15+) that this app owns and switches on and off. Other apps'
 * notifications stop sounding and buzzing, so a buzz in your pocket is never
 * mistaken for the timer. Alarms and media still play, so our own bell (an
 * alarm vibration, see [Notifier]) still gets through, and so does anyone who
 * rings twice within 15 minutes.
 *
 * Needs Android 10 (setAutomaticZenRuleState) and "Do Not Disturb access",
 * which the user grants in system settings. Without either it does nothing.
 * The system shows the rule in its DND/Modes settings, where the user can
 * change what it lets through, and removes it if the app is uninstalled.
 */
object QuietMode {
    private const val TAG = "CatQuiet"
    private var lastApplied: Boolean? = null

    @get:ChecksSdkIntAtLeast(api = 29)
    val supported: Boolean get() = Build.VERSION.SDK_INT >= 29

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun hasAccess(ctx: Context): Boolean = supported && nm(ctx).isNotificationPolicyAccessGranted

    /** The system list where the user allows Do Not Disturb access. */
    fun requestAccess(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun conditionId(ctx: Context): Uri =
        Uri.Builder().scheme(Condition.SCHEME).authority(ctx.packageName).appendPath("focus").build()

    /** Turn the rule on or off. Cheap to call repeatedly: only changes reach the system. */
    fun set(ctx: Context, on: Boolean) {
        if (!supported || on == lastApplied) return
        if (!hasAccess(ctx)) {
            // Access may have been revoked; the system drops our rules then.
            lastApplied = null
            return
        }
        runCatching {
            val id = ruleId(ctx, create = on) ?: return@runCatching
            val state = if (on) Condition.STATE_TRUE else Condition.STATE_FALSE
            nm(ctx).setAutomaticZenRuleState(id, Condition(conditionId(ctx), if (on) "Focusing" else "Not focusing", state))
            lastApplied = on
            Log.i(TAG, "quiet ${if (on) "on" else "off"}")
        }.onFailure { Log.e(TAG, "could not ${if (on) "start" else "stop"} the quiet rule", it) }
    }

    /** Our rule's id, creating the rule if [create] and it doesn't exist yet. */
    @RequiresApi(29)
    private fun ruleId(ctx: Context, create: Boolean): String? {
        val nm = nm(ctx)
        val cond = conditionId(ctx)
        nm.automaticZenRules.entries.firstOrNull { it.value.conditionId == cond }?.let { return it.key }
        if (!create) return null
        return nm.addAutomaticZenRule(newRule(ctx, cond))
    }

    @RequiresApi(29)
    private fun newRule(ctx: Context, cond: Uri): AutomaticZenRule {
        val name = "Cat Companion focus"
        val config = ComponentName(ctx, MainActivity::class.java)
        val policy = ZenPolicy.Builder()
            .disallowAllSounds()
            .allowAlarms(true)
            .allowMedia(true)
            .allowRepeatCallers(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 35) {
            AutomaticZenRule.Builder(name, cond)
                .setType(AutomaticZenRule.TYPE_OTHER)
                .setConfigurationActivity(config)
                .setTriggerDescription("While a focus session is running")
                .setZenPolicy(policy)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                .setManualInvocationAllowed(false)
                .build()
        } else {
            AutomaticZenRule(name, null, config, cond, policy, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
        }
    }
}
