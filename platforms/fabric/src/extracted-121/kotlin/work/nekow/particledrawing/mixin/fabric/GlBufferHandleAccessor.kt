package work.nekow.particledrawing.mixin.fabric

import com.mojang.blaze3d.opengl.GlBuffer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(GlBuffer::class)
interface GlBufferHandleAccessor {
    @Accessor("handle")
    fun pdrawGetHandle(): Int
}
