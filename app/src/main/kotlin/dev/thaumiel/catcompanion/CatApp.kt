package dev.thaumiel.catcompanion

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner

/** Loads the game once per process and starts watching for leaving the app. */
class CatApp : Application() {
    lateinit var store: GameStore
        private set

    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        store = GameStore(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(FocusMonitor(this, store))
        store.tick()
    }
}

val android.content.Context.store: GameStore get() = (applicationContext as CatApp).store
