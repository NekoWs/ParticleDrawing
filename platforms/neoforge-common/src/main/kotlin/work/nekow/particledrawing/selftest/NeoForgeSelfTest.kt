package work.nekow.particledrawing.selftest

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.server.ServerStartedEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.platform.InstallationMode

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.DEDICATED_SERVER])
@Suppress("unused")
internal object NeoForgeSelfTest {
    @SubscribeEvent @JvmStatic
    fun start(event: ServerStartedEvent) {
        if (!InstallationMode.isStandalone() || System.getProperty("pd.selftest") == null) return
        val server = event.server
        RuntimeSelfTest.onServerStarted(server)
        if (server.isDedicatedServer && java.lang.Boolean.getBoolean("pd.selftest.exit")) {
            server.halt(false)
        }
    }
}
