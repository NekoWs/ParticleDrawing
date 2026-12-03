package work.nekow.particledrawing.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import work.nekow.particledrawing.platform.InstallationMode;

import java.util.List;
import java.util.Set;

public final class ParticleDrawingMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return switch (mixinClassName) {
            case "work.nekow.particledrawing.mixin.ClientSuggestionProviderMixin",
                 "work.nekow.particledrawing.mixin.CommandSuggestionsMixin" -> InstallationMode.isStandalone();
            case "work.nekow.particledrawing.mixin.BackgroundMouseMixin" ->
                Boolean.getBoolean("pd.backgroundCapture") && InstallationMode.isStandalone();
            default -> true;
        };
    }

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
