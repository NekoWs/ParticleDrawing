package work.nekow.particledrawing.platform

import net.neoforged.fml.loading.LoadingModList
import work.nekow.particledrawing.ParticleDrawing

internal object InstallationMode {
    // LoadingModList.get() also supports the FML versions before FMLLoader.getCurrent().
    @JvmStatic
    @Suppress("DEPRECATION")
    fun isStandalone(): Boolean {
        val mod = LoadingModList.get()?.getModFileById(ParticleDrawing.MODID) ?: return false
        return mod.file.discoveryAttributes.parent() == null
    }
}
