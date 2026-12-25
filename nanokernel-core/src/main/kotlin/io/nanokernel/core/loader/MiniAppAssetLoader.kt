package io.nanokernel.core.loader

import androidx.webkit.WebViewAssetLoader
import io.nanokernel.bridge.transport.MiniAppOrigin
import java.io.File

/**
 * Serves `assetsDir` at the app's own origin [MiniAppOrigin.of] `(appId)` only, e.g.
 * `https://{label}.nanokernel.internal/index.html`. Plain http is rejected by default.
 * Call [WebViewAssetLoader.shouldInterceptRequest] from the WebViewClient. Pass [bridgeScript] only when
 * the WebView lacks DOCUMENT_START_SCRIPT, so pages can load it from `/__nanokernel/bridge.js`.
 */
fun createMiniAppAssetLoader(appId: String, assetsDir: File, bridgeScript: String? = null): WebViewAssetLoader =
    WebViewAssetLoader.Builder()
        .setDomain(MiniAppOrigin.host(appId))
        .addPathHandler("/", InternalAppPathHandler(assetsDir, bridgeScript))
        .build()
