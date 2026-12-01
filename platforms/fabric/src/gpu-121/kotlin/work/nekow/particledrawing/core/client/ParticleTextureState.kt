package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.RenderStateShard
import net.minecraft.resources.Identifier

internal fun particleTextureState(id: Identifier) = RenderStateShard.TextureStateShard(id, false)
