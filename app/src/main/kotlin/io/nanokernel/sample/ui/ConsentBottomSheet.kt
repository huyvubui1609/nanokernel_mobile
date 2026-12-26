package io.nanokernel.sample.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Host-side [ConsentPrompter]: shows one [ConsentBottomSheet] at a time through [ConsentPromptHost]. */
class ComposeConsentPrompter(val appName: (appId: String) -> String) : ConsentPrompter {

    /**
     * One prompt on screen. Each carries its own answer, so a late callback from an earlier sheet can never answer
     * the next request. Not a data class: two prompts for equal requests are still different prompts.
     */
    class Prompt internal constructor(val request: ConsentRequest) {
        private val answer = CompletableDeferred<ConsentDecision>()

        /** The first decision wins; later calls do nothing. */
        fun decide(decision: ConsentDecision) {
            answer.complete(decision)
        }

        internal suspend fun await(): ConsentDecision = answer.await()
    }

    var pending by mutableStateOf<Prompt?>(null)
        private set
    private val oneAtATime = Mutex()

    /** Dismisses the pending prompt for [appId], if any, with [ConsentDecision.DISMISS] (never cached). */
    fun dismiss(appId: String) {
        pending?.takeIf { it.request.appId == appId }?.decide(ConsentDecision.DISMISS)
    }

    override suspend fun prompt(request: ConsentRequest): ConsentDecision = oneAtATime.withLock {
        withContext(Dispatchers.Main) {
            val prompt = Prompt(request).also { pending = it }
            try {
                prompt.await()
            } finally {
                pending = null
            }
        }
    }
}

/** Place once in the host UI; renders the sheet while a prompt is pending. */
@Composable
fun ConsentPromptHost(prompter: ComposeConsentPrompter) {
    val prompt = prompter.pending ?: return
    // A queued prompt can replace this one without a frame in between. key() gives each prompt a fresh sheet:
    // reused state would keep the sheet hidden and hand the previous prompt's answer to this one on dismiss.
    key(prompt) {
        ConsentBottomSheet(prompter.appName(prompt.request.appId), prompt.request.scope, prompt.request.reason, prompt::decide)
    }
}

/**
 * Allow is the primary action; Deny is secondary. Dismissing (swipe, scrim, back) reports [ConsentDecision.DISMISS].
 * Both buttons stay disabled until the sheet has settled and [CONSENT_ARM_DELAY_MS] has passed. The Mini-App picks
 * the moment the sheet opens, so without the delay it could slide the sheet under a tap the user aimed at the page.
 * Dismissing works at once: it grants nothing and is not remembered.
 */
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
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState.currentValue) {
        if (sheetState.currentValue == SheetValue.Expanded) {
            delay(CONSENT_ARM_DELAY_MS)
            armed = true
        }
    }
    fun close(decision: ConsentDecision) {
        chosen = decision
        coroutineScope.launch { sheetState.hide() }.invokeOnCompletion { onDecision(decision) }
    }

    ModalBottomSheet(onDismissRequest = { onDecision(chosen ?: ConsentDecision.DISMISS) }, sheetState = sheetState) {
        Column(
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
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
                Text(
                    text = stringResource(R.string.consent_remembered, appName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { close(ConsentDecision.DENY) },
                    enabled = armed,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.consent_deny)) }
                Button(
                    onClick = { close(ConsentDecision.ALLOW) },
                    enabled = armed,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.consent_allow)) }
            }
        }
    }
}

/** How long the fully expanded sheet must be on screen before Allow and Deny take a tap. */
const val CONSENT_ARM_DELAY_MS = 500L

@StringRes
private fun scopeLabel(scope: String): Int? = when (scope) {
    PermissionScopes.CAMERA -> R.string.scope_camera
    PermissionScopes.LOCATION -> R.string.scope_location
    PermissionScopes.BIOMETRICS -> R.string.scope_biometrics
    PermissionScopes.SECURE_STORAGE -> R.string.scope_storage_secure
    else -> null
}
