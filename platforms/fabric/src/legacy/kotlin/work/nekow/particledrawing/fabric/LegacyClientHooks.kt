package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import work.nekow.particledrawing.mixin.fabric.ClientConnectionAccessor

internal fun legacyConfigurationConnection(context: ClientConfigurationNetworking.Context) =
    (context.networkHandler() as ClientConnectionAccessor).pdrawGetConnection()
