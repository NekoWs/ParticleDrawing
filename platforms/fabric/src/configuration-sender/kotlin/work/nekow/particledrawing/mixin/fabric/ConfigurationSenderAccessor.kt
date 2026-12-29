package work.nekow.particledrawing.mixin.fabric

import net.fabricmc.fabric.impl.networking.AbstractChanneledNetworkAddon
import net.minecraft.network.Connection
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(AbstractChanneledNetworkAddon::class, remap = false)
interface ConfigurationSenderAccessor {
    @Accessor("connection")
    fun pdrawGetConnection(): Connection
}
