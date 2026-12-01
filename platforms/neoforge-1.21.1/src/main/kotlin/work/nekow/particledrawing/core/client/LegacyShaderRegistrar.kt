package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.resources.Identifier

internal fun interface LegacyShaderProvider {
    fun get(): LegacyShader?
}

internal fun interface LegacyShaderRegistrar {
    fun register(id: Identifier, format: VertexFormat): LegacyShaderProvider
}
