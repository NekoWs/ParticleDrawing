@file:Suppress("DEPRECATION")

package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.core.network.ParticleRecipeImpulsePayload
import work.nekow.particledrawing.math.Vec3
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.test.*

class SegmentWireCompatibilityTest {
    private val legacy = ParticleRecipeImpulsePayload.CODEC

    @Test fun protocol67LayoutIsStable() {
        for (n in listOf(1, 4096)) {
            val ids = List(n) { UUID(it.toLong(), -it.toLong()) }
            val args = doubleArrayOf(-1.0,2.0,3.0,4.0,5.0,6.0,8.0,7.0,9.0,10.0,11.0)
            val op = RecipeSegmentImpulse(Vec3(-1.0,2.0,3.0), Vec3(4.0,5.0,6.0), 8.0,7.0,9.0,10.0,11.0)
            val expected = ByteBuffer.allocate((if (n == 1) 1 else 2) + 16 * n + 88)
            if (n == 1) expected.put(1) else expected.put(0x80.toByte()).put(0x20)
            for (id in ids) expected.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
            args.forEach { expected.putDouble(it) }
            val payload = ParticleRecipeImpulsePayload(ids, op)
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            try {
                legacy.encode(buffer, payload)
                assertContentEquals(expected.array(), ByteArray(buffer.readableBytes()).also { buffer.getBytes(0, it) })
                assertEquals(payload, legacy.decode(buffer))
                assertEquals(0, buffer.readableBytes())
            } finally { buffer.release() }
        }
    }

    @Test fun rejectsBadLengthsBeforeReadingIdsAndInvalidComponentsAfterThem() {
        for (n in listOf(-1,0,4097,1)) {
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            try {
                buffer.writeVarInt(n)
                if (n == 1) {
                    buffer.writeUUID(UUID(0,0))
                    repeat(11) { buffer.writeDouble(if (it == 6) Double.NaN else 0.0) }
                }
                assertFailsWith<IllegalArgumentException> { legacy.decode(buffer) }
            } finally { buffer.release() }
        }
    }
}
