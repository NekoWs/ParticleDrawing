package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.RenderStateShard
import net.minecraft.resources.Identifier
import net.minecraft.util.TriState

internal fun particleTextureState(id: Identifier) = RenderStateShard.TextureStateShard(id, TriState.DEFAULT, false)
