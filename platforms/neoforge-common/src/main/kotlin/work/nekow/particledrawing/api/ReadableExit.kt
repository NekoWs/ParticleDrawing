package work.nekow.particledrawing.api

import java.util.UUID
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 按客户端当前可见值收束的通道。未选中的通道继续受原动画控制。 */
enum class ExitChannels(internal val size: Boolean, internal val light: Boolean) {
    SIZE_AND_LIGHT(true, true), SIZE(true, false), LIGHT(false, true),
}

/** 普通 resize 按需取得句柄，退场观察只需要不可变的 ID 快照。 */
private class GroupMembers(val ids: List<UUID>, private val manager: ParticleManager) : AbstractList<ParticleHandle>() {
    override val size get() = ids.size
    override fun get(index: Int) = ParticleHandle(ids[index], manager)
}

/** 退场状态，供调试/状态门面使用。 */
enum class ExitState {
    NOT_STARTED,
    RUNNING,
    COMPLETED,
}

/** 粒子尺寸通道。 */
class ParticleSizeExit internal constructor(private val exit: ExitSpec) {

    /**
     * 在 [over] 内把每个成员的片元尺寸缓动到 [value]（编辑器单位；0 = 收束）。
     *
     * 目标在缓动结束时落地；只作用于成员自身，不改变组轴心、速度或位置。
     */
    fun to(value: Double, over: Time, easing: Ease = Ease.LINEAR): ExitSpec {
        exit.checkAvailable()
        requireLocalized(value.isFinite() && value >= 0.0) { translation("error.exit.scale") }
        over.requirePositive(translation("field.exit_time").resolve())
        val ticks = over.requireWholeTicks(translation("field.exit_time").resolve())
        for (handle in exit.handles) {
            handle.resize(value.toFloat(), ticks, easing.toEasingType())
        }
        exit.noteDuration(ticks)
        return exit
    }
}

/**
 * 批量/组退场声明。
 *
 * [particleSize] 调整基础尺寸，可保留成员。[fade] 从选定通道的实际值收束到零，用于整组移除。
 * 两者均保留运动，重定向复用目标令牌。
 */
class ExitSpec internal constructor(
    private val manager: ParticleManager,
    internal val handles: List<ParticleHandle>,
    private val group: ParticleGroup?,
    internal val token: UUID,
) {

    val particleSize: ParticleSizeExit = ParticleSizeExit(this)

    private var maxTicks: Int = 0
    private var removeAfter = false
    private var preserve = false
    private var applied = false
    private var channels = ExitChannels.SIZE_AND_LIGHT
    private var fadeEasing: EasingType? = null
    private var completion: Runnable? = null

    /** 按客户端实际更新步收束。组内后进入视距的成员也要完成；须搭配 [removeWhenComplete]。 */
    @JvmOverloads
    fun fade(channels: ExitChannels, over: Time, easing: Ease = Ease.LINEAR): ExitSpec = apply {
        requireLocalized(group != null && maxTicks == 0 && !applied) { translation("error.exit.fade_group") }
        val field = translation("field.exit_time").resolve()
        val ticks = over.requireWholeTicks(field)
        requireLocalized(ticks > 0) { translation("error.parameter.positive", field) }
        maxTicks = ticks
        this.channels = channels
        fadeEasing = easing.toEasingType()
        preserve = true
    }

    /** 正常完成后运行一次。若同时要求移除，先回收成员。取消或重定向不会调用旧回调。 */
    fun onComplete(action: Runnable): ExitSpec = apply { completion = action }

    /** 保留成员当前的运动（位置、速度、力）；只缩片元。 */
    fun preserveMotion(): ExitSpec = apply { preserve = true }

    /** 退场结束后移除成员；不调用则只做尺寸收束。 */
    fun removeWhenComplete(): ExitSpec = apply { removeAfter = true }

    /** 由 PD 完成账本回报，而不是本地定时器。 */
    val state: ExitState
        get() = when {
            !applied -> ExitState.NOT_STARTED
            manager.actions.isExiting(token) -> ExitState.RUNNING
            else -> ExitState.COMPLETED
        }

    val preservesMotion: Boolean get() = preserve

    internal fun noteDuration(ticks: Int) {
        if (ticks > maxTicks) maxTicks = ticks
    }

    internal fun checkAvailable() {
        checkLocalized(fadeEasing == null && !manager.actions.isShrinking(token)) { translation("error.exit.shrinking") }
    }

    internal fun apply() {
        if (applied) return
        if (fadeEasing == null) checkAvailable()
        else requireLocalized(removeAfter) { translation("error.exit.fade_removal") }
        applied = true
        val target = group
        val remove = removeAfter
        val done = completion
        val onEnd: (() -> Unit)? = if (!remove && done == null) null else {
            {
                if (remove) {
                    if (target != null) target.remove() else for (handle in handles) handle.remove()
                }
                if (done != null) notifyParticleListener(token, "exit.onComplete") { done.run() }
            }
        }
        if (maxTicks <= 0) {
            manager.actions.cancelExit(token)
            onEnd?.invoke()
            return
        }
        val ids = (handles as? GroupMembers)?.ids ?: handles.map { it.id }
        manager.actions.watchExit(token, ids, maxTicks, fadeEasing, channels, onEnd)
    }
}

/** Java 静态入口。 */
object Exits {
    @JvmStatic
    fun group(group: ParticleGroup): ExitSpec {
        val engine = group.manager.store
        val ids = engine.getGroup(group.id)?.memberSnapshot().orEmpty()
        return ExitSpec(group.manager, GroupMembers(ids, group.manager), group, group.exitToken)
    }

    @JvmStatic
    fun batch(batch: ParticleBatch): ExitSpec =
        ExitSpec(batch.manager, batch.handles(), null, batch.exitToken)

    @JvmStatic
    fun apply(spec: ExitSpec) {
        spec.apply()
    }
}

/** 组退场；链式返回组本身，方便继续 `retire`/`remove`。 */
fun ParticleGroup.exit(block: ExitSpec.() -> Unit): ParticleGroup {
    val spec = Exits.group(this)
    spec.block()
    spec.apply()
    return this
}

/** 批量退场；链式返回批量本身。 */
fun ParticleBatch.exit(block: ExitSpec.() -> Unit): ParticleBatch {
    val spec = Exits.batch(this)
    spec.block()
    spec.apply()
    return this
}
