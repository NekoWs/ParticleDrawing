package work.nekow.particledrawing.fabric

import work.nekow.particledrawing.core.network.FragmentedPayloads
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
    fun reassemblesSingleAndMultiPacketConfigurationRequests() {
        val hashes = (1..2000).associate { "scene/animation-$it.pdrawc" to "a".repeat(40) }
        val context = object : PayloadContext {
            override val connection = Connection(PacketFlow.SERVERBOUND)
            override fun enqueueWork(work: () -> Unit) = work()
        }
        val received = mutableListOf<AnimationSyncRequestPayload>()
        assertTrue(FragmentedPayloads.register(
            AnimationSyncRequestPayload.TYPE, AnimationSyncRequestPayload.STREAM_CODEC, toClient = false,
        ) { packet, _ -> received += packet })

        val small = AnimationSyncRequestPayload(mapOf("a.pdrawc" to "b".repeat(40)))
        FragmentedPayloads.send(small) { payload ->
            val chunk = payload as FragmentedPayloads.Fragment
            assertEquals(0, chunk.offset)
            assertEquals(chunk.total, chunk.data.size)
            FragmentedPayloads.receive(chunk, context, toClient = false)
        }
        assertEquals(listOf(small), received)
        val request = AnimationSyncRequestPayload(hashes)
        var fragments = 0
        FragmentedPayloads.send(request) { payload ->
            val chunk = payload as FragmentedPayloads.Fragment
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            try {
                FragmentedPayloads.Fragment.CODEC.encode(buffer, chunk)
                assertTrue(buffer.readableBytes() < 32 * 1024)
                FragmentedPayloads.receive(FragmentedPayloads.Fragment.CODEC.decode(buffer), context, toClient = false)
                fragments++
            } finally {
                buffer.release()
            }
        }

        assertTrue(fragments > 1)
        assertEquals(listOf(small, request), received)
    }
}
