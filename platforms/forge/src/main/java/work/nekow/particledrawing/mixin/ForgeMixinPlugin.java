package work.nekow.particledrawing.mixin;

import com.llamalad7.mixinextras.MixinExtrasBootstrap;

public final class ForgeMixinPlugin extends ParticleDrawingMixinPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        super.onLoad(mixinPackage);
        // Forge 49.0.2 can miss the nested JAR's MixinConfigs manifest. Bootstrap
        // before applying @Local and @WrapOperation, also when loaded from a directory.
        MixinExtrasBootstrap.init();
    }
}
