package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.server.ParticleGroupData
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleGroupDataTest {
    private fun group() = ParticleGroupData.create(UUID.randomUUID(), Vec3.ZERO)

    @Test
    fun `member view is live ordered and read only`() {
        val group = group()
        val view = group.memberIds()
        val a = UUID(0, 1)
        val b = UUID(0, 2)
        val c = UUID(0, 3)
        group.addMembers(listOf(a, b, a, c))
        group.addMember(b)
        assertEquals(listOf(a, b, c), view)
        assertEquals(b, view[1])
        assertEquals(3, group.size())
        assertTrue(view.containsAll(listOf(a, c)))
        group.removeMember(a)
        group.removeMember(a)
        assertFalse(view.contains(a))
        group.addMember(a)
        assertEquals(listOf(b, c, a), view)
        assertFailsWith<UnsupportedOperationException> { (view as MutableList<UUID>).add(b) }
        assertFailsWith<UnsupportedOperationException> {
            val iterator = view.iterator() as MutableIterator<UUID>
            iterator.next()
            iterator.remove()
        }
        assertEquals(listOf(b, c, a), view)
    }

    @Test
    fun `old iterators retain their ordered snapshot`() {
        val group = group()
        val a = UUID(0, 1)
        val b = UUID(0, 2)
        val c = UUID(0, 3)
        group.addMembers(listOf(a, b))
        val view = group.memberIds()
        val forward = view.iterator()
        val backward = view.listIterator(2)
        val spliterator = view.spliterator()
        val slice = view.subList(1, 2).iterator()
        assertEquals(a, forward.next())
        group.removeMember(b)
        group.addMember(c)
        assertEquals(b, forward.next())
        assertEquals(b, slice.next())
        assertFalse(forward.hasNext())
        assertEquals(b, backward.previous())
        assertEquals(a, backward.previous())
        val traversed = mutableListOf<UUID>()
        spliterator.forEachRemaining { traversed.add(it) }
        assertEquals(listOf(a, b), traversed)
        assertEquals(listOf(a, c), view)
    }

    @Test
    fun `large group supports repeated additions and removals`() {
        val group = group()
        val view = group.memberIds()
        val ids = List(8192) { UUID(0, it.toLong()) }
        repeat(3) {
            ids.forEachIndexed { index, id ->
                group.addMember(id)
                group.addMember(id)
                assertEquals(index + 1, view.size)
                assertTrue(view.contains(id))
            }
            assertEquals(ids, view)
            assertEquals(ids.last(), view[8191])
            val snapshot = view.iterator()
            ids.forEachIndexed { index, id ->
                group.removeMember(id)
                group.removeMember(id)
                assertEquals(ids.size - index - 1, view.size)
                assertEquals(id, snapshot.next())
            }
            assertTrue(group.isEmpty())
            assertFalse(snapshot.hasNext())
        }
    }
}
