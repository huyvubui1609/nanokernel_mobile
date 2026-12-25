package io.nanokernel.sample

import android.os.Bundle
import android.os.Debug
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * NFR-MEM on a real device: marginal PSS, Java heap and native heap added by launching a second Mini-App
 * (`com.nanokernel.hello`) after the first (`com.nanokernel.coffeeshop`) is already running in the pool
 * and Chromium/WebView is already initialized. Logs `RESULT <json>` under tag `NanoKernelBench`.
 */
@RunWith(AndroidJUnit4::class)
class MemoryBenchmarkTest {

    @get:Rule
    val compose = createAndroidComposeRule<SampleHostActivity>()

    private val driver = HostDriver(compose)

    @Before
    fun setUp() {
        runBlocking {
            driver.host.engine.terminateMiniApp(HELLO_ID)
            driver.host.engine.terminateMiniApp(COFFEE_ID)
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            driver.host.engine.terminateMiniApp(HELLO_ID)
            driver.host.engine.terminateMiniApp(COFFEE_ID)
        }
    }

    @Test
    fun secondMiniAppMarginalMemory() {
        driver.waitForText("Coffee Express")
        driver.waitForText("Hello Mini-App")

        // First Mini-App initializes WebView/Chromium in this process; warm up bridge, hide it, and wait for PSS to stabilize.
        driver.openCoffee()
        driver.waitForText("Isolated origin")
        driver.invoke("Device.getInfo")
        Thread.sleep(2_000)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { driver.host.foreground == null }
        val before = settledSnapshot("before")

        // Launch second Mini-App while keeping the first alive in Background in the pool.
        driver.openHello()
        driver.waitForText("Isolated origin")
        driver.invoke("Device.getInfo")
        Thread.sleep(2_000)
        val after = settledSnapshot("after")

        val statsDelta = JSONObject()
        (before.stats.keys + after.stats.keys).sorted().forEach { key ->
            statsDelta.put(key, (after.stats[key] ?: 0L) - (before.stats[key] ?: 0L))
        }

        val result = JSONObject()
            .put("bench", "secondAppMemory")
            .put("firstApp", COFFEE_ID)
            .put("secondApp", HELLO_ID)
            .put("runningApps", driver.host.engine.runningAppIds.size)
            .put("pssBeforeKb", before.pssKb)
            .put("pssAfterKb", after.pssKb)
            .put("pssDeltaKb", after.pssKb - before.pssKb)
            .put("javaHeapBeforeKb", before.javaHeapKb)
            .put("javaHeapAfterKb", after.javaHeapKb)
            .put("javaHeapDeltaKb", after.javaHeapKb - before.javaHeapKb)
            .put("nativeHeapBeforeKb", before.nativeHeapKb)
            .put("nativeHeapAfterKb", after.nativeHeapKb)
            .put("nativeHeapDeltaKb", after.nativeHeapKb - before.nativeHeapKb)
            .put("heapCombinedDeltaKb", (after.javaHeapKb - before.javaHeapKb) + (after.nativeHeapKb - before.nativeHeapKb))
            .put("pssBeforeSamplesKb", before.pssSamples)
            .put("pssAfterSamplesKb", after.pssSamples)
            .put("statsDeltaKb", statsDelta)
            .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            .put("sdk", android.os.Build.VERSION.SDK_INT)

        Log.i(TAG, "RESULT $result")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("memoryBench", result.toString()) })

        assertEquals(listOf(COFFEE_ID, HELLO_ID).toSet(), driver.host.engine.runningAppIds.toSet())
        assertTrue("second app must be foreground", driver.host.foreground?.appId == HELLO_ID)
    }

    private data class MemSnapshot(
        val pssKb: Int,
        val javaHeapKb: Long,
        val nativeHeapKb: Long,
        val pssSamples: List<Int>,
        val stats: Map<String, Long>
    )

    private fun gcAndSettle() {
        Runtime.getRuntime().gc()
        Runtime.getRuntime().runFinalization()
        Thread.sleep(SETTLE_WAIT_MS)
    }

    private fun readSnapshot(): Pair<MemSnapshot, Debug.MemoryInfo> {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val javaHeapKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        val nativeHeapKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val stats = info.memoryStats.mapValues { (_, v) -> v.toLongOrNull() ?: 0L }
        return MemSnapshot(info.totalPss, javaHeapKb, nativeHeapKb, emptyList(), stats) to info
    }

    private fun settledSnapshot(label: String): MemSnapshot {
        // Repeat GC + 2s settle until consecutive PSS readings stay within 1% (or 1024 KB), up to MAX_SETTLE_ROUNDS.
        var prevPss = -1
        for (round in 1..MAX_SETTLE_ROUNDS) {
            gcAndSettle()
            val (snap, _) = readSnapshot()
            Log.i(TAG, "SETTLE $label round=$round pssKb=${snap.pssKb} javaKb=${snap.javaHeapKb} nativeKb=${snap.nativeHeapKb}")
            val diff = kotlin.math.abs(snap.pssKb - prevPss)
            val threshold = maxOf(1024, (snap.pssKb * 0.01).toInt())
            if (prevPss > 0 && diff <= threshold) break
            prevPss = snap.pssKb
        }

        // Take SAMPLE_COUNT readings spaced 500ms apart and return the median of each metric.
        val samples = mutableListOf<MemSnapshot>()
        repeat(SAMPLE_COUNT) {
            if (it > 0) Thread.sleep(500)
            samples += readSnapshot().first
        }
        val pssSorted = samples.map { it.pssKb }.sorted()
        val javaSorted = samples.map { it.javaHeapKb }.sorted()
        val nativeSorted = samples.map { it.nativeHeapKb }.sorted()
        val mid = SAMPLE_COUNT / 2
        val medianStats = samples.first().stats.keys.associateWith { key ->
            samples.map { it.stats[key] ?: 0L }.sorted()[mid]
        }
        val result = MemSnapshot(pssSorted[mid], javaSorted[mid], nativeSorted[mid], samples.map { it.pssKb }, medianStats)
        Log.i(TAG, "MEDIAN $label pssKb=${result.pssKb} javaKb=${result.javaHeapKb} nativeKb=${result.nativeHeapKb} samples=${result.pssSamples} stats=$medianStats")
        return result
    }

    private companion object {
        const val TAG = "NanoKernelBench"
        const val SETTLE_WAIT_MS = 2_000L
        const val MAX_SETTLE_ROUNDS = 5
        const val SAMPLE_COUNT = 5
    }
}
