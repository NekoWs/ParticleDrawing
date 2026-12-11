package work.nekow.particledrawing.mixin;

import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import work.nekow.particledrawing.core.client.ParticleFrustumBounds;

@Mixin(Frustum.class)
public abstract class ParticleFrustumInvoker implements ParticleFrustumBounds {
    @Shadow
    private boolean cubeInFrustum(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        throw new AssertionError();
    }

    @Override
    public int pd$intersectBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return cubeInFrustum(minX, minY, minZ, maxX, maxY, maxZ) ? -2 : 0;
    }
}
