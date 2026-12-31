package frozen;

import java.util.List;
import java.lang.invoke.*;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse;
import work.nekow.particledrawing.api.*;
import work.nekow.particledrawing.math.Vec3;

public class Before {
    public static RecipeSegmentImpulse impulse() {
        var i = new RecipeSegmentImpulse(new Vec3(0,0,0),new Vec3(1,0,0),2,0,0.5,0.75,0.1);
        if (!i.equals(i.copy(i.component1(),i.component2(),i.component3(),i.component4(),
                i.component5(),i.component6(),i.component7()))) throw new AssertionError();
        return i;
    }
    public static ClientSourceHandle local(Level level, ParticleRecipe r, RecipeAnchor at) {
        var h = ClientSources.startInstanced(level,r,at);
        ClientSources.impulse(level,List.of(h,h),impulse());
        return h.impulse(impulse());
    }
    public static ParticleSourceHandle shared(ServerLevel level, ParticleRecipe r, RecipeAnchor at) {
        var h = ParticleSources.startInstanced(level,r,at);
        ParticleSources.impulse(level,List.of(h,h),impulse());
        return h.impulse(impulse());
    }
    public static ParticleGroup exit(ParticleGroup g, Time time) {
        return g.pulse(1.2f,5,-1).shrinkAndRemove(time);
    }
    public static void main(String[] args) throws Throwable {
        if (!impulse().equals(BeforeKt.impulse())) throw new AssertionError();
        var lookup = MethodHandles.publicLookup();
        for (boolean client : new boolean[]{true,false}) {
            Class<?> owner = client ? ClientSources.class : ParticleSources.class;
            Class<?> level = client ? Level.class : ServerLevel.class;
            Class<?> handle = client ? ClientSourceHandle.class : ParticleSourceHandle.class;
            lookup.findStatic(owner,"impulse",MethodType.methodType(void.class,level,java.util.Collection.class,RecipeSegmentImpulse.class));
            lookup.findVirtual(handle,"impulse",MethodType.methodType(handle,RecipeSegmentImpulse.class));
            lookup.findStatic(owner,"startInstanced",MethodType.methodType(handle,level,ParticleRecipe.class,RecipeAnchor.class));
        }
        lookup.findVirtual(ParticleGroup.class,"shrinkAndRemove",MethodType.methodType(ParticleGroup.class,Time.class));
        System.out.println("Legacy JVM: Java/Kotlin constructors, components, copy/default, static and fluent entry descriptors OK");
    }
}
