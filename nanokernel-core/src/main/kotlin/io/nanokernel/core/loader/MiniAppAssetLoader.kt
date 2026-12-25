package io.nanokernel.core.loader

import androidx.webkit.WebViewAssetLoader
import io.nanokernel.bridge.transport.MiniAppOrigin
import java.io.File

/**
 * Serves `assetsDir` at the app's own origin [MiniAppOrigin.of] `(appId)` only, e.g.
 * `https://{label}.internal/index.html`. Plain http is rejected by default.
 * Call [WebViewAssetLoader.shouldInterceptRequest] from the WebViewClient. With [bridgeScript] set, pages can load it
 * from `/__nanokernel/bridge.js`. [allowedDomains] extend CSP `connect-src` (see [InternalAppPathHandler]).
 */
fun createMiniAppAssetLoader(
    appId: String,
    assetsDir: File,
    bridgeScript: String? = null,
    allowedDomains: List<String> = emptyList()
): WebViewAssetLoader =
    WebViewAssetLoader.Builder()
        .setDomain(MiniAppOrigin.host(appId))
        .addPathHandler("/", InternalAppPathHandler(assetsDir, bridgeScript, allowedDomains))
        .build()
