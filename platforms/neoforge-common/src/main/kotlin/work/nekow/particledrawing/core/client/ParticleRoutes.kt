package work.nekow.particledrawing.core.client

import java.util.IdentityHashMap
import java.util.UUID

/** 原因标识用于日志和本地查询，和枚举顺序无关。 */
internal enum class RouteCause(val key: String, val field: String) {
    DIRECT("direct", "motion"),
    STANDARD("standard", "mode"),
    SMALL("small", "count"),
    LEGACY("legacy", "forceLegacyPipelines"),
    REPLACEMENT("replacement", "replace"),
    CAPACITY("capacity", "maxRenderParticles"),
    ANCHOR("anchor", "anchor"),
    FRAME("frame", "frame"),
    DEPENDENCY("dependency", "motion"),
    STREAM("stream", "rate"),
    GEOMETRY("geometry", "look"),
    APPEARANCE("appearance", "look"),
    POSITION("position", "pos"),
    MEMBERS("members", "members"),
    ALPHA("alpha", "color.a"),
    SHADING("shading", "glow"),
    LIGHT("light", "light"),
    PINNED("pinned", "UUID"),
    INTERPOLATION("interpolation", "color.a"),
    REJOIN("rejoin", "look"),
    DELETED("deleted", "members"),
    SERIAL("serial", "motionWhere"),
    PARALLEL("parallel", "motion"),
    RESET("reset", "motionWhere"),
    CULLED("culled", "camera"),
    LOD("lod", "particleLodDistance"),
    VISIBLE("visible", "camera"),
    RELEASED("released", "source"),
}

internal enum class RouteAction {
    START, OBSERVE, TICK, EDIT, REMOVE, REPLACE, MOTION, RESET, UPDATE, UUID_WRITE, ANCHOR, LEGACY, DRAW, STOP
}

/** 只保留数值和来源 ID，历史不会持有世界、成员或 GPU 资源。 */
internal data class RouteEvent(
    val id: UUID, val tick: Long, val action: RouteAction, val cause: RouteCause, val affected: Int,
    val direct: Int, val bridged: Int, val lanes: Int, val submitted: Int, val initial: Boolean,
) {
    val active get() = direct + bridged
}

/** 仅诊断开启时存在。来源计数不包括尾迹、子发射和其他系统的预留量。 */
internal class SourceRoute(val id: UUID, val local: Boolean, val instanced: Boolean) {
    var direct = 0
    var bridged = 0
    var lanes = 1
    var cause = RouteCause.DIRECT
    var latest: RouteEvent? = null
    var sampledAt = -1L
    var submitted = -1
    var culled = 0
    var lod = 0
    var priorVisibility: RouteCause? = null
    var override = false
    // 每名例外成员只按当前主要限制计一次。避免混合来源被第一名成员的原因覆盖。
    private val breakdown = IntArray(RouteCause.entries.size)
    private val pending = IntArray(breakdown.size)
    fun count(reason: RouteCause) = breakdown[reason.ordinal]
    fun add(reason: RouteCause) { pending[reason.ordinal]++ }
    fun primary(default: RouteCause): RouteCause {
        var primary = default
        for (reason in RouteCause.entries) {
            if (pending[reason.ordinal] > pending[primary.ordinal]) primary = reason
        }
        return primary
    }

    fun updateCounts(report: (RouteCause, Int) -> Unit) {
        for (reason in RouteCause.entries) {
            val i = reason.ordinal
            val delta = pending[i] - breakdown[i]
            breakdown[i] = pending[i]
            pending[i] = 0
            if (delta > 0) report(reason, delta)
        }
    }

    val lastReport = LongArray(RouteCause.entries.size) { Long.MIN_VALUE }
    val active get() = direct + bridged
    val mode get() = when {
        !instanced -> "standard"
        direct == 0 -> "bridge"
        bridged == 0 -> "direct"
        else -> "mixed"
    }
    val visibility get() = when {
        culled > 0 -> RouteCause.CULLED
        lod > 0 -> RouteCause.LOD
        else -> null
    }

    fun forgetDraw() {
        submitted = -1
        sampledAt = -1L
        culled = 0
        lod = 0
    }
}

internal class RouteSession(private val log: ((RouteEvent) -> Unit)? = null) {
    val sources = linkedMapOf<UUID, SourceRoute>()
    val bridges = IdentityHashMap<BridgeParticle, SourceRoute>()
    val recent = ArrayDeque<RouteEvent>()

    var legacy = false
        private set

    fun refresh(legacyFrame: Boolean) {
        if (legacyFrame == legacy) return
        legacy = legacyFrame
        if (legacy) for (s in sources.values) s.forgetDraw()
    }

    private fun record(s: SourceRoute, tick: Long, action: RouteAction, reason: RouteCause, count: Int) {
        val event = RouteEvent(s.id, tick, action, reason, count, s.direct, s.bridged, s.lanes, s.submitted, s.latest == null)
        s.latest = event
        val prior = s.lastReport[reason.ordinal]
        if (prior != Long.MIN_VALUE && tick - prior < 20) {
            // 反复跨界时只替换同来源的最近一条同因记录。当前状态始终以最后一次为准。
            val index = recent.indexOfLast { it.id == s.id && it.cause == reason }
            if (index >= 0) recent.removeAt(index)
        } else {
            s.lastReport[reason.ordinal] = tick
            log?.invoke(event)
        }
        if (recent.size >= 64) recent.removeFirst()
        recent.addLast(event)
    }

    fun observe(
        s: SourceRoute, tick: Long, action: RouteAction, fallback: RouteCause,
        direct: Int, bridged: Int, lanes: Int, override: Boolean,
    ) {
        val cause = s.primary(fallback)
        val first = s.latest == null
        val oldBridges = s.bridged
        val oldActive = s.active
        val oldCause = s.cause
        val oldLanes = s.lanes
        val oldOverride = s.override
        if (s.direct != direct || oldBridges != bridged || oldCause != cause) s.forgetDraw()
        s.direct = direct
        s.bridged = bridged
        s.cause = cause
        s.lanes = lanes
        s.override = override
        if (!first && (oldLanes != lanes || oldOverride != override)) {
            when {
                override && lanes == 1 -> record(s, tick, action, RouteCause.SERIAL, s.active)
                lanes > 1 -> record(s, tick, action, RouteCause.PARALLEL, s.active)
                oldOverride -> record(s, tick, action, RouteCause.RESET, s.active)
            }
        }
        var reported = false
        s.updateCounts { reason, delta ->
            s.forgetDraw()
            record(s, tick, action, reason, delta)
            reported = true
        }
        when {
            first && !reported -> record(s, tick, action, cause, if (bridged > 0) bridged else direct)
            (action == RouteAction.REMOVE || action == RouteAction.REPLACE) && oldActive > s.active ->
                record(s, tick, action, RouteCause.DELETED, oldActive - s.active)
            oldBridges > bridged && s.active == oldActive && direct > 0 ->
                record(s, tick, action, RouteCause.REJOIN, oldBridges - bridged)
            !reported && oldCause != cause ->
                record(s, tick, action, cause, if (bridged > oldBridges) bridged - oldBridges else bridged)
        }
    }

    fun beginDraw(tick: Long) {
        for (s in sources.values) {
            s.forgetDraw()
            if (!s.instanced || legacy) continue
            s.submitted = 0
            s.sampledAt = tick
        }
    }

    fun finishDraw() {
        for (s in sources.values) {
            if (s.submitted < 0 || s.visibility == s.priorVisibility) continue
            val reason = s.visibility ?: RouteCause.VISIBLE
            s.priorVisibility = s.visibility
            record(s, s.sampledAt, RouteAction.DRAW, reason, when (reason) {
                RouteCause.CULLED -> s.culled
                RouteCause.LOD -> s.lod
                else -> s.submitted
            })
        }
    }

    fun release(id: UUID, tick: Long) {
        val state = sources.remove(id) ?: return
        val count = state.active
        state.direct = 0
        state.bridged = 0
        state.forgetDraw()
        record(state, tick, RouteAction.STOP, RouteCause.RELEASED, count)
    }
}

internal object ParticleRoutes {
    var session: RouteSession? = null
        private set

    fun setEnabled(value: Boolean) {
        if (value == (session != null)) return
        session = if (value) RouteSession { event ->
            org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing").info(
                "[PD-routes] source={} tick={} op={} reason={} field={} affected={} active={} direct={} bridged={} lanes={} submitted={}",
                event.id, event.tick, event.action, event.cause.key, event.cause.field, event.affected, event.active,
                event.direct, event.bridged, event.lanes, event.submitted.takeIf { it >= 0 } ?: "-")
        } else null
        ClientParticleEngine.instance()?.recipeInstances?.invalidate()
        ParticleInstanceDraws.invalidate()
        if (value) {
            session?.refresh(ShaderCompat.legacyPipelines())
            ClientParticleSources.observeRoutes()
        }
    }
}
