package io.nanokernel.core.view

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import io.nanokernel.bridge.transport.MiniAppOrigin
import java.io.ByteArrayInputStream

/** Applies the SDD 3.1 WebSettings: no file/content access, no mixed content. */
@SuppressLint("SetJavaScriptEnabled") // Mini-Apps are signed JS bundles locked to their own origin by NanoKernelWebViewClient.
@Suppress("DEPRECATION") // file-URL flags are deprecated (and default false) on API 30+; set explicitly for API 26-29.
fun hardenWebView(webView: WebView) {
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        allowFileAccessFromFileURLs = false
        allowUniversalAccessFromFileURLs = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        cacheMode = WebSettings.LOAD_DEFAULT
    }
}

/**
 * Locks a WebView to [MiniAppOrigin.of] `(appId)`: own-origin requests are served only by [assetLoader] (never the
 * network), off-origin main-frame navigation is always refused, and off-origin subresources load only over https from
 * a host listed in the manifest [allowedDomains] (exact, case-insensitive match).
 */
class NanoKernelWebViewClient(
    appId: String,
    private val assetLoader: WebViewAssetLoader,
    allowedDomains: List<String>,
    private val pageFinished: (url: String) -> Unit = {}
) : WebViewClient() {

    private val host = MiniAppOrigin.host(appId)
    private val allowedHosts = allowedDomains.map { it.lowercase() }.toSet()

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !isOwnOrigin(request.url)

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        return when {
            isOwnOrigin(url) -> assetLoader.shouldInterceptRequest(url) ?: blocked(404, "Not Found")
            !request.isForMainFrame && url.scheme == "https" && url.host?.lowercase() in allowedHosts -> null
            else -> blocked(403, "Forbidden")
        }
    }

    override fun onPageFinished(view: WebView, url: String) = pageFinished(url)

    private fun isOwnOrigin(url: Uri) = url.scheme == "https" && url.host?.lowercase() == host && url.port == -1

    private fun blocked(status: Int, reason: String) =
        WebResourceResponse("text/plain", "UTF-8", status, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
}
