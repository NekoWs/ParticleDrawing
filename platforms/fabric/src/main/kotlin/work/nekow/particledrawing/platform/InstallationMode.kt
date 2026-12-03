package work.nekow.particledrawing.platform

import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.ModOrigin
import work.nekow.particledrawing.ParticleDrawing

internal object InstallationMode {
    @JvmStatic
    fun isStandalone(): Boolean {
        val mod = FabricLoader.getInstance().getModContainer(ParticleDrawing.MODID).orElse(null) ?: return false
        return mod.origin.kind != ModOrigin.Kind.NESTED
    }
}
