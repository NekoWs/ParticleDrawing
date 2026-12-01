package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Desc;
import work.nekow.particledrawing.lighting.DynamicLightManager;
import work.nekow.particledrawing.lighting.TerrainVertexConsumer;

@Mixin(value = ModelBlockRenderer.class, priority = 900)
abstract class TerrainLightMixin {
    @WrapOperation(method = "putQuadData", at = @At(value = "INVOKE", desc = @Desc(
            owner = VertexConsumer.class, value = "putBulkData", args = {
            PoseStack.Pose.class, BakedQuad.class, float[].class, float.class, float.class,
            float.class, float.class, int[].class, int.class, boolean.class}
    )))
    private void pd$shadeTerrain(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float[] shades,
            float red, float green, float blue, float alpha, int[] light, int overlay, boolean useQuadColor,
            Operation<Void> original, BlockAndTintGetter level, BlockState state, BlockPos pos) {
        if (DynamicLightManager.hasTerrainLightsAt(pos.getX(), pos.getY(), pos.getZ())) {
            consumer = new TerrainVertexConsumer(consumer, quad, pos, state.getOffset(pos));
        }
        original.call(consumer, pose, quad, shades, red, green, blue, alpha, light, overlay, useQuadColor);
    }
}
