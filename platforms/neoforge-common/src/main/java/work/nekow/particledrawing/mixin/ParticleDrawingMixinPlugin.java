package work.nekow.particledrawing.mixin;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import work.nekow.particledrawing.platform.InstallationMode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

public class ParticleDrawingMixinPlugin implements IMixinConfigPlugin {
    static final String IRIS_API = "net/irisshaders/iris/api/v0/IrisApi.class";
    static final String IRIS_FINAL_PASS = "net/irisshaders/iris/pipeline/FinalPassRenderer.class";

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return switch (mixinClassName) {
            case "work.nekow.particledrawing.mixin.ClientSuggestionProviderMixin",
                 "work.nekow.particledrawing.mixin.CommandSuggestionsMixin" -> InstallationMode.isStandalone();
            case "work.nekow.particledrawing.mixin.BackgroundMouseMixin" ->
                Boolean.getBoolean("pd.backgroundCapture") || "1".equals(System.getenv("PD_HIDDEN_DESKTOP"));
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
    public List<String> getMixins() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = ParticleDrawingMixinPlugin.class.getClassLoader();
        return irisMixins(MixinEnvironment.getCurrentEnvironment().getSide(), loader::getResource);
    }

    static List<String> irisMixins(MixinEnvironment.Side side, Function<String, URL> resource) {
        // Use the same side as the client mixin list. The runtime mod list can still be unavailable here.
        if (side != MixinEnvironment.Side.CLIENT || resource.apply(IRIS_API) == null) return List.of();
        URL target = resource.apply(IRIS_FINAL_PASS);
        if (target == null) return List.of();
        try (var bytes = target.openStream()) {
            var renderer = new ClassNode();
            new ClassReader(bytes).accept(renderer, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            boolean supported = renderer.methods.stream().anyMatch(method ->
                method.name.equals("renderFinalPass") && method.desc.equals("()V"));
            return supported ? List.of("IrisFinalPassMixin") : List.of();
        } catch (IOException error) {
            throw new UncheckedIOException("Could not read Iris final pass bytecode from " + target, error);
        }
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
