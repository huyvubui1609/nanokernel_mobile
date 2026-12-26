package io.nanokernel.core.pack

import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.permission.PermissionScopes
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class MiniAppManifest(
    val appId: String,
    val version: String,
    val versionCode: Int,
    val name: String,
    val entry: String,
    val permissions: List<String>,
    val allowedDomains: List<String>,
    val assetDigest: String
) {
    companion object {
        // appId and version become directory names, so they must be a single safe path segment.
        private val SAFE_SEGMENT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
        private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")

        fun parse(bytes: ByteArray): NanoResult<MiniAppManifest, String> = try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val appId = json.getString("appId")
            val version = json.getString("version")
            val entry = json.optString("entry", "index.html")
            val assetDigest = json.getString("assetDigest")
            val permissions = json.optJSONArray("permissions").toStringList()
            val unknownScope = permissions.firstOrNull { it !in PermissionScopes.all }
            when {
                !SAFE_SEGMENT.matches(appId) -> NanoResult.Error("Invalid appId: $appId")
                !SAFE_SEGMENT.matches(version) -> NanoResult.Error("Invalid version: $version")
                !isSafeRelativePath(entry) -> NanoResult.Error("Invalid entry: $entry")
                !SHA256_HEX.matches(assetDigest) -> NanoResult.Error("Invalid assetDigest")
                // Signed manifest: an unknown scope is a packaging error, never a runtime one.
                unknownScope != null -> NanoResult.Error("Unknown permission scope: $unknownScope")
                else -> NanoResult.Success(
                    MiniAppManifest(
                        appId = appId,
                        version = version,
                        versionCode = json.getInt("versionCode"),
                        name = json.getString("name"),
                        entry = entry,
                        permissions = permissions,
                        allowedDomains = json.optJSONObject("network")
                            ?.optJSONArray("allowedDomains").toStringList(),
                        assetDigest = assetDigest.lowercase()
                    )
                )
            }
        } catch (e: JSONException) {
            NanoResult.Error(e.message ?: "Malformed manifest.json")
        }

        internal fun isSafeRelativePath(path: String): Boolean =
            !path.contains('\\') && !path.contains('\u0000') &&
                !path.contains('\n') && !path.contains('\r') &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }

        private fun JSONArray?.toStringList(): List<String> =
            if (this == null) emptyList() else List(length()) { getString(it) }
    }
}
