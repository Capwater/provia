package com.provia.browser

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.provia.browser.adblock.AdblockEngine
import com.provia.browser.data.Prefs
import com.provia.browser.data.ProviaDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ProviaApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var prefs: Prefs
        private set
    lateinit var db: ProviaDb
        private set
    lateinit var adblock: AdblockEngine
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = ProviaDb(this)
        adblock = AdblockEngine(this, prefs)

        AppCompatDelegate.setDefaultNightMode(
            if (prefs.darkMode) AppCompatDelegate.MODE_NIGHT_YES
            else AppCompatDelegate.MODE_NIGHT_NO
        )

        appScope.launch {
            adblock.loadFromCacheOrBuiltin()
        }
    }
}
