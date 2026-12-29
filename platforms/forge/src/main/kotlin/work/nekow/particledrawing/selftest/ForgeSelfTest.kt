package work.nekow.particledrawing.selftest

import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.event.server.ServerStartedEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.platform.InstallationMode

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.DEDICATED_SERVER])
@Suppress("unused")
internal object ForgeSelfTest {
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
