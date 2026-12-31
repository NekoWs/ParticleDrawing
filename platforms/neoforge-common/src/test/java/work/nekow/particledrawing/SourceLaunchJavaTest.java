package work.nekow.particledrawing;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.junit.Test;
import work.nekow.particledrawing.api.*;
import work.nekow.particledrawing.math.Vec3;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class SourceLaunchJavaTest {
    @Test
    public void modesAndRegionFactories() {
        assertEquals(SourceLaunch.Cadence.START, SourceLaunch.automatic().getCadence());
        assertEquals(SourceLaunch.Authority.SERVER, SourceLaunch.synced().getAuthority());
        var plan = SourceLaunch.using(ParticleRecipeMode.GPU, SourceLaunch.Cadence.BURST);
        assertEquals(ParticleRecipeMode.GPU, plan.getMode());
        var shape = ParticleRegion.sphere(new Vec3(0, 0, 0), 4);
        var kick = new RegionKick(shape, RegionVector.outward(0.8), RegionWeight.smooth(0.6));
        var lift = new RegionAction.Advect(RegionVector.fixed(new Vec3(0, 0.03, 0)));
        var field = RegionField.builder(kick.getRegion(), lift).duration(20).fade(RegionFade.LINEAR).build();
        assertEquals(20, field.getDurationTicks());
        assertEquals(shape, field.getRegion());
    }

    public static RegionBinding local(Level level, ParticleRecipe recipe, RecipeAnchor anchor, RegionTracker tracker) {
        var plan = SourceLaunch.using(ParticleRecipeMode.INSTANCED);
        ClientSources.checkLaunch(level, recipe, anchor, plan);
        var source = ClientSources.launch(level, recipe, anchor, plan);
        var cloud = ClientSources.select(level, List.of(source)).world();
        cloud.once(ParticleRegion.sphere(anchor.getPosition(), 4), RegionVector.outward(0.8), RegionWeight.smooth(0.6));
        var box = ParticleRegion.box(new Vec3(-0.3, 0, -0.3), new Vec3(0.3, 1.8, 0.3));
        return cloud.bind(RegionField.builder(box, new RegionAction.KeepOutside()).breakDistance(5).build(), tracker);
    }

    public static ParticleSourceHandle synced(ServerLevel level, ParticleRecipe recipe, RecipeAnchor anchor) {
        var plan = SourceLaunch.synced();
        ParticleSources.checkLaunch(level, recipe, anchor, plan);
        return ParticleSources.launch(level, recipe, anchor, plan);
    }
}
