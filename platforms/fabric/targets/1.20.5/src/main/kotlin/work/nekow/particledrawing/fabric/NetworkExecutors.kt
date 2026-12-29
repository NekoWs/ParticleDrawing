package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.client.Minecraft

// Fabric networking 4.0 does not expose these executors on every context yet.
internal fun ServerPlayNetworking.Context.server() = checkNotNull(player().server)
internal fun ServerConfigurationNetworking.Context.server() = ServerConfigurationNetworking.getServer(networkHandler())
internal fun ClientConfigurationNetworking.Context.client() = Minecraft.getInstance()
