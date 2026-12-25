package io.nanokernel.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.nanokernel.sample.ui.HostScreen
import io.nanokernel.sample.ui.NanoKernelTheme

/** Host shell: launcher grid, Mini-App viewport, consent sheet. The engine lives in [SampleApplication]. */
class SampleHostActivity : ComponentActivity() {

    private val host get() = (application as SampleApplication).host

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        host.permissions.attach(this)
        setContent { NanoKernelTheme { HostScreen(host) } }
    }

    override fun onDestroy() {
        host.permissions.detach()
        host.onHostDestroyed()
        super.onDestroy()
    }
}
