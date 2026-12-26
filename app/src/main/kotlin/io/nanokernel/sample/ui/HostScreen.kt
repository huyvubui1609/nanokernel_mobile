package io.nanokernel.sample.ui

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.MiniAppContainer
import io.nanokernel.core.lifecycle.MiniAppLifecycleObserver
import io.nanokernel.core.pack.MiniAppManifest
import io.nanokernel.sample.HostController
import io.nanokernel.sample.R
import io.nanokernel.sample.RejectedPackage
import io.nanokernel.security.permission.ConsentDecision
import kotlinx.coroutines.launch

@Composable
fun HostScreen(host: HostController) {
    val snackbar = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    LaunchedEffect(host.message) {
        val text = host.message ?: return@LaunchedEffect
        host.message = null
        snackbarScope.launch { snackbar.showSnackbar(text) }
    }
    val foreground = host.foreground
    Scaffold(
        topBar = { if (foreground == null) LauncherTopBar() else MiniAppTopBar(host, foreground) },
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (foreground == null) {
                // Launcher only: inside a Mini-App the notice would cost viewport height for a warning that
                // applies only to apps that fetch from the network.
                if (!host.online) OfflineNotice()
                Launcher(host)
            } else {
                MiniAppFrame(host, foreground)
            }
        }
    }
    val pendingPrompt = host.prompter.pending
    LaunchedEffect(foreground?.appId, pendingPrompt) {
        if (pendingPrompt != null && pendingPrompt.request.appId != foreground?.appId) {
            pendingPrompt.decide(ConsentDecision.DISMISS)
        }
    }
    if (pendingPrompt != null && pendingPrompt.request.appId == foreground?.appId) {
        ConsentPromptHost(host.prompter)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LauncherTopBar() {
    TopAppBar(title = { Text(stringResource(R.string.launcher_title)) })
}

/**
 * Title from `Navigation.setTitle`, the isolated-origin indicator, back (hide), menu and close.
 * The verified manifest name is always on screen: as the title, or on the indicator line once the page has set a
 * title of its own, so a page cannot pass itself off as another app. The origin host is a hash nobody can read, so
 * the line says what it means and the full host is in the content description.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniAppTopBar(host: HostController, container: MiniAppContainer) {
    val name = host.appName(container.appId)
    val title = host.titleOf(container)
    val originLabel = stringResource(R.string.secure_origin, name, MiniAppOrigin.host(container.appId))
    var menuOpen by remember { mutableStateOf(false) }
    val originText = if (title == name) stringResource(R.string.isolated_origin) else stringResource(R.string.isolated_origin_of, name)
    var originLines by remember(originText) { mutableIntStateOf(1) }
    val density = LocalDensity.current
    // At large font scales the middle title slot between the 48dp icon buttons is too narrow for the origin line,
    // so move it to a full-width strip directly under the bar where it never truncates.
    val originBelowBar = density.fontScale >= 1.5f
    val titleMaxLines = if (originBelowBar) 2 else 1
    var titleLines by remember(title, originBelowBar) { mutableIntStateOf(1) }
    val typography = MaterialTheme.typography
    val titleHeight = with(density) {
        typography.titleLarge.lineHeight.toDp() * titleLines +
            if (originBelowBar) 0.dp else typography.labelSmall.lineHeight.toDp() * originLines
    }
    Column {
        TopAppBar(
            expandedHeight = maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, titleHeight + 16.dp),
            navigationIcon = {
                IconButton(onClick = host::hideForeground) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            },
            title = {
                Column {
                    Text(
                        title,
                        maxLines = titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { titleLines = it.lineCount.coerceIn(1, titleMaxLines) }
                    )
                    if (!originBelowBar) {
                        OriginIndicator(originText, originLabel) { originLines = it.coerceIn(1, 2) }
                    }
                }
            },
            actions = {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_menu))
                    }
                    // The dark theme has no visible shadow, so the menu needs an edge against the Mini-App page.
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_reset_permissions)) },
                            onClick = {
                                menuOpen = false
                                host.resetPermissions(container.appId)
                            }
                        )
                    }
                }
                IconButton(onClick = host::closeForeground) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close))
                }
            }
        )
        if (originBelowBar) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                OriginIndicator(originText, originLabel, scaled = true) {}
            }
        }
    }
}

@Composable
private fun OriginIndicator(originText: String, originLabel: String, scaled: Boolean = false, onLines: (Int) -> Unit) {
    val iconSize = if (scaled) 12.dp * LocalDensity.current.fontScale.coerceAtMost(1.5f) else 12.dp
    Row(
        verticalAlignment = if (scaled) Alignment.Top else Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = originLabel }
    ) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = null,
            modifier = Modifier.padding(top = if (scaled) 2.dp else 0.dp).size(iconSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(4.dp))
        Text(
            originText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { onLines(it.lineCount) }
        )
    }
}

@Composable
private fun OfflineNotice() {
    Text(
        stringResource(R.string.offline_notice),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun Launcher(host: HostController) {
    // The engine evicts pooled apps under memory pressure while the host is in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { host.refreshRunning() }
    if (host.loading) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.size(16.dp))
            Text(stringResource(R.string.verifying_packages), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyVerticalGrid(
        // A tile needs 181dp for Open and Close side by side, so the 183dp minimum starts two columns at a 410dp
        // screen and gives narrower phones one. Tiles widen with the font scale and never narrow below the 1.0 width.
        columns = GridCells.Adaptive(minSize = 183.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        if (host.apps.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.no_apps), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(host.apps, key = { it.appId }) { app ->
            AppTile(
                app,
                launching = host.launchingAppId == app.appId,
                running = app.appId in host.running,
                onLaunch = { host.launch(app) },
                onClose = { host.close(app.appId) }
            )
        }
        if (host.rejected.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { RejectedList(host.rejected) }
        }
    }
}

/** Open is the tile's one launch target; the card is not clickable, so its border is decoration. */
@Composable
private fun AppTile(app: MiniAppManifest, launching: Boolean, running: Boolean, onLaunch: () -> Unit, onClose: () -> Unit) {
    OutlinedCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(app.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(if (running) R.string.app_version_running else R.string.app_version, app.version),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val openingLabel = stringResource(R.string.action_opening)
                Button(
                    onClick = onLaunch,
                    enabled = !launching,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("open-${app.appId}")
                ) {
                    // Spinner keeps the button width stable during relaunch so a wider label cannot wrap on two columns.
                    if (launching) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp).semantics { contentDescription = openingLabel }
                        )
                    } else {
                        Text(stringResource(R.string.action_open), maxLines = 1, softWrap = false)
                    }
                }
                if (running) {
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.action_close_running), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun RejectedList(rejected: List<RejectedPackage>) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.blocked_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            stringResource(R.string.blocked_explainer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        rejected.forEach { item ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(item.fileName, style = MaterialTheme.typography.bodyMedium)
                Text(item.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/**
 * Hosts the container's WebView. The view moves between frames when the composition changes, so it is detached on
 * release (the WebView outlives this Activity in the pool). Lifecycle: the foreground container follows the Activity.
 */
@Composable
private fun MiniAppFrame(host: HostController, container: MiniAppContainer) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(container, lifecycle) {
        val observer = MiniAppLifecycleObserver(container, host.scope)
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Predictive back (SDD 9): page history first, then back to the launcher with the app kept warm.
    BackHandler {
        val webView = container.containerView as? WebView
        if (webView?.canGoBack() == true) webView.goBack() else host.hideForeground()
    }
    key(container.containerId) {
        AndroidView(
            factory = { context -> FrameLayout(context) },
            update = { frame ->
                val view = container.containerView
                if (view.parent !== frame) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    frame.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            },
            onRelease = { frame -> frame.removeAllViews() },
            modifier = Modifier.fillMaxSize()
        )
    }
}
