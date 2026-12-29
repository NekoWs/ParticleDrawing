package work.nekow.particledrawing.platform

import net.minecraft.client.Minecraft
import net.minecraft.server.level.ServerPlayer
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.ModList
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.server.ServerLifecycleHooks
import work.nekow.particledrawing.core.network.CustomPacketPayload
import work.nekow.particledrawing.core.network.NeoForgeNetwork

internal object LoaderPlatform {
    val isClientDist get() = FMLEnvironment.dist == Dist.CLIENT
    val gameDirectory get() = FMLPaths.GAMEDIR.get()
    const val syncOnJoin = false
    const val preferWeightedParticleTransparency = false
    val currentServer get() = ServerLifecycleHooks.getCurrentServer()

    fun isModLoaded(id: String): Boolean {
        val mods = ModList.get() ?: return false
        return mods.isLoaded(id) || (id == "iris" && mods.isLoaded("oculus")) ||
            (id == "sodium" && mods.isLoaded("embeddium"))
    }

    fun canSendToServer(payload: CustomPacketPayload) =
        Minecraft.getInstance().connection?.let { NeoForgeNetwork.present(it, payload) } == true

    fun sendToServer(payload: CustomPacketPayload) {
        if (canSendToServer(payload)) NeoForgeNetwork.sendToServer(payload)
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) =
        NeoForgeNetwork.sendToPlayer(player, payload)
}
