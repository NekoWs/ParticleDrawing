package work.nekow.particledrawing.recording.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;

/** Development capture only. Iris 1.11.7 binds its own samplers and attachments behind iris:composite. */
@Mixin(targets = "com.mojang.renderpearl.frontend.FrontendRenderPass", remap = false)
abstract class IrisRenderPassMixin {
    @Shadow private FrontendRenderPipeline boundPipeline;
    @Shadow @Final protected HashMap<String, Object> uniforms;

    @WrapOperation(method = "validateDraw(Ljava/util/Collection;ZZ)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Collection;contains(Ljava/lang/Object;)Z"))
    private boolean pd$ignoreUnusedBlitSampler(Collection<?> ignored, Object name, Operation<Boolean> original) {
        if (original.call(ignored, name)) return true;
        return "InSampler".equals(name) && "iris:composite".equals(boundPipeline.name()) && uniforms.get(name) == null;
    }

    // The custom program samples the scene depth into a color target without a depth attachment.
    @ModifyExpressionValue(method = "validateDraw(Ljava/util/Collection;ZZ)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;wantsDepthTexture()Z"))
    private boolean pd$needsDepthAttachment(boolean required) {
        return required && !"iris:composite".equals(boundPipeline.name());
    }

    // Iris replaces the vanilla slots with List.of(extendedFormat) for terrain, entities and glyphs.
    // Preserve validation of slot 0 and all layouts other than this one-slot shader format.
    @WrapOperation(method = "validateDraw(Ljava/util/Collection;ZZ)V", allow = 1,
            slice = @Slice(from = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;vertexFormats()Ljava/util/List;")),
            at = @At(value = "INVOKE", target = "Ljava/util/List;get(I)Ljava/lang/Object;"))
    private Object pd$vertexFormat(List<?> formats, int slot, Operation<Object> original) {
        if (slot > 0 && formats.size() == 1 && formats == boundPipeline.vertexFormats()
                && formats.getFirst() instanceof VertexFormat format && format.contains("mc_midTexCoord")
                && (format.contains("at_tangent") || format.contains("iris_Normal"))) return null;
        return original.call(formats, slot);
    }
}
