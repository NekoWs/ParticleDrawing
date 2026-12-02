package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import work.nekow.particledrawing.lighting.DynamicLightManager;

// 实体渲染光照混入（1.21.1）：与方块光照口径一致，把动态光照按小数精度合并进打包光坐标。
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity> {

    @ModifyReturnValue(
        method = "getPackedLightCoords(Lnet/minecraft/world/entity/Entity;F)I",
        at = @At("RETURN"),
        require = 1
    )
    private int particleDrawing$raiseEntityLight(int packed, T entity, float partialTickTime) {
        return DynamicLightManager.getLightmapWithDynamicLight(
            packed, entity.getX(), entity.getEyeY(), entity.getZ());
    }
}
