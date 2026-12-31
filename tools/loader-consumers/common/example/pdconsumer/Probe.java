package example.pdconsumer;

import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;
import work.nekow.particledrawing.api.Draw;
import work.nekow.particledrawing.api.ParticleManager;

final class Probe {
    private static final String HOST = "pdconsumer";
    private static final String HANDOFF = "pd.consumer.handoff";

    static void run(MinecraftServer server) {
        if (server.getCommands().getDispatcher().getRoot().getChild("pdraw") != null) {
            throw new AssertionError("Embedded PD unexpectedly registered /pdraw");
        }
        var manager = ParticleManager.of(server.overworld());
        var ring = Draw.circle(manager, Vec3.ZERO, 1.5, 32);
        if (ring.size() != 32) throw new AssertionError("Expected 32 particles");

        // Exchange only a UUID, never a PD object. Both mods must see the same live store.
        if (Boolean.getBoolean("pd.consumer.pair")) {
            String previous = System.clearProperty(HANDOFF);
            if (previous == null) {
                ring.destroyAfter(80);
                System.setProperty(HANDOFF, HOST + ":" + ring.getId());
                System.out.println("[PD-CONSUMER] READY " + HOST);
                return;
            }
            String[] parts = previous.split(":", 2);
            var other = manager.getGroup(UUID.fromString(parts[1]));
            if (HOST.equals(parts[0]) || other == null || other.size() != 32) {
                throw new AssertionError("PD store not shared: " + previous);
            }
            other.remove();
            if (other.size() != 0) throw new AssertionError("Peer ring not removed");
        }
        ring.remove();
        if (ring.size() != 0) throw new AssertionError("Ring not removed");
        System.out.println("[PD-CONSUMER] PASS " + (Boolean.getBoolean("pd.consumer.pair") ? "pair " : "") + HOST);
    }
}
