package work.nekow.particledrawing.selftest

import net.fabricmc.api.DedicatedServerModInitializer
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.minecraft.server.dedicated.DedicatedServer
import work.nekow.particledrawing.platform.InstallationMode

class FabricSelfTest : DedicatedServerModInitializer {
    override fun onInitializeServer() {
        if (!InstallationMode.isStandalone() || System.getProperty("pd.selftest") == null) return
        ServerLifecycleEvents.SERVER_STARTED.register { server ->
            RuntimeSelfTest.onServerStarted(server)
            // Fabric 的 GameTestServer 也会报告 isDedicatedServer，由测试框架自行停服。
            if (server is DedicatedServer && java.lang.Boolean.getBoolean("pd.selftest.exit")) server.halt(false)
        }
    }
}
