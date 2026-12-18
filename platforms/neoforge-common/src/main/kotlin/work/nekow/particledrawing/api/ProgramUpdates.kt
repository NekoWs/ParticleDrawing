package work.nekow.particledrawing.api

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.AnimationProgramCodecs
import work.nekow.particledrawing.core.network.SetProgramVarEasePayload
import work.nekow.particledrawing.core.network.SetProgramVarPayload
import java.util.UUID

/** 组的全量包只保存初始变量。为重新进入视距的玩家保留每个变量最后一条更新。 */
internal class ProgramUpdates {
    private class Update(
        val value: String, val tick: Long, val duration: Int, val easing: EasingType, val from: Double?, val dynamic: Boolean,
    ) {
        fun at(now: Long): Double? {
            val target = value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            val elapsed = (now - tick).coerceAtLeast(0)
            if (elapsed >= duration) return target
            if (from == null) return null
            return (from + (target - from) * easing.evaluate(elapsed.toFloat() / duration)).takeIf { it.isFinite() }
        }
    }

    private val latest = LinkedHashMap<String, Update>()

    private var dynamicNames = 0

    fun checkName(name: String, declarations: Map<String, Double>) {
        if (name !in declarations && name !in latest) {
            AnimationProgramCodecs.checkDeclarations(0, declarations.size + dynamicNames + 1)
        }
    }

    fun clear(name: String) {
        if (latest.remove(name)?.dynamic == true) dynamicNames--
    }

    fun record(name: String, value: String, tick: Long, initial: Double?, duration: Int = 0, easing: EasingType = EasingType.LINEAR) {
        // 最后写入的变量排在最后，使引用其他变量的公式按更新顺序重算。
        val previous = latest.remove(name)
        if (latest.size >= AnimationProgramCodecs.MAX_VARS) return
        val from = if (duration == 0) null else if (previous != null) previous.at(tick) else initial
        val dynamic = previous?.dynamic ?: (initial == null)
        if (dynamic && previous == null) dynamicNames++
        latest[name] = Update(value, tick, duration, easing, from, dynamic)
    }

    fun replay(id: UUID, now: Long, send: (CustomPacketPayload) -> Unit) {
        for ((name, update) in latest) {
            val remaining = update.duration - (now - update.tick).coerceAtLeast(0)
            if (remaining > 0) {
                update.at(now)?.let { send(SetProgramVarPayload(id, name, numberLiteral(it))) }
                send(SetProgramVarEasePayload(id, name, update.value, (remaining * 50L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), update.easing))
            } else {
                send(SetProgramVarPayload(id, name, update.value))
            }
        }
    }
}
