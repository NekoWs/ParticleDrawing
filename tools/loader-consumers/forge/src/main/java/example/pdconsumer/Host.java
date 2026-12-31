package example.pdconsumer;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.common.Mod;

@Mod("pdconsumer")
public final class Host {
    public Host() {
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event) -> Probe.run(event.getServer()));
    }
}
