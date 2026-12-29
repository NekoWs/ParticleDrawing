package work.nekow.particledrawing.platform

import work.nekow.particledrawing.core.network.FragmentedPayloads
import net.fabricmc.api.EnvType
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import work.nekow.particledrawing.fabric.FabricNetwork
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import work.nekow.particledrawing.core.network.CustomPacketPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer

internal object LoaderPlatform {
    private val loader = FabricLoader.getInstance()
    val isClientDist get() = loader.environmentType == EnvType.CLIENT
    val gameDirectory get() = loader.gameDir
    const val preferWeightedParticleTransparency = true
    var currentServer: MinecraftServer? = null

    fun isModLoaded(id: String) = loader.isModLoaded(id)

    fun canSendToServer(payload: CustomPacketPayload) =
        Minecraft.getInstance().connection != null && ClientPlayNetworking.canSend(FragmentedPayloads.channel(payload).id())

    fun sendToServer(payload: CustomPacketPayload) {
        if (canSendToServer(payload)) FragmentedPayloads.send(payload) { part ->
            ClientPlayNetworking.send(part.type().id(), FabricNetwork.encode(part, false))
        }
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) = FabricNetwork.sendToPlayer(player, payload)
}
