package work.nekow.pdconsumer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import work.nekow.particledrawing.api.ParticleGroup;
import work.nekow.particledrawing.api.ParticleManager;

@Mod("pdconsumer")
public final class Host {
    public Host() {
        NeoForge.EVENT_BUS.addListener(this::start);
    }

    private void start(ServerStartedEvent event) {
        var server = event.getServer();
        String mode = System.getProperty("pd.consumer.mode");
        if (mode == null || !server.isDedicatedServer()) return;
        try {
            boolean embedded = !mode.equals("standalone");
            var mods = LoadingModList.get();
            var host = mods.getModFileById("pdconsumer").getFile();
            var pd = mods.getModFileById("particledrawing").getFile();
            var parent = pd.getDiscoveryAttributes().parent();
            boolean origin = mode.equals("pair") ? parent == host || parent == mods.getModFileById("pdpeer").getFile()
                                                 : parent == (embedded ? host : null);
            if (!Files.isRegularFile(host.getFilePath()) || !origin) {
                throw new AssertionError("Unexpected PD origin in " + mode + ": " + pd.getDiscoveryAttributes());
            }
            var commands = server.getCommands().getDispatcher().getRoot();
            if ((commands.getChild("pdraw") != null) == embedded) throw new AssertionError("Wrong command mode: " + mode);
            var level = server.overworld();
            if (mode.equals("pair")) {
                var id = UUID.fromString(System.clearProperty("pd.consumer.group"));
                verifyRing(ParticleManager.of(level).getGroup(id));
            }
            verifyRing(RingEffect.drawRing(level, Vec3.ZERO));
            verifyRing(SharedKt.drawRing(level, Vec3.ZERO));
            var burst = RecipeRing.burst(level, Vec3.ZERO);
            if (!burst.isActive() || burst.isContinuouslyEmitting()) throw new AssertionError("Expected a burst");
            burst.remove();
            if (burst.isActive()) throw new AssertionError("Burst not removed");
            Files.writeString(Path.of(System.getProperty("pd.consumer.result")), "PASS " + mode);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } finally {
            server.halt(false);
        }
    }

    private static void verifyRing(ParticleGroup ring) {
        if (ring.size() != 32) throw new AssertionError("Expected 32 ring particles");
        ring.remove();
        if (ring.size() != 0) throw new AssertionError("Ring not removed");
    }
}
