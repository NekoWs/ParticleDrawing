package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import org.apache.logging.log4j.LogManager
import java.io.File

internal object ClientSmokeTestRunner {
    private val logger = LogManager.getLogger("ParticleDrawing")
    private val mode = System.getProperty("pd.clientSelfTest")
    private val timeoutNanos = System.getProperty("pd.clientSelfTestTimeoutSeconds", "120")
        .toLong() * 1_000_000_000L
    private var startedAt = 0L
    private var finished = false

    // 只有接入渲染帧事件的平台才传入 benchmark。
    fun tick(benchmark: (() -> Boolean)? = null) {
        if (mode == null || finished) return
        val now = System.nanoTime()
        if (startedAt == 0L) {
            startedAt = now
            logger.info("[PD-CLIENT-SELFTEST] START ({})", mode)
        }
        val minecraft = Minecraft.getInstance()
        try {
            check(!minecraft.mouseHandler.isMouseGrabbed) { "Background client grabbed the mouse" }
            check(now - startedAt < timeoutNanos) {
                "Timed out waiting for smoke test completion"
            }
            val passed = when (mode) {
                "local", "server", "dedicated", "transition" -> LocalDrawingSmokeTest.tick()
                "sync", "rejoin" -> DedicatedSyncSmoke.tick(mode == "rejoin")
                "soak" -> LocalDrawingSoak.tick()
                "benchmark" -> checkNotNull(benchmark) { "This client has no benchmark frame callback" }.invoke()
                else -> error("Unknown pd.clientSelfTest mode: $mode")
            }
            if (passed) {
                finished = true
                File(System.getProperty("pd.clientSelfTestResult")).writeText("PASS")
                logger.info("[PD-CLIENT-SELFTEST] PASS ({})", mode)
                minecraft.stop()
            }
        } catch (failure: Throwable) {
            finished = true
            // The screen is stored on Minecraft before the Gui screen API was introduced.
            val screen = runCatching { minecraft.javaClass.getField("screen").get(minecraft) as? Screen }
                .getOrElse {
                    runCatching { minecraft.gui.javaClass.getMethod("screen").invoke(minecraft.gui) as? Screen }.getOrNull()
                }
            logger.error(
                "[PD-CLIENT-SELFTEST] FAIL ($mode), screen=${screen?.javaClass?.name}, screenTitle=${screen?.getTitle()?.string}, " +
                    "player=${minecraft.player != null}, world=${minecraft.level != null}, " +
                    "connection=${minecraft.connection != null}",
                failure,
            )
            minecraft.stop()
        }
    }
}
