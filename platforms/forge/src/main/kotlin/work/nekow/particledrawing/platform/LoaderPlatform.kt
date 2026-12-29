package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.server.level.ServerPlayer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.fml.ModList
import net.minecraftforge.fml.loading.FMLEnvironment
import net.minecraftforge.fml.loading.FMLPaths
import net.minecraftforge.server.ServerLifecycleHooks
import work.nekow.particledrawing.core.network.CustomPacketPayload
import work.nekow.particledrawing.core.network.PlayChannel
import work.nekow.particledrawing.core.network.PlayMessage

internal object LoaderPlatform {
    val isClientDist get() = FMLEnvironment.dist == Dist.CLIENT
    val gameDirectory get() = FMLPaths.GAMEDIR.get()
    const val preferWeightedParticleTransparency = false
    val currentServer get() = ServerLifecycleHooks.getCurrentServer()

    fun isModLoaded(id: String): Boolean {
        val mods = ModList.get() ?: return false
        return mods.isLoaded(id) || (id == "iris" && mods.isLoaded("oculus")) ||
            (id == "sodium" && mods.isLoaded("embeddium"))
    }

    fun canSendToServer(payload: CustomPacketPayload) =
        Minecraft.getInstance().connection?.connection?.let(PlayChannel::present) == true

    fun sendToServer(payload: CustomPacketPayload) {
        if (canSendToServer(payload)) PlayMessage.toServer(payload)
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) = PlayMessage.toPlayer(player, payload)
}
