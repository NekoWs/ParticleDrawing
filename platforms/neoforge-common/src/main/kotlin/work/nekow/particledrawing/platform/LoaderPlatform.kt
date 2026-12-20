package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerPlayer
import net.neoforged.fml.ModList
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.server.ServerLifecycleHooks

internal object LoaderPlatform {
    val isClientDist get() = VersionPlatform.isClientDist
    val gameDirectory get() = FMLPaths.GAMEDIR.get()
    const val preferWeightedParticleTransparency = false
    val currentServer get() = ServerLifecycleHooks.getCurrentServer()

    fun isModLoaded(id: String) = ModList.get()?.isLoaded(id) == true

    fun canSendToServer(payload: CustomPacketPayload) = Minecraft.getInstance().connection?.hasChannel(payload) == true

    fun sendToServer(payload: CustomPacketPayload) {
        if (canSendToServer(payload)) VersionPlatform.sendToServer(payload)
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        PacketDistributor.sendToPlayer(player, payload)
    }
}
