package work.nekow.particledrawing.platform

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.neoforge.network.PacketDistributor

internal fun sendLegacyServerbound(payload: CustomPacketPayload) = PacketDistributor.sendToServer(payload)
