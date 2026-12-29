package work.nekow.particledrawing.platform

import net.neoforged.neoforge.client.event.RenderFrameEvent

internal fun framePartialTick(event: RenderFrameEvent.Pre) = event.partialTick.getGameTimeDeltaPartialTick(false)
