package work.nekow.particledrawing.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.core.client.DistantTerrainDepth;
import work.nekow.particledrawing.core.client.IrisFinalParticles;
import work.nekow.particledrawing.core.client.SceneParticlePass;
import work.nekow.particledrawing.core.client.ShaderCompat;

@Mixin(LevelRenderer.class)
abstract class SceneParticlePassMixin {
    @Unique
    private boolean pd$sceneParticlesDrawn;

    @Inject(method = "render", at = @At("HEAD"))
    private void pd$beginSceneParticles(CallbackInfo ci) {
        pd$sceneParticlesDrawn = false;
        IrisFinalParticles.arm(IrisFinalParticles.enabled() ? SceneParticlePass::renderIrisFinal : null);
    }

    // 26.2 把置顶绘制作为单独的帧图阶段。
    @Group(name = "pd$beforeAlwaysOnTop", min = 1, max = 1)
    @ModifyArg(method = "addAlwaysOnTopPass", require = 0, expect = 0, at = @At(value = "INVOKE",
        target = "Lcom/mojang/blaze3d/framegraph/FramePass;executes(Ljava/lang/Runnable;)V"))
    private Runnable pd$beforeAlwaysOnTopPass(Runnable draw) {
        return () -> {
            pd$renderBeforeAlwaysOnTop();
            draw.run();
        };
    }

    @Group(name = "pd$beforeAlwaysOnTop", min = 1, max = 1)
    @Inject(method = "executeAlwaysOnTop", require = 0, expect = 0, at = @At("HEAD"))
    private void pd$beforeAlwaysOnTopDraw(CallbackInfo ci) {
        pd$renderBeforeAlwaysOnTop();
    }

    @Unique
    private void pd$renderBeforeAlwaysOnTop() {
        // 保留置顶绘制之前的世界深度，等光影和远景完成后再提交粒子。
        if (ShaderCompat.INSTANCE.shaderpackActive() || DistantTerrainDepth.INSTANCE.getEnabled()) {
            SceneParticlePass.preserveWorldDepth();
        } else {
            pd$drawSceneParticles();
        }
    }

    // Iris 合成场景后再绘制，保留当前视图矩阵供粒子和深度采样使用。
    @Inject(method = "render", order = 1100, at = @At(value = "INVOKE",
        target = "Lorg/joml/Matrix4fStack;popMatrix()Lorg/joml/Matrix4fStack;", remap = false))
    private void pd$renderSceneParticles(CallbackInfo ci) {
        pd$drawSceneParticles();
    }

    @Unique
    private void pd$drawSceneParticles() {
        if (!pd$sceneParticlesDrawn) {
            pd$sceneParticlesDrawn = true;
            if (!IrisFinalParticles.drawn()) SceneParticlePass.render();
        }
    }

    @Inject(method = "endFrame", at = @At("TAIL"))
    private void pd$endSceneParticleFrame(CallbackInfo ci) {
        IrisFinalParticles.arm(null);
        SceneParticlePass.endFrame();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void pd$closeSceneParticlePass(CallbackInfo ci) {
        SceneParticlePass.close();
    }
}
