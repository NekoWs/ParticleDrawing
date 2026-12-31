package work.nekow.particledrawing;

import org.junit.Test;
import work.nekow.particledrawing.api.ParticleRecipe;
import work.nekow.particledrawing.api.ParticleSampling;
import work.nekow.particledrawing.api.ParticleStyle;
import work.nekow.particledrawing.api.ParticleVisual;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class ParticleRecipeBuilderJavaTest {
    @Test
    public void ringAndIndependentVariant() {
        ParticleRecipe.Builder builder = ParticleRecipe.builder()
            .samples(ParticleSampling.count(32))
            .rate(32).lifetime(30)
            .birth("pos", "vec3(cos(2*PI*i/n),0,sin(2*PI*i/n))")
            .birth("velocity.y", "0.04")
            .visual(new ParticleVisual().style(ParticleStyle.SOFT_DOT).anisoWorld(0.12f, 0.12f));
        ParticleRecipe ring = builder.build();
        ParticleRecipe variant = builder.lifetime(15)
            .variable("lift", 0.2)
            .birth(Map.of("velocity.y", "lift"))
            .build();

        assertEquals(32, ring.getSeeds().size());
        assertEquals(32, ring.getRate());
        assertEquals(30, ring.getLifetime());
        assertEquals(List.of("pos", "velocity.y"), List.copyOf(ring.getBirth().keySet()));
        assertEquals("0.04", ring.getBirth().get("velocity.y"));
        assertEquals(Map.of(), ring.getVariables());
        assertEquals(15, variant.getLifetime());
        assertEquals(Map.of("velocity.y", "lift"), variant.getBirth());
        assertEquals(Map.of("lift", 0.2), variant.getVariables());
    }
}
