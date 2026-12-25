package io.nanokernel.sample.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.nanokernel.sample.R
import io.nanokernel.security.permission.ConsentDecision
import io.nanokernel.security.permission.ConsentPrompter
import io.nanokernel.security.permission.ConsentRequest
import io.nanokernel.security.permission.PermissionScopes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Host-side [ConsentPrompter]: shows one [ConsentBottomSheet] at a time through [ConsentPromptHost]. */
class ComposeConsentPrompter(val appName: (appId: String) -> String) : ConsentPrompter {
    var pending by mutableStateOf<ConsentRequest?>(null)
        private set
    private var answer: CompletableDeferred<ConsentDecision>? = null
    private val oneAtATime = Mutex()

    override suspend fun prompt(request: ConsentRequest): ConsentDecision = oneAtATime.withLock {
        withContext(Dispatchers.Main) {
            val deferred = CompletableDeferred<ConsentDecision>().also { answer = it }
            pending = request
            try {
                deferred.await()
            } finally {
                pending = null
                answer = null
            }
        }
    }

    fun decide(decision: ConsentDecision) {
        answer?.complete(decision)
    }
}

/** Place once in the host UI; renders the sheet while a prompt is pending. */
@Composable
fun ConsentPromptHost(prompter: ComposeConsentPrompter) {
    val request = prompter.pending ?: return
    ConsentBottomSheet(prompter.appName(request.appId), request.scope, request.reason, prompter::decide)
}

/** Allow is the primary action; Deny is secondary. Dismissing (swipe, scrim, back) reports [ConsentDecision.DISMISS]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConsentBottomSheet(
    appName: String,
    scope: String,
    reason: String?,
    onDecision: (ConsentDecision) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    // A dismiss callback fired by the hide animation must not override the button the user pressed.
    var chosen by remember { mutableStateOf<ConsentDecision?>(null) }
    fun close(decision: ConsentDecision) {
        chosen = decision
        coroutineScope.launch { sheetState.hide() }.invokeOnCompletion { onDecision(decision) }
    }

    ModalBottomSheet(onDismissRequest = { onDecision(chosen ?: ConsentDecision.DISMISS) }, sheetState = sheetState) {
        Column(
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val capability = scopeLabel(scope)?.let { stringResource(it) } ?: scope
            Text(
                text = stringResource(R.string.consent_title, appName, capability),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (reason != null) {
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { close(ConsentDecision.DENY) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.consent_deny)) }
                Button(
                    onClick = { close(ConsentDecision.ALLOW) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.consent_allow)) }
            }
        }
    }
}

@StringRes
private fun scopeLabel(scope: String): Int? = when (scope) {
    PermissionScopes.CAMERA -> R.string.scope_camera
    PermissionScopes.LOCATION -> R.string.scope_location
    PermissionScopes.BIOMETRICS -> R.string.scope_biometrics
    PermissionScopes.SECURE_STORAGE -> R.string.scope_storage_secure
    else -> null
}
