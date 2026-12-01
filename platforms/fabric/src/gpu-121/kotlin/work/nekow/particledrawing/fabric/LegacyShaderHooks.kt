package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.resource.ResourceManagerHelper
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManager
import work.nekow.particledrawing.core.client.GlParticlePasses

internal fun registerLegacyShaderPrograms() {
    ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(object : SimpleSynchronousResourceReloadListener {
        override fun getFabricId() = Identifier.fromNamespaceAndPath("particledrawing", "gpu_particle_shaders")
        override fun onResourceManagerReload(manager: ResourceManager) = GlParticlePasses.reloadShaders()
    })
}
