package work.nekow.particledrawing.clienttest

import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents

class FabricClientSmokeTestEntrypoint : ClientModInitializer {
    override fun onInitializeClient() {
        if (System.getProperty("pd.clientSelfTest") == "benchmark") {
            WorldRenderEvents.END.register { LocalDrawingBenchmark.onFrame() }
            ClientTickEvents.END_CLIENT_TICK.register { ClientSmokeTestRunner.tick(LocalDrawingBenchmark::tick) }
        } else {
            ClientTickEvents.END_CLIENT_TICK.register { ClientSmokeTestRunner.tick() }
        }
    }
}
