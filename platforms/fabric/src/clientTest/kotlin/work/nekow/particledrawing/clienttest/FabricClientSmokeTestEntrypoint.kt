package work.nekow.particledrawing.clienttest

import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents

class FabricClientSmokeTestEntrypoint : ClientModInitializer {
    override fun onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register { ClientSmokeTestRunner.tick() }
    }
}
