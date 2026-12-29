package work.nekow.particledrawing.mixin.sodium.terrain;

import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import work.nekow.particledrawing.lighting.SodiumTerrainContext;

@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderContext", remap = false)
abstract class SodiumBlockContextMixin implements SodiumTerrainContext {
    @Shadow public abstract BlockPos pos();
    @Shadow public abstract Vector3fc origin();

    @Override public BlockPos particleDrawing$pos() { return pos(); }
    @Override public Vector3fc particleDrawing$origin() { return origin(); }
}
