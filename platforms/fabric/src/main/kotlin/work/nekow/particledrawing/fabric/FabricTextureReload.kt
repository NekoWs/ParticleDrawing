package work.nekow.particledrawing.fabric

import work.nekow.particledrawing.core.client.ClientCommandSuggestions
import work.nekow.particledrawing.core.client.ParticleModelRenderer
import work.nekow.particledrawing.core.client.TextureCache

internal object FabricTextureReload {
    fun invalidate() {
        TextureCache.clearParticleResources()
        ParticleModelRenderer.clear()
        ClientCommandSuggestions.invalidate()
    }
}
