package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.Identifier
import java.util.function.Consumer

fun interface LegacyShaderRegistrar {
    fun register(id: Identifier, format: VertexFormat, callback: Consumer<ShaderInstance>)
}
