package io.nanokernel.sample

import android.app.Application
import io.nanokernel.sample.ui.ComposeConsentPrompter

/** Owns the single [HostController] (and so the single MiniAppEngine) for the process. */
class SampleApplication : Application() {
    lateinit var host: HostController
        private set

    override fun onCreate() {
        super.onCreate()
        lateinit var controller: HostController
        val prompter = ComposeConsentPrompter { appId -> controller.appName(appId) }
        controller = HostController(this, prompter, ActivityPermissionRequester())
        host = controller
        host.start()
    }
}
