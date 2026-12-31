package work.nekow.pdpeer;

import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import work.nekow.particledrawing.api.Draw;
import work.nekow.particledrawing.api.ParticleManager;

@Mod("pdpeer")
public final class Peer {
    public Peer() {
        NeoForge.EVENT_BUS.addListener((ServerStartingEvent event) -> {
            var manager = ParticleManager.of(event.getServer().overworld());
            var ring = Draw.circle(manager, Vec3.ZERO, 1.5, 32);
            System.setProperty("pd.consumer.group", ring.getId().toString());
        });
    }
}
