package io.github.loopholetv

import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper

/**
 * Robolectric's application (robolectric.properties): Robolectric runs no ContentProviders, so App
 * Startup never initialises WorkManager; do it here before [LoopholeApp.onCreate] schedules updates.
 * Casting never reaches a real network here: no service discovery and no fixed beacon port.
 */
class TestLoopholeApp : LoopholeApp() {
    override fun onCreate() {
        // Below Android 13 a not-exported receiver needs the app's own permission, which Robolectric doesn't grant.
        org.robolectric.Shadows.shadowOf(this).grantPermissions("$packageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        container.castNsd = { NoNsd }
        container.castBeaconPort = 0
        WorkManagerTestInitHelper.initializeTestWorkManager(
            this,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        super.onCreate()
    }

    /** Tests set the language themselves; a background collector changing the process default would race them. */
    override fun followLanguage() = Unit

    private object NoNsd : io.github.loopholetv.cast.NsdPort {
        override fun register(serviceName: String, port: Int, txt: Map<String, String>) {}
        override fun unregister() {}
        override fun browse(onFound: (host: String, txt: Map<String, String>) -> Unit, onLost: (id: String) -> Unit) {}
        override fun stopBrowse() {}
    }
}
