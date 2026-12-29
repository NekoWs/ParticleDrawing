package work.nekow.particledrawing.platform

import work.nekow.particledrawing.core.network.FragmentedPayloads
import net.fabricmc.api.EnvType
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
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
        Minecraft.getInstance().connection != null && ClientPlayNetworking.canSend(payload.type())

    fun sendToServer(payload: CustomPacketPayload) {
        if (canSendToServer(payload)) ClientPlayNetworking.send(payload)
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        if (ServerPlayNetworking.canSend(player, FragmentedPayloads.channel(payload))) {
            FragmentedPayloads.send(payload) { ServerPlayNetworking.send(player, it) }
        }
    }
}
