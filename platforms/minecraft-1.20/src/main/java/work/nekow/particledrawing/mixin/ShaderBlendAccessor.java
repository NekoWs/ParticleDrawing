package work.nekow.particledrawing.mixin;

import com.mojang.blaze3d.shaders.BlendMode;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import work.nekow.particledrawing.core.client.ParticleShaderBlend;

@Mixin(ShaderInstance.class)
public abstract class ShaderBlendAccessor implements ParticleShaderBlend {
    @Shadow @Final @Mutable private BlendMode blend;

    @Override
    public BlendMode pdSwapBlend(BlendMode next) {
        BlendMode previous = blend;
        blend = next;
        return previous;
    }
}
