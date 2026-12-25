package io.nanokernel.sample

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import io.nanokernel.security.permission.OsPermissionRequester
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Stage 3 of the broker: the Android runtime prompt, launched from whichever host Activity is attached.
 * With no Activity attached the request is denied rather than queued.
 */
class ActivityPermissionRequester : OsPermissionRequester {
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var pending: CompletableDeferred<Map<String, Boolean>>? = null
    private val oneAtATime = Mutex()

    /** Call from `onCreate`, before the Activity is started. */
    fun attach(activity: ComponentActivity) {
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            pending?.complete(it)
        }
    }

    fun detach() {
        launcher = null
        pending?.complete(emptyMap())
    }

    override suspend fun request(permission: String): Boolean = oneAtATime.withLock {
        withContext(Dispatchers.Main) {
            val activityLauncher = launcher ?: return@withContext false
            // Android 12+ ignores a fine-location request unless coarse is requested with it.
            val permissions = if (permission == Manifest.permission.ACCESS_FINE_LOCATION) {
                arrayOf(permission, Manifest.permission.ACCESS_COARSE_LOCATION)
            } else {
                arrayOf(permission)
            }
            val answer = CompletableDeferred<Map<String, Boolean>>().also { pending = it }
            try {
                activityLauncher.launch(permissions)
                answer.await()[permission] == true
            } finally {
                pending = null
            }
        }
    }
}
