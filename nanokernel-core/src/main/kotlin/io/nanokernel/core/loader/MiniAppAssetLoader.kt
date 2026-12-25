package io.nanokernel.core.loader

import androidx.webkit.WebViewAssetLoader
import java.io.File

const val NANOKERNEL_DOMAIN = "nanokernel.internal"

/**
 * Serves `assetsDir` at `https://nanokernel.internal/{appId}/` only. Plain http is rejected by default.
 * Call [WebViewAssetLoader.shouldInterceptRequest] from the WebViewClient. Pass [bridgeScript] only when
 * the WebView lacks DOCUMENT_START_SCRIPT, so pages can load it from __nanokernel/bridge.js.
 */
fun createMiniAppAssetLoader(appId: String, assetsDir: File, bridgeScript: String? = null): WebViewAssetLoader =
    WebViewAssetLoader.Builder()
        .setDomain(NANOKERNEL_DOMAIN)
        .addPathHandler("/$appId/", InternalAppPathHandler(assetsDir, bridgeScript))
        .build()
