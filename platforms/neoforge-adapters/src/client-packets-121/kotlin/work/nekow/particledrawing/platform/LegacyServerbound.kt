package work.nekow.particledrawing.platform

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.neoforge.client.network.ClientPacketDistributor

internal fun sendLegacyServerbound(payload: CustomPacketPayload) = ClientPacketDistributor.sendToServer(payload)
