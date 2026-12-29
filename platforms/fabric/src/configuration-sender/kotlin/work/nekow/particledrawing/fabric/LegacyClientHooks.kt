package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import work.nekow.particledrawing.mixin.fabric.ConfigurationSenderAccessor

// 这一版的 Fabric API 只通过响应发送器公开当前配置连接。
internal fun legacyConfigurationConnection(context: ClientConfigurationNetworking.Context) =
    (context.responseSender() as ConfigurationSenderAccessor).pdrawGetConnection()
