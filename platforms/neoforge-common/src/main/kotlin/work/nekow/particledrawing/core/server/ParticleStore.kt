package work.nekow.particledrawing.core.server

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleBudgetSnapshot
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 绘制所属关卡的成员、待出生任务和预算。客户端与服务端分别持有，彼此不查全局表。 */
internal class ParticleStore(
    private val tasks: ParticleTasks,
    private val isShrinking: (UUID) -> Boolean,
    private val remainingCapacity: (Int) -> Int,
) {
    val particles: MutableMap<UUID, ParticleData> = ConcurrentHashMap()
    val groups: MutableMap<UUID, ParticleGroupData> = ConcurrentHashMap()

    /** 延迟生成、尚未落到 [particles] 的成员 → 已通过 `ParticleGroup.add` 指定的组。 */
    val pendingGroups: MutableMap<UUID, UUID> = ConcurrentHashMap()
    private val drawReservations = hashMapOf<UUID, Int>()
    var reservedDrawCount = 0
        private set
    private val budgets = hashMapOf<String, NamespaceBudget>()

    fun budget(namespace: String, limits: ParticleBudget): NamespaceBudget {
        val current = budgets.getOrPut(namespace) {
            ParticleBudget.validateNamespace(namespace)
            NamespaceBudget(namespace, limits)
        }
        requireLocalized(current.limits == limits) { translation("error.manager.budget_conflict", namespace) }
        return current
    }

    fun budgetSnapshot(budget: NamespaceBudget): ParticleBudgetSnapshot {
        var reserved = 0
        for ((groupId, count) in drawReservations) {
            if (groups[groupId]?.budget === budget) reserved += count
        }
        return budget.snapshot(reserved)
    }

    fun requireOwner(groupId: UUID, budget: NamespaceBudget?) {
        val group = groups[groupId]
        requireLocalized(group != null) { translation("error.group.not_found", groupId) }
        requireLocalized(group.budget === budget) { translation("error.manager.group_namespace") }
    }

    fun availableDrawCapacity(replacing: UUID?, budget: NamespaceBudget? = null): Int {
        val freed = replacing?.let { id ->
            val group = groups[id] ?: return@let 0
            requireOwner(id, budget)
            group.memberIds().count { particles.containsKey(it) } + (drawReservations[id] ?: 0)
        } ?: 0
        val global = remainingCapacity(particles.size) - reservedDrawCount
        return minOf(global, budget?.available ?: Int.MAX_VALUE) + freed
    }

    fun reserveDraw(groupId: UUID, count: Int) {
        groups[groupId]?.budget?.occupy(count)
        drawReservations[groupId] = (drawReservations[groupId] ?: 0) + count
        reservedDrawCount += count
    }

    fun claimDraw(groupId: UUID): Boolean {
        val remaining = drawReservations[groupId] ?: return false
        if (remaining == 1) drawReservations.remove(groupId) else drawReservations[groupId] = remaining - 1
        reservedDrawCount--
        groups[groupId]?.budget?.release()
        return true
    }

    fun pendingDrawCount(groupId: UUID) = drawReservations[groupId] ?: 0

    fun getParticle(id: UUID) = particles[id]

    fun getGroup(id: UUID) = groups[id]

    fun createGroup(id: UUID, pivot: Vec3): ParticleGroupData =
        ParticleGroupData.create(id, pivot).also { groups[id] = it }

    fun add(data: ParticleData, budget: NamespaceBudget?) {
        data.budget = budget
        budget?.occupy()
        particles[data.id] = data
        data.groupId?.let { groups[it]?.addMember(data.id) }
    }

    fun removeGroup(id: UUID): ParticleGroupData? {
        val group = groups.remove(id) ?: return null
        group.handle?.releaseReplay()
        val reserved = drawReservations.remove(id) ?: 0
        reservedDrawCount -= reserved
        group.budget?.release(reserved)
        return group
    }

    fun readyToPrune(group: ParticleGroupData): Boolean =
        group.isEmpty() && group.id !in drawReservations && (group.handle?.ticksUntilDrawReady() ?: 0L) <= 0L

    fun clear() {
        particles.clear()
        for (budget in budgets.values) budget.clearParticles()
        tasks.cancelOwned(pendingGroups.keys)
        tasks.cancelOwned(groups.keys)
        for (group in groups.values) group.handle?.releaseReplay()
        groups.clear()
        drawReservations.clear()
        reservedDrawCount = 0
        pendingGroups.clear()
    }

    fun cancelPending(particleId: UUID) {
        val groupId = pendingGroups.remove(particleId) ?: return
        groups[groupId]?.removeMember(particleId)
    }

    fun associatePending(particleId: UUID, groupId: UUID, budget: NamespaceBudget?) {
        requireOwner(groupId, budget)
        val oldGroupId = pendingGroups[particleId]
        if (oldGroupId == groupId) return
        checkGroupTransfer(oldGroupId, groupId)
        if (oldGroupId != null) groups[oldGroupId]?.removeMember(particleId)
        pendingGroups[particleId] = groupId
        groups[groupId]?.addMember(particleId)
    }

    private fun checkGroupTransfer(from: UUID?, to: UUID) {
        checkLocalized(!isShrinking(to) && (from == null || !isShrinking(from))) {
            translation("error.exit.shrinking")
        }
    }

    fun reassignGroup(particleId: UUID, groupId: UUID): Boolean {
        val data = particles[particleId] ?: return false
        requireOwner(groupId, data.budget)
        val oldGroupId = data.groupId
        if (oldGroupId == groupId) {
            groups[groupId]?.addMember(particleId)
            return false
        }
        checkGroupTransfer(oldGroupId, groupId)
        if (oldGroupId != null) groups[oldGroupId]?.removeMember(particleId)
        data.groupId = groupId
        groups[groupId]?.addMember(particleId)
        return true
    }

    /** 组已移除：丢掉尚未出生成员的预挂关系。 */
    fun clearPendingGroup(groupId: UUID) {
        val pendingIds = pendingGroups.entries.filter { it.value == groupId }.map { it.key }
        pendingGroups.entries.removeIf { it.value == groupId }
        if (pendingIds.isNotEmpty()) {
            // 已排程的延迟出生任务必须一起撤销，否则到点仍会生出没有组归属的粒子。
            tasks.cancelOwned(pendingIds.toHashSet())
            val group = groups[groupId]
            if (group != null) pendingIds.forEach { group.removeMember(it) }
        }
    }
}
