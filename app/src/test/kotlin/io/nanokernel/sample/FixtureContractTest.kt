package io.nanokernel.sample

import io.nanokernel.core.pack.NapPackageInstaller
import io.nanokernel.core.pack.PackageInstallError
import io.nanokernel.security.model.NanoResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Cross-language contract: the committed fixtures were built by tooling/nanopack (TypeScript) and must install with
 * the Kotlin installer. Fails if nanopack's assetDigest or signature format drifts from NapPackageInstaller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FixtureContractTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // Unit tests run from the module directory.
    private val publicKey = File("src/main/res/raw/dev_public_key.bin").readBytes()
    private fun fixture(name: String) = File("src/main/assets/fixtures/$name").readBytes()

    @Test
    fun `nanopack coffee-shop fixture installs with the committed dev public key`() {
        val result = NapPackageInstaller(tempFolder.root).install(fixture("coffee-shop.nap"), publicKey)

        val installed = (result as NanoResult.Success).data
        assertEquals("com.nanokernel.coffeeshop", installed.manifest.appId)
        assertEquals(listOf("scope.location", "scope.storage.secure"), installed.manifest.permissions)
        val entry = File(installed.assetsDir, installed.manifest.entry).readText()
        assertTrue("bridge tag must be signed into the entry page", entry.contains("""<script src="/__nanokernel/bridge.js"></script>"""))
    }

    @Test
    fun `nanopack hello fixture installs with the committed dev public key`() {
        val result = NapPackageInstaller(tempFolder.root).install(fixture("hello.nap"), publicKey)

        val installed = (result as NanoResult.Success).data
        assertEquals("com.nanokernel.hello", installed.manifest.appId)
        assertEquals(emptyList<String>(), installed.manifest.permissions)
        val entry = File(installed.assetsDir, installed.manifest.entry).readText()
        assertTrue("bridge tag must be signed into the entry page", entry.contains("""<script src="/__nanokernel/bridge.js"></script>"""))
    }

    @Test
    fun `fixture signed by another key is rejected`() {
        val result = NapPackageInstaller(tempFolder.root).install(fixture("untrusted-coffee.nap"), publicKey)

        assertEquals(PackageInstallError.SignatureInvalid, (result as NanoResult.Error).error)
        assertTrue(tempFolder.root.listFiles().orEmpty().isEmpty())
    }
}
