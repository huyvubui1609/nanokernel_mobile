package io.nanokernel.core.loader

import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import io.nanokernel.bridge.transport.BridgeScript
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Serves files from [appDir]. When [bridgeScript] is set, also serves it at [BridgeScript.FALLBACK_PATH]
 * (pages load it through the tag `nanopack build` injects; it is a no-op where the document-start script already ran).
 * [allowedDomains] from the verified manifest are added to CSP `connect-src` as `https://{host}`.
 */
class InternalAppPathHandler(
    private val appDir: File,
    private val bridgeScript: String? = null,
    allowedDomains: List<String> = emptyList()
) : WebViewAssetLoader.PathHandler {

    private val headers = securityHeaders(allowedDomains)

    companion object {
        // Bare host names only, so a manifest value can never inject another CSP directive.
        private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")

        /** Same-origin only, plus https `fetch` to the manifest allow-list. No CORS header and no shared-origin allowance. */
        fun securityHeaders(allowedDomains: List<String>): Map<String, String> {
            val connect = (listOf("'self'") + allowedDomains.map { it.lowercase() }.filter { HOST.matches(it) }.map { "https://$it" })
                .distinct().joinToString(" ")
            return mapOf(
                "Content-Security-Policy" to "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; connect-src $connect; frame-ancestors 'none';",
                "X-Content-Type-Options" to "nosniff",
                "X-Frame-Options" to "DENY"
            )
        }


        private val EXTENSION_MIME_MAP = mapOf(
            "html" to "text/html",
            "htm" to "text/html",
            "js" to "application/javascript",
            "mjs" to "application/javascript",
            "css" to "text/css",
            "json" to "application/json",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "svg" to "image/svg+xml",
            "webp" to "image/webp",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "ttf" to "font/ttf",
            "wasm" to "application/wasm"
        )
    }

    override fun handle(path: String): WebResourceResponse? {
        if (bridgeScript != null && path == BridgeScript.FALLBACK_PATH) {
            return WebResourceResponse(
                "application/javascript", "UTF-8", 200, "OK", headers,
                ByteArrayInputStream(bridgeScript.toByteArray(Charsets.UTF_8))
            )
        }
        val canonicalBase = appDir.canonicalFile
        val targetFile = File(appDir, path).canonicalFile

        // Path traversal mitigation
        if (!targetFile.path.startsWith(canonicalBase.path + File.separator) && targetFile != canonicalBase) {
            return createErrorResponse(403, "Forbidden")
        }

        val resolvedFile = if (targetFile.isDirectory) {
            File(targetFile, "index.html").canonicalFile
        } else {
            targetFile
        }

        if (!resolvedFile.exists() || !resolvedFile.isFile) {
            return createErrorResponse(404, "Not Found")
        }

        return try {
            val mimeType = resolveMimeType(resolvedFile)
            val inputStream = FileInputStream(resolvedFile)
            WebResourceResponse(mimeType, "UTF-8", 200, "OK", headers, inputStream)
        } catch (e: IOException) {
            createErrorResponse(404, "Not Found")
        }
    }

    private fun resolveMimeType(file: File): String {
        val ext = file.extension.lowercase()
        return EXTENSION_MIME_MAP[ext]
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun createErrorResponse(status: Int, reason: String): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            status,
            reason,
            headers,
            ByteArrayInputStream("$status $reason".toByteArray(Charsets.UTF_8))
        )
    }
}
