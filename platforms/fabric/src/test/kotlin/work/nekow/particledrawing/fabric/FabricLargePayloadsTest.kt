package work.nekow.particledrawing.fabric

import io.netty.buffer.Unpooled
import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.PacketFlow
import work.nekow.particledrawing.core.network.AnimationSyncRequestPayload
import work.nekow.particledrawing.core.network.PayloadContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FabricLargePayloadsTest {
    @Test
    fun reassemblesAConfigurationRequestLargerThanOneVanillaPacket() {
        val hashes = (1..2000).associate { "scene/animation-$it.pdrawc" to "a".repeat(40) }
        val context = object : PayloadContext {
            override val connection = Connection(PacketFlow.SERVERBOUND)
            override fun enqueueWork(work: () -> Unit) = work()
        }
        val received = mutableListOf<AnimationSyncRequestPayload>()
        assertTrue(FabricLargePayloads.register(
            AnimationSyncRequestPayload.TYPE, AnimationSyncRequestPayload.STREAM_CODEC, toClient = false,
        ) { packet, _ -> received += packet })

        val request = AnimationSyncRequestPayload(hashes)
        var fragments = 0
        FabricLargePayloads.send(request) { payload ->
            val chunk = payload as FabricLargePayloads.Fragment
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            try {
                FabricLargePayloads.Fragment.CODEC.encode(buffer, chunk)
                assertTrue(buffer.readableBytes() < 32 * 1024)
                FabricLargePayloads.receive(FabricLargePayloads.Fragment.CODEC.decode(buffer), context, toClient = false)
                fragments++
            } finally {
                buffer.release()
            }
        }

        assertTrue(fragments > 1)
        assertEquals(listOf(request), received)
    }
}
