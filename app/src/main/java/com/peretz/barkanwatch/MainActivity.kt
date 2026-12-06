package com.peretz.barkanwatch

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        takeRedirect(intent)
        val trakt = Trakt(applicationContext)
        val tmdb = Tmdb(applicationContext)
        EpisodeWorker.schedule(applicationContext)
        if (Build.VERSION.SDK_INT >= 33 && trakt.loggedIn) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                App(trakt, tmdb, onLoggedIn = {
                    if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRedirect(intent)
    }

    /** barkanwatch://auth?code=... : Trakt returning from the sign-in page */
    private fun takeRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "barkanwatch" && data.host == "auth") AuthRedirect.uri = data
    }
}
