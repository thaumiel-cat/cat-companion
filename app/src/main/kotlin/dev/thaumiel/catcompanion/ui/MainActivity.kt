package dev.thaumiel.catcompanion.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import dev.thaumiel.catcompanion.store

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var overLockScreen: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            store.rev.intValue
            val focusing = store.game.timer.focusing
            SideEffect { showOverLockScreen(focusing) }
            CatCompanionApp(store)
        }
    }

    override fun onStart() {
        super.onStart()
        // The session may have ended (by alarm) while the screen was off.
        showOverLockScreen(store.game.timer.focusing)
    }

    /**
     * Like a navigation app: during a focus session, waking the phone shows
     * the cat instead of the lock screen. Leaving the app from here still
     * asks for the PIN, then counts as switching apps (the grace countdown).
     */
    private fun showOverLockScreen(on: Boolean) {
        if (overLockScreen == on) return
        overLockScreen = on
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on)
        } else {
            @Suppress("DEPRECATION")
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }
}
