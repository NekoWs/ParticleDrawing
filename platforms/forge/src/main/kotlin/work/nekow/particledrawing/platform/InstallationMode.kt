package work.nekow.particledrawing.platform

import net.minecraftforge.fml.loading.LoadingModList
import work.nekow.particledrawing.ParticleDrawing

internal object InstallationMode {
    @JvmStatic
    @Suppress("DEPRECATION")
    fun isStandalone(): Boolean {
        val mod = LoadingModList.get()?.getModFileById(ParticleDrawing.MODID) ?: return false
        return mod.file.provider.name() != "JarInJar"
    }
}
