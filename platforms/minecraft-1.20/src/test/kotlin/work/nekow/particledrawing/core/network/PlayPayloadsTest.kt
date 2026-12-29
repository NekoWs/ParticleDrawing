package work.nekow.particledrawing.core.network

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlayPayloadsTest {
    @Test
    fun directionTablesHaveDistinctWireIndicesAndConfigurationRoutes() {
        val clients = PlayPayloads.clientRoutes
        val servers = PlayPayloads.serverRoutes
        assertEquals(clients.indices.toList(), clients.map { it.index })
        assertEquals(servers.indices.toList(), servers.map { it.index })
        assertTrue(clients.all { it.clientbound })
        assertTrue(servers.none { it.clientbound })
        val fragment = FragmentedPayloads.Fragment.TYPE.id()
        assertEquals(
            listOf(EffectRequestPayload.TYPE.id(), ProgramCompletePayload.TYPE.id(),
                ParticleExitCompletePayload.TYPE.id(), fragment),
            servers.map { it.id },
        )
        assertEquals(listOf(fragment), servers.filter { it.configuration }.map { it.id })
        assertEquals(
            listOf(AnimationSyncBeginPayload.TYPE.id(), AnimationSyncFilePayload.TYPE.id(), AnimationSyncDonePayload.TYPE.id()),
            clients.filter { it.configuration }.map { it.id },
        )
        assertEquals(fragment, clients.last().id)
        assertFailsWith<IllegalArgumentException> { PlayPayloads.route(ProgramCompletePayload.TYPE.id(), true) }
        assertFailsWith<IllegalArgumentException> { PlayPayloads.route(AnimationSyncBeginPayload.TYPE.id(), false) }
    }

    @Test
    fun rejectsWrongTypesAndTrailingBytes() = withBuffer { buffer ->
        val completed = ProgramCompletePayload(UUID(1, 2))
        val server = PlayPayloads.route(completed.type().id(), false)
        assertFailsWith<IllegalArgumentException> { server.write(buffer, AnimationSyncBeginPayload) }
        server.write(buffer, completed)
        assertEquals(completed, server.read(buffer))
        server.write(buffer, completed)
        buffer.writeByte(1)
        assertFailsWith<IllegalArgumentException> { server.read(buffer) }
        buffer.clear()
        val client = PlayPayloads.route(AnimationSyncBeginPayload.TYPE.id(), true)
        client.write(buffer, AnimationSyncBeginPayload)
        assertSame(AnimationSyncBeginPayload, client.read(buffer))
    }

    @Test
    fun smallAndLargeManifestsUseTheSameBoundedTransport() {
        val route = PlayPayloads.route(FragmentedPayloads.Fragment.TYPE.id(), false)
        for (count in listOf(0, 1, 2000)) withBuffer { full ->
            val request = AnimationSyncRequestPayload((0 until count).associate { "file-$it.pdrawc" to "a".repeat(40) })
            assertEquals(route.id, FragmentedPayloads.channel(request).id())
            var fragments = 0
            FragmentedPayloads.send(request) { packet ->
                withBuffer { wire ->
                    route.write(wire, packet)
                    assertTrue(wire.readableBytes() < 32 * 1024)
                    val chunk = route.read(wire) as FragmentedPayloads.Fragment
                    assertEquals(request.type().id(), chunk.id)
                    assertEquals(full.writerIndex(), chunk.offset)
                    assertContentEquals((packet as FragmentedPayloads.Fragment).data, chunk.data)
                    full.writeBytes(chunk.data)
                    assertTrue(full.writerIndex() <= chunk.total)
                    fragments++
                }
            }
            if (count < 2) assertEquals(1, fragments) else assertTrue(fragments > 1)
            assertEquals(request, AnimationSyncRequestPayload.STREAM_CODEC.decode(full))
            assertFalse(full.isReadable)
        }
    }

    @Test
    fun rejectsTruncatedAndOutOfRangeFragments() {
        val id = AnimationSyncRequestPayload.TYPE.id()
        for ((offset, total) in listOf(0 to 2, 2 to 1, -1 to 1, 0 to Int.MAX_VALUE)) withBuffer { buffer ->
            val codec = FragmentedPayloads.Fragment.CODEC
            codec.encode(buffer, FragmentedPayloads.Fragment(id, offset, total, byteArrayOf(42)))
            assertFailsWith<IllegalArgumentException> { codec.decode(buffer) }
        }
    }

    private inline fun withBuffer(action: (FriendlyByteBuf) -> Unit) {
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            action(buffer)
        } finally {
            buffer.release()
        }
    }
}
