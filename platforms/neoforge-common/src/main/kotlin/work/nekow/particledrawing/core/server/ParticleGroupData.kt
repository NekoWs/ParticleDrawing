package work.nekow.particledrawing.core.server

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleGroup
import java.util.Collections
import java.util.Spliterator
import java.util.UUID

/**
 * 粒子组数据，管理组成员列表和轴心。
 *
 * @param id 组唯一标识符
 * @param pivot 组轴心坐标
 */
@Suppress("unused")
class ParticleGroupData(
    val id: UUID,
    private var pivot: Vec3
) {

    private val members = LinkedHashSet<UUID>()
    private var orderedSnapshot: List<UUID>? = null
    private fun snapshot(): List<UUID> = synchronized(members) {
        orderedSnapshot ?: Collections.unmodifiableList(ArrayList(members)).also { orderedSnapshot = it }
    }

    // 保留已发出的只读视图。一次遍历固定成员顺序，连续增删只在下次遍历时合并生成快照。
    private val memberIds: List<UUID> = Collections.unmodifiableList(object : AbstractList<UUID>(), RandomAccess {
        override val size: Int get() = synchronized(members) { members.size }
        override fun contains(element: UUID): Boolean = synchronized(members) { members.contains(element) }
        override fun get(index: Int): UUID = snapshot()[index]
        override fun iterator(): Iterator<UUID> = snapshot().iterator()
        override fun listIterator(): ListIterator<UUID> = snapshot().listIterator()
        override fun listIterator(index: Int): ListIterator<UUID> = snapshot().listIterator(index)
        override fun spliterator(): Spliterator<UUID> = snapshot().spliterator()
        override fun subList(fromIndex: Int, toIndex: Int): List<UUID> = snapshot().subList(fromIndex, toIndex)
        override fun indexOf(element: UUID): Int = snapshot().indexOf(element)
        override fun lastIndexOf(element: UUID): Int = snapshot().lastIndexOf(element)
    })
    internal var handle: ParticleGroup? = null
    internal val budget get() = handle?.manager?.budget

    fun memberIds(): List<UUID> = memberIds
    internal fun memberSnapshot(): List<UUID> = snapshot()
    fun size(): Int = memberIds.size
    fun pivot(): Vec3 = pivot

    fun setPivot(pivot: Vec3) {
        this.pivot = pivot
    }

    fun addMember(particleId: UUID) {
        synchronized(members) {
            if (members.add(particleId)) orderedSnapshot = null
        }
    }

    fun removeMember(particleId: UUID) {
        synchronized(members) {
            if (members.remove(particleId)) orderedSnapshot = null
        }
    }

    fun addMembers(ids: Collection<UUID>) {
        for (id in ids) {
            addMember(id)
        }
    }

    fun isEmpty(): Boolean = memberIds.isEmpty()

    companion object {
        fun create(id: UUID, pivot: Vec3): ParticleGroupData {
            return ParticleGroupData(id, pivot)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParticleGroupData) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "ParticleGroupData{$id members=${memberIds.size}}"
}
