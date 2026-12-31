package work.nekow.particledrawing.api

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.morph.MorphOptions
import work.nekow.particledrawing.animation.morph.MorphSpec
import work.nekow.particledrawing.animation.morph.MorphSlotFormulas
import work.nekow.particledrawing.animation.morph.MorphSpace
import work.nekow.particledrawing.animation.program.AnimInstruction
import work.nekow.particledrawing.animation.program.InstructionTime
import work.nekow.particledrawing.animation.program.ProgramReplay
import work.nekow.particledrawing.animation.script.GroupFormulaInputs
import work.nekow.particledrawing.animation.script.ScriptException
import work.nekow.particledrawing.animation.program.EntityBinding
import work.nekow.particledrawing.animation.program.PivotRef
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.AnimationProgramAppendPayload
import work.nekow.particledrawing.core.network.AnimationProgramCodecs
import work.nekow.particledrawing.core.network.AnimationProgramPayload
import work.nekow.particledrawing.core.network.ProgramAnchorPayload
import work.nekow.particledrawing.core.network.SetProgramVarEasePayload
import work.nekow.particledrawing.core.network.SetProgramVarPayload
import work.nekow.particledrawing.core.client.ClientAnimationProgramManager
import work.nekow.particledrawing.core.server.ServerProgramDelivery
import work.nekow.particledrawing.animation.program.finiteDurationMs
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.platform.LoaderPlatform
import java.util.UUID
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.toMinecraft
import work.nekow.particledrawing.pointset.PointSet

/**
 * 编排式动画的粒子组：一组可同时变换的粒子（由 Draw 工具或 [ParticleManager.createGroup] 创建）。
 *
 * 成员基本固定、变换为组级统一（旋转/缩放/脉冲/路径/淡入淡出）时用它：链式调用录制 [AnimInstruction]
 * 指令流一次下发，客户端本地求值；成员逐 tick 增删、每颗粒子各自受力或按位置回收的粒子流用 [ParticleBatch]。
 *
 * 轴心是程序级状态，由 [setPivot] / [followEntity] 绑定，绑定一次对其后的 [rotate] / [spin] / [scale] /
 * [oscillate] 生效；旋转与缩放类指令只认当前轴心，调用顺序即语义。轴心同时是 arm 基准，客户端按
 * 「成员生成位置 − 轴心」反算相对偏移，[move] / [movePath] 不改它。
 *
 * delay 推进时间线游标（累积、不清零），程序下发之后录制的指令按「从现在起」读（见 [delay]）；
 * 多条 [rotate] / [spin] 的角度累加，后一条不覆盖前一条的相位。
 */
@Suppress("unused")
class ParticleGroup(
    val id: UUID,
    var pivot: Vec3,
    internal val manager: ParticleManager
) {

    /** 可读退场的稳定令牌；重复 exit 用同一令牌重定向，旧完成信号按版本丢弃。 */
    internal val exitToken: UUID get() = id

    internal var drawCollector: ((Draw.Placement) -> Unit)? = null
    internal val programCursorMs: Long get() = cursorMs
    internal val programEntities: List<String> get() = entityBindings.keys.toList()
    internal val programVariables: Set<String> get() = vars.keys
    internal val hasProgramExpression: Boolean get() = expressionMode

    private var membersReadyTick = 0L
    private var programFlushScheduled = false
    private val pendingPrograms = ArrayList<() -> Unit>()

    /** 游戏刻数，表示距离最后一批延迟绘制成员进入组时间线还有多久。 */
    fun ticksUntilDrawReady(): Long = (membersReadyTick - manager.tasks.currentTick()).coerceAtLeast(0L)

    internal fun markDrawDelay(ticks: Int) {
        if (ticks > 0) membersReadyTick = maxOf(membersReadyTick, manager.tasks.currentTick() + ticks + 1L)
    }

    /** 录制多条组指令，等延迟绘制成员就绪后，按调用顺序开始。 */
    @JvmOverloads
    fun program(replace: Boolean = false, actions: java.util.function.Consumer<ParticleGroup>) {
        program(replace, { error ->
            AnimationScheduler.reportFailure(error)
        }) { actions.accept(this) }
    }

    internal fun program(replace: Boolean, onError: (Throwable) -> Unit, actions: () -> Unit) {
        if (replace) {
            requireLocalized(!hasDeliveredProgram()) { translation("error.command.v2.reset_delivered") }
            pendingPrograms.clear()
        }
        val apply = {
            if (replace) {
                work.nekow.particledrawing.i18n.checkLocalized(resetRecordedProgram()) {
                    translation("error.command.v2.reset_delivered")
                }
            } else beginProgramAppend()
            recordProgram(actions)
        }
        if (ticksUntilDrawReady() == 0L) apply()
        else {
            pendingPrograms += {
                try {
                    apply()
                } catch (error: Throwable) {
                    onError(error)
                }
            }
            scheduleProgramFlush()
        }
    }

    private fun scheduleProgramFlush() {
        if (programFlushScheduled) return
        programFlushScheduled = true
        val wait = ticksUntilDrawReady().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        manager.tasks.scheduleOwned(manager.dimensionId, wait, id) {
            programFlushScheduled = false
            if (ticksUntilDrawReady() != 0L) scheduleProgramFlush()
            else {
                val queued = pendingPrograms.toList()
                pendingPrograms.clear()
                for (apply in queued) apply()
            }
        }
    }

    private fun beginProgramAppend() {
        if (!hasDeliveredProgram()) return
        cursorMs = 0
        clock.beginAppend(manager.gameTime)
    }

    /** 时间线游标（毫秒）：delay 累积推进（1 game tick = 50ms）。 */
    private var cursorMs = 0L
    private val instructionTime = InstructionTime()

    /** 已录制的指令流（未下发部分）。 */
    private val instructions = ArrayList<AnimInstruction>()
    private var pendingActions = 0

    // A command can emit thousands of instructions in one tick. Keep the first full packet
    // immediate and combine subsequent appends until the next variable update or command end.
    private var commandAppends: MutableList<AnimInstruction>? = null

    private fun recordProgram(actions: () -> Unit) {
        check(commandAppends == null)
        commandAppends = ArrayList()
        try {
            actions()
        } finally {
            val batch = checkNotNull(commandAppends)
            commandAppends = null
            sendCommandAppends(batch)
        }
    }

    private fun sendCommandAppends(batch: MutableList<AnimInstruction>) {
        if (batch.isEmpty()) return
        if (manager.isLocal) ClientAnimationProgramManager.append(id, batch, manager.local)
        else ServerProgramDelivery.sendAppendToSent(id, manager.getPlayers()) { player -> sendAppends(batch, listOf(player)) }
        batch.clear()
    }

    /** 迟到重放与在线增量分开维护，不能压缩已经排队、等待网络编码的包。 */
    private val deliveredInstructions = ProgramReplay()

    internal fun maintainReplay() {
        if (armed) deliveredInstructions.maintain(clock.elapsedMs(manager.gameTime))
    }

    internal fun releaseReplay() {
        deliveredInstructions.clear()
        deliveryMembers = emptyList()
        liveUpdates = null
        lastAnchor = null
    }

    /** 迟到补发用的程序基准；全量下发时更新。 */
    private var deliveryMembers: List<UUID> = emptyList()
    private var deliveryAnchorTick: Long = 0L
    private var deliveryPivot: Vec3 = Vec3.ZERO

    /** 程序是否已随粒子清单下发（后续走增量 append）。 */
    private var armed = false
    /** 是否已经登记过 retire/onAnimationComplete 兜底；用于拒绝“退休后追加无限表达式”。 */
    private var completionRegistered = false

    /** 是否已经绑定过可移动轴心（[updateAnchor] 的前置条件）。 */
    private var movableAnchor = false
    private var lastAnchor: ProgramAnchorPayload? = null
    private var liveUpdates: ProgramUpdates? = null

    private fun sendVariable(name: String, formula: String) {
        if (manager.isLocal) ClientAnimationProgramManager.setVariable(id, name, formula, manager.local)
        else sendUpdate(SetProgramVarPayload(id, name, formula))
    }

    private fun sendUpdate(payload: work.nekow.particledrawing.core.network.CustomPacketPayload) {
        ServerProgramDelivery.sendAppendToSent(id, manager.getPlayers()) { LoaderPlatform.sendToPlayer(it, payload) }
    }

    /** 时间轴里最晚的「有限指令结束时刻」（程序相对毫秒）；-1 = 没有有限指令。 */
    private var timelineEndMs: Long = -1L

    /** 变量缓动的截止 tick（服务端 tick，名字 → 到点时刻）；重定向替换同名旧终点。 */
    private val varEaseEndTicks = HashMap<String, Long>()

    /** 是否已经出现表达式指令：糖指令一条都不执行，完成账本只认表达式的有限时长与变量缓动。 */
    private var expressionMode = false

    /** 表达式自己的到期时刻（程序相对毫秒）；-1 = 一直求值。 */
    private var expressionEndMs: Long = -1L

    /** 表达式指令在程序时间轴上的起点（毫秒）；阶段句柄用它与当前程序时间求差。 */
    private var expressionStartProgramMs: Long? = null

    /** 游标 → 程序时刻的换算（增量追加按「从现在起」读）。 */
    private val clock = GroupClock()

    /** 实体注册表与初始变量。 */
    private val entityBindings = LinkedHashMap<String, EntityBinding>()
    private val vars = LinkedHashMap<String, Double>()

    /** 可读表达式 DSL 登记过的参数名与调试元数据，防止重复绑定/命名冲突。 */
    internal val readableParameterNames = HashSet<String>()
    internal val readableParameters = ArrayList<ParameterInfo>()

    /** handle 合法性：公式标识符 + 不得与内建常量/属性寄存器撞名。 */
    private val HANDLE_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
    private val RESERVED_NAMES = setOf("i", "n", "t", "PI", "E") +
        setOf("pos", "color", "velocity", "acceleration", "scale", "entity", "world", "glow", "light")

    /** handle 在实体注册表中必须唯一，也不得与程序变量重名，同名会在公式环境里互相覆盖。 */
    private fun requireFreeHandle(handle: String) {
        requireLocalized(handle !in entityBindings && handle !in vars) { translation("error.group.handle_taken", handle) }
    }

    /** 可读表达式构建时检查实体句柄是否已登记。 */
    internal fun hasEntityHandle(handle: String): Boolean = handle in entityBindings

    private fun validateFormula(code: String, block: Boolean = false) {
        val inputs = GroupFormulaInputs(entityBindings.keys.withIndex().associate { it.value to it.index })
        try {
            if (block) {
                requireLocalized(inputs.compile(code, vars.keys) != null) {
                    translation("error.expression.formula_field", "expression", code)
                }
            } else {
                inputs.expression(code)
            }
        } catch (error: ScriptException) {
            throw LocalizedArgumentException(translation("error.expression.formula_field", "expression", error.message), error)
        }
    }

    // 轴心与成员

    /**
     * 设置变换轴心（固定坐标），同时作为 arm 基准（客户端按「成员生成位置 − 轴心」反算相对偏移）。
     * 一直生效到下一次 [setPivot] / [followEntity]，其后的 [rotate] / [spin] / [scale] / [oscillate] 都绕它算。
     */
    fun setPivot(pivot: Vec3): ParticleGroup {
        this.pivot = pivot
        emit(AnimInstruction.BindPivot(cursorNow(), PivotRef.Fixed(pivot)))
        return this
    }

    /** [setPivot] 的分量重载。 */
    fun setPivot(x: Number, y: Number, z: Number): ParticleGroup {
        return setPivot(Vec3(x.toDouble(), y.toDouble(), z.toDouble()))
    }

    /**
     * 轴心切换为跟随实体：组随实体位置移动（+偏移），由客户端本地解析。
     *
     * 绑定后对其后的 [rotate] / [spin] / [scale] / [oscillate] 生效；绑定即改 arm 基准，
     * 铺成员与绑定的先后决定相对偏移的基准，先绑定再铺成员最直观。
     *
     * @param uuid 目标实体 UUID
     * @param offset 相对实体位置（脚底）的偏移
     * @param local true = 整组连偏移一起随实体朝向旋转；false = 只跟随位置（世界朝向）
     */
    fun followEntity(uuid: UUID, offset: Vec3 = Vec3.ZERO, local: Boolean = false): ParticleGroup {
        pivot = offset.add(pivot)
        emit(AnimInstruction.BindPivot(cursorNow(), PivotRef.FollowEntity(uuid, offset, local)))
        return this
    }

    /**
     * 向该组添加一个粒子。
     * @param handle 粒子的句柄，可为 null（粒子因达到上限被拒绝时）
     */
    fun add(handle: ParticleHandle?) {
        if (handle == null) return
        // 已下发程序后新增成员需要协议级“加入成员”通道；当前只能全量 re-arm，会重置时间轴/双重变换，
        // 因此显式拒绝，避免产生看似成功但动画错乱的组。
        requireLocalized(!armed) { translation("error.group.members_after_delivery") }
        manager.requireSameOwner(handle.manager)
        if (handle.data() != null) {
            // 既有粒子：同步服务端 groupId 与玩家组计数，后续可见性/销毁才会按新组处理。
            manager.actions.reassignGroup(handle.id, id)
        } else if (handle.isPending()) {
            // 延迟生成/尚未落地：先记下预挂组，出生包直接带这个组。
            manager.store.associatePending(handle.id, id, handle.budget)
        } else {
            return
        }
        if (!manager.isLocal) refreshProgramAfterMemberChange()
    }

    /**
     * 程序已经下发后成员清单变化：用当前成员重发全量。
     *
     * 不能走 [flush] 的首次分支，因为那会把已下发的指令历史清成待发指令；
     * 这里只更新成员并让已投递玩家重新 arm，迟到者仍按原程序起点补挂。
     */
    private fun refreshProgramAfterMemberChange() {
        val engine = manager.getEngine()
        if (!ServerProgramDelivery.isRegistered(id)) {
            armed = false
            return
        }
        val members = engine.getGroup(id)?.memberIds()?.toList().orEmpty()
        requireLocalized(members.size <= MAX_MEMBERS_PER_PROGRAM) {
            translation("error.group.size_limit", id, members.size, MAX_MEMBERS_PER_PROGRAM)
        }
        deliveryMembers = members
        // 成员减少只需更新投递清单；已收到程序的玩家继续用现有时间轴，不能 re-arm（会二次叠加变换）。
        ServerProgramDelivery.update(id, manager.dimensionId, members) { player -> sendFullProgram(player) }
        val candidates = engine.playersTrackingAny(members)
        ServerProgramDelivery.sendToAny(id, manager.getPlayers(), candidates)
        armed = true
    }

    /**
     * 绑定一个可移动轴心（黑洞中心、重力场中心、跟随投射物的法阵）：绑定一次即可，
     * 位置用 [updateAnchor] 逐 tick 更新，客户端按相邻两个样本插值渲染。
     *
     * 固定轴心要挪得每 tick 再 `setPivot` 一次（每 tick 一条绑定指令，帧间硬跳），本方法只发位置。
     * `Anchor.Movable` 的 [Orient.VELOCITY] 让整组随运动方向转向，[Orient.WORLD] 只跟位置；
     * 实体锚点用 [followEntity]，由客户端按 UUID 本地解析。
     *
     * @param anchor 只接受 `Anchor.Fixed`（等价 [setPivot]）与 `Anchor.Movable`
     */
    fun anchor(anchor: Anchor): ParticleGroup {
        when (anchor) {
            is Anchor.Fixed -> {
                pivot = anchor.pos
                emit(AnimInstruction.BindPivot(cursorNow(), PivotRef.Fixed(anchor.pos)))
            }
            is Anchor.Movable -> {
                pivot = anchor.pos
                movableAnchor = true
                lastAnchor = null
                emit(AnimInstruction.BindPivot(cursorNow(), PivotRef.Movable(anchor.pos, anchor.velocity, anchor.orient)))
            }
            is Anchor.Entity -> throw LocalizedArgumentException(
                translation("error.group.entity_anchor")
            )
        }
        return this
    }

    /**
     * 更新可移动轴心的位置（配合 [anchor] 使用）：[previous] / [current] 是服务端相邻的两个样本。
     *
     * 客户端按这对样本插值渲染，相位与 `track` 粒子一致；样本间距过大（瞬移）或断流后的
     * 第一条样本都按跳变处理。
     *
     * @param previous 上一条样本（上一 tick 的位置）
     * @param current 本条样本（本 tick 的位置）
     * @param velocity 本 tick 的速度，只在轴心朝向为 `Orient.VELOCITY` 时用于整组转向
     */
    @JvmOverloads
    fun updateAnchor(previous: Vec3, current: Vec3, velocity: Vec3 = current.subtract(previous)): ParticleGroup {
        requireLocalized(movableAnchor) {
            translation("error.group.movable_anchor")
        }
        pivot = current
        if (manager.local != null && armed) {
            ClientAnimationProgramManager.applyAnchor(id, previous, current, velocity, manager.local)
            return this
        }
        val update = ProgramAnchorPayload(
            id, previous.x, previous.y, previous.z, current.x, current.y, current.z,
            velocity.x, velocity.y, velocity.z,
        )
        lastAnchor = update
        if (!manager.isLocal) sendUpdate(update)
        return this
    }

    /** [updateAnchor] 的分量重载。 */
    fun updateAnchor(
        prevX: Number, prevY: Number, prevZ: Number,
        x: Number, y: Number, z: Number,
        vx: Number, vy: Number, vz: Number,
    ): ParticleGroup = updateAnchor(
        Vec3(prevX.toDouble(), prevY.toDouble(), prevZ.toDouble()),
        Vec3(x.toDouble(), y.toDouble(), z.toDouble()),
        Vec3(vx.toDouble(), vy.toDouble(), vz.toDouble()),
    )

    /**
     * 获取组内成员数量。
     * @return 粒子数量
     */
    fun size(): Int = manager.store.getGroup(id)?.size() ?: 0

    // 完成账本与销毁

    /**
     * 这段编排的账本走完时回调（服务端主线程，误差一两个 tick）。
     *
     * 账本 = 有限时长指令的终点 ∪ 变量缓动的终点（[setVariableInterpolated]）∪ 表达式自己的有限时长。
     * `spin`、无限 `oscillate`、无限时长的表达式、`setVariableLive` 立即赋值都没有终点，不参与；
     * 重定向替换同名旧终点，每 tick 重设新目标期间不会提前触发旧回调。
     * 账本上没有终点时不触发，只在控制台告警。
     */
    fun onAnimationComplete(action: (ParticleGroup) -> Unit): ParticleGroup {
        if (!hasCompletionSource()) {
            LOGGER.warn(translation("log.group.completion_missing").resolve(), id)
            return this
        }
        completionRegistered = true
        manager.actions.completions.onComplete(id, manager.dimensionId, fallbackTicks(), action = { action(this) })
        return this
    }

    /**
     * 客户端把这段编排跑完之后（+[graceTicks]，默认 2 tick）销毁整组。
     *
     * 与 [destroyAfter] 不同：本方法等客户端的完成信号，销毁时刻对齐视觉到零；判定口径与
     * [onAnimationComplete] 相同。客户端不在场或一直不上报时，按账本末端 + 1 秒兜底销毁。
     */
    @JvmOverloads
    fun retire(graceTicks: Int = 2): ParticleGroup {
        requireLocalized(graceTicks >= 0) { translation("error.group.retire_margin") }
        if (!hasCompletionSource()) {
            LOGGER.warn(translation("log.group.retire_missing").resolve(), id)
            return this
        }
        completionRegistered = true
        manager.actions.completions.retire(id, manager.dimensionId, graceTicks, fallbackTicks())
        return this
    }

    /**
     * 每个可见成员从当前显示尺寸和实际对外光强退至零，保留表达式、实体跟随与运动。
     * [over] 按客户端实际粒子更新计刻。全部观察者到达终点后移除整组，失去观察者时由服务端回收。
     * 再次调用从当时的尺寸和光强接续。收束期间与同组的 [exit] 互斥，[remove] 可立即结束。
     */
    @JvmOverloads
    fun shrinkAndRemove(over: Time, easing: Ease = Ease.LINEAR): ParticleGroup {
        val field = translation("field.exit_time").resolve()
        val ticks = over.requireWholeTicks(field)
        requireLocalized(ticks > 0) { translation("error.parameter.positive", field) }
        val members = manager.store.getGroup(id)?.memberIds().orEmpty()
        manager.actions.watchExit(id, members, ticks, easing.toEasingType(), ::remove)
        return this
    }

    /** 账本变动（追加有限指令、变量缓动重定向、立即赋值取消缓动）后替换兜底任务。 */
    private fun ledgerChanged() {
        manager.actions.completions.rescheduleFallback(id, fallbackTicks())
    }

    /** 账本上还有没有「会完成的」事：指令侧（表达式看自己的时长）或未到点的变量缓动。 */
    private fun hasCompletionSource(): Boolean {
        pruneVarEaseEnds()
        if (instructionLedgerEndMs() >= 0L) return true
        return varEaseEndTicks.isNotEmpty()
    }

    /** 指令侧的账本终点：表达式模式看表达式自己的到期时刻，否则看有限糖指令。 */
    private fun instructionLedgerEndMs(): Long =
        if (expressionMode) expressionEndMs else timelineEndMs

    /** 丢掉已经到点的变量缓动（它们不再是「待完成」的事）。 */
    private fun pruneVarEaseEnds() {
        val now = manager.gameTime
        varEaseEndTicks.entries.removeIf { it.value <= now }
    }

    /**
     * 从此刻起到达账本末端的 tick 数。空账本给 -1，已登记的组仍按到点处理。
     */
    private fun fallbackTicks(): Long {
        val now = manager.gameTime
        pruneVarEaseEnds()
        var ticks = -1L
        val instructionEnd = instructionLedgerEndMs()
        if (instructionEnd >= 0L) {
            ticks = clock.ticksFromNow(instructionEnd, now)
        }
        for (deadline in varEaseEndTicks.values) {
            val remaining = deadline - now
            if (remaining > ticks) ticks = remaining
        }
        return ticks
    }

    // 时间线编排

    /**
     * 清空尚未下发的时间线录制状态，让后续录制从游标 0 重新开始。
     * 已经下发过（成员清单已带指令）时返回 false：客户端已持有旧时间线，不能原地清空。
     */
    internal fun resetRecordedProgram(): Boolean {
        if (armed) return false
        instructions.clear()
        pendingActions = 0
        deliveredInstructions.clear()
        instructionTime.reset()
        cursorMs = 0
        timelineEndMs = -1L
        expressionEndMs = -1L
        expressionStartProgramMs = null
        expressionMode = false
        varEaseEndTicks.clear()
        liveUpdates = null
        lastAnchor = null
        movableAnchor = false
        readableParameterNames.clear()
        readableParameters.clear()
        clock.reset()
        return true
    }

    /** 时间线是否已经随成员清单下发过。 */
    internal fun hasDeliveredProgram(): Boolean = armed

    /**
     * 把时间线游标向前推进 [ticks]，之后链式调用的动画方法都在新游标时刻触发。
     * 游标累积、不清零，连续两个动画可以共享同一时刻（如停转与淡出同刻）。
     *
     * 增量追加时读作「从现在起」：程序已下发之后再录制的指令，时刻按录制那一刻 + 本会话已 delay
     * 的时长换算（见 [GroupClock]），不会因为游标落在过去而瞬间完成。全量重发会把时间轴重新起算。
     */
    fun delay(ticks: Int): ParticleGroup {
        cursorMs += ticks.coerceAtLeast(0) * 50L
        return this
    }

    /** 带显式时间的延迟；小数刻必须显式取整。 */
    fun delay(time: Time): ParticleGroup = delay(time.requireWholeTicks("delay"))

    /** 指令对象仅容纳低位，emit 使用完整游标计算起点。 */
    private fun cursorNow(): Int = cursorMs.toInt()

    /**
     * 录制一条指令并立即下发，返回它在程序时刻轴上的位置（供定时销毁对齐）。
     * 时刻在发送时才按当前会话换算，尚未发送的指令不会被提前换算。
     */
    private fun emit(ins: AnimInstruction): Long {
        val now = manager.gameTime
        if (!armed && manager.isLocal) ClientAnimationProgramManager.requireLocalCapacity(id)
        if (!armed) clock.onProgramStart(now)
        val at = clock.programTime(cursorMs, now)
        // 记下账本末端（完成信号与 retire 的兜底时刻靠它）：
        // 表达式走自己的到期时刻，其它有限指令记进 timelineEndMs
        if (ins is AnimInstruction.Expression) {
            val next = if (ins.durationMs > 0) at + ins.durationMs else -1L
            if (next != expressionEndMs) {
                expressionEndMs = next
                // 账本末端变化：retire/onComplete 的兜底必须重排，否则追加表达式会按旧末端提前收组。
                ledgerChanged()
            }
        } else {
            ins.finiteDurationMs()?.let { duration ->
                val end = at + duration
                if (end > timelineEndMs) {
                    timelineEndMs = end
                    ledgerChanged()
                }
            }
        }
        instructionTime.appendTo(instructions, ins, at)
        flush(now)
        return at
    }

    /** 首次全量下发，其后增量追加。指令按单包上限拆段，成员数超限直接报错。 */
    private fun flush(nowTick: Long) {
        // 锚点必须与 level.gameTime 同源：客户端用它对齐自己的 level.gameTime，消除双端时钟漂移。
        // 进程级计数器与存档 gameTime 不同源，会让时间线整体错位
        if (!armed) {
            val members = manager.store.getGroup(id)?.memberIds()?.toList()
            if (members.isNullOrEmpty()) {
                LOGGER.warn(translation("log.group.empty").resolve(), id)
                // 没有成员时指令发不出去：留一小段等成员到位，超过上限就丢弃，避免无限增长
                // 每次 emit 最多附带一个时间标记，标记只占网络分包名额。
                if (++pendingActions > MAX_PENDING_INSTRUCTIONS) {
                    LOGGER.warn(
                        translation("log.group.pending_limit").resolve(),
                        id, pendingActions,
                    )
                    instructions.clear()
                    pendingActions = 0
                    instructionTime.reset()
                }
                return
            }
            requireLocalized(members.size <= MAX_MEMBERS_PER_PROGRAM) {
                translation("error.group.size_limit", id, members.size, MAX_MEMBERS_PER_PROGRAM)
            }
            val local = manager.local
            if (local != null) {
                ClientAnimationProgramManager.arm(
                    id, members, nowTick, nowTick, pivot, entityBindings.values.toList(), vars, instructions, local,
                )
                lastAnchor?.let {
                    ClientAnimationProgramManager.applyAnchor(
                        id, Vec3(it.prevX, it.prevY, it.prevZ), Vec3(it.x, it.y, it.z), Vec3(it.vx, it.vy, it.vz), local,
                    )
                }
                liveUpdates?.replay(id, nowTick) { update ->
                    when (update) {
                        is SetProgramVarPayload -> ClientAnimationProgramManager.setVariable(id, update.name, update.value, local)
                        is SetProgramVarEasePayload -> ClientAnimationProgramManager.setVariableEased(
                            id, update.name, update.value, update.durationMs, update.easing, local,
                        )
                    }
                }
            } else {
                deliveredInstructions.clear()
                deliveredInstructions.append(instructions, 0L)
                deliveryMembers = members
                deliveryAnchorTick = nowTick
                deliveryPivot = pivot
                ServerProgramDelivery.register(id, manager.dimensionId, members) { player -> sendFullProgram(player) }
                val candidates = manager.getEngine().playersTrackingAny(members)
                ServerProgramDelivery.sendToAny(id, manager.getPlayers(), candidates)
            }
            instructions.clear()
            pendingActions = 0
            armed = true
        } else if (manager.isLocal) {
            ClientAnimationProgramManager.append(id, instructions, manager.local)
            instructions.clear()
        } else if (instructions.isNotEmpty()) {
            val batch = instructions.toList()
            instructions.clear()
            deliveredInstructions.append(batch, clock.elapsedMs(nowTick))
            val queued = commandAppends
            if (queued == null) {
                ServerProgramDelivery.sendAppendToSent(id, manager.getPlayers()) { player -> sendAppends(batch, listOf(player)) }
            } else {
                queued.addAll(batch)
            }
        }
        clock.onEmit(nowTick, cursorMs)
    }

    /** 给单个玩家补发完整程序（含已下发的追加段），用于迟到可见成员。 */
    private fun sendFullProgram(player: net.minecraft.server.level.ServerPlayer) {
        val replay = deliveredInstructions.snapshot(clock.elapsedMs(manager.gameTime))
        val head = AnimationProgramCodecs.instructionChunks(replay).firstOrNull().orEmpty()
        LoaderPlatform.sendToPlayer(
            player,
            AnimationProgramPayload(
                id,
                deliveryMembers,
                manager.gameTime,
                deliveryAnchorTick,
                deliveryPivot,
                entityBindings.values.toList(),
                vars.toMap(),
                head,
            ),
        )
        val rest = replay.subList(head.size, replay.size)
        if (rest.isNotEmpty()) sendAppends(rest, listOf(player))
        lastAnchor?.let { LoaderPlatform.sendToPlayer(player, it) }
        liveUpdates?.replay(id, manager.gameTime) { LoaderPlatform.sendToPlayer(player, it) }
    }

    /** 追加指令：按单包上限拆段后下发。 */
    private fun sendAppends(batch: List<AnimInstruction>, players: Collection<net.minecraft.server.level.ServerPlayer>) {
        for (chunk in AnimationProgramCodecs.instructionChunks(batch)) {
            for (player in players) {
                LoaderPlatform.sendToPlayer(player, AnimationProgramAppendPayload(id, chunk))
            }
        }
    }

    /** 排一次组销毁：把程序时刻换算成「从此刻起」的 tick 数，避免把销毁推后一整段已运行时长。 */
    private fun scheduleDestroy(programTimeMs: Long) {
        manager.tasks.scheduleOwned(manager.dimensionId, clock.ticksFromNow(programTimeMs, manager.gameTime), id) {
            if (manager.actions.isShrinking(id)) return@scheduleOwned
            manager.actions.destroyGroup(id)
            stopProgramOnClient(destroyParticles = false)
        }
    }
    // 生命周期

    /**
     * 淡入：整组透明度从 0 缓动到各自当前值。
     */
    fun fadeIn(durationTicks: Int, easing: EasingType = EasingType.EASE_OUT): ParticleGroup {
        emit(AnimInstruction.FadeIn(cursorNow(), durationTicks * 50, easing))
        return this
    }

    fun fadeIn(durationTicks: Int, easing: Ease): ParticleGroup =
        fadeIn(durationTicks, easing.toEasingType())

    /** 带显式时间的淡入。 */
    @JvmOverloads
    fun fadeIn(over: Time, easing: Ease = Ease.OUT): ParticleGroup =
        fadeIn(over.requireWholeTicks(translation("field.fade_in").resolve()), easing.toEasingType())

    /**
     * 淡出：整组透明度缓动到 0；[removeAfter] 为 true 时淡出结束（+250ms 余量）由服务端销毁整组，
     * 销毁时刻按该指令的程序时刻 + 时长从当下起算，与客户端口径一致。
     */
    fun fadeOut(durationTicks: Int, removeAfter: Boolean = true, easing: EasingType = EasingType.EASE_IN): ParticleGroup {
        val at = emit(AnimInstruction.FadeOut(cursorNow(), durationTicks * 50, easing))
        if (removeAfter) scheduleDestroy(at + durationTicks * 50L + 250)
        return this
    }

    fun fadeOut(durationTicks: Int, easing: Ease): ParticleGroup =
        fadeOut(durationTicks, true, easing)

    fun fadeOut(durationTicks: Int, removeAfter: Boolean, easing: Ease): ParticleGroup =
        fadeOut(durationTicks, removeAfter, easing.toEasingType())

    /** 带显式时间的淡出。 */
    @JvmOverloads
    fun fadeOut(over: Time, removeAfter: Boolean = true, easing: Ease = Ease.IN): ParticleGroup =
        fadeOut(over.requireWholeTicks(translation("field.fade_out").resolve()), removeAfter, easing.toEasingType())

    /**
     * 定时销毁整组（含所有粒子）。
     * @param ticks 从当前时刻起再等多少 tick 销毁（增量追加时同 [delay]，读作「从现在起」）
     */
    fun destroyAfter(ticks: Int): ParticleGroup {
        scheduleDestroy(clock.programTime(cursorMs, manager.gameTime) + ticks * 50L)
        return this
    }

    /** 带显式时间的定时销毁。 */
    fun destroyAfter(time: Time): ParticleGroup = destroyAfter(time.requireWholeTicks(translation("field.destroy_delay").resolve()))

    /**
     * 停止本组全部持续型动画（无限模式的 spin / oscillate）。
     * 受 delay 游标控制：`.spin(...).delay(100).stopContinuous()` 表示转 100 tick 后停。
     */
    fun stopContinuous(): ParticleGroup {
        emit(AnimInstruction.StopContinuous(cursorNow()))
        return this
    }

    /**
     * 销毁整个粒子组及其所有粒子。
     */
    fun remove() {
        pendingPrograms.clear()
        programFlushScheduled = false
        membersReadyTick = 0L
        manager.actions.cancelExit(exitToken)
        manager.store.clearPendingGroup(id)
        manager.actions.destroyGroup(id)
        stopProgramOnClient(destroyParticles = false)
    }

    private fun stopProgramOnClient(destroyParticles: Boolean) {
        // 组已经收尾：完成信号/兜底销毁与按玩家投递登记一并注销
        if (manager.isLocal) return // destroyGroup 已在本地停掉程序并取消完成登记。
        manager.actions.completions.cancel(id)
        ServerProgramDelivery.clear(id)
        for (player in manager.getPlayers()) {
            LoaderPlatform.sendToPlayer(player, work.nekow.particledrawing.core.network.StopAnimationProgramPayload(id, destroyParticles))
        }
    }

    // 一次性变换（有限时长指令）

    /**
     * 组平移。[delta] 只影响渲染位置（客户端 `pathOffset`），不改轴心绑定；轴心只由
     * [setPivot] / [followEntity] 决定，铺完成员后再 move 不会改变成员的相对偏移基准。
     */
    fun move(delta: Vec3, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        emit(AnimInstruction.Translate(cursorNow(), delta, durationTicks * 50, easing))
        return this
    }

    fun move(delta: Vec3, durationTicks: Int, easing: Ease): ParticleGroup =
        move(delta, durationTicks, easing.toEasingType())
    /**
     * 编队变换：把整组粒子平滑过渡到一组目标槽位。
     *
     * 槽位用公式描述（变量 `i`、`n`、`u`，动态目标还能用 `t`），与命令、脚本共用同一套写法；
     * 每颗粒子按 [MorphOptions.allocation] 选槽位，过渡只改位置，不重生也不销毁成员。
     * [slotCount] 小于成员数时，多出来的成员留在原地；想覆盖整组就传成员数，或用省略槽位数的重载。
     * [MorphOptions.space] 默认世界坐标；设为 `LOCAL` 时槽位相对组锚点，锚点移动目标跟着平移。
     * [MorphOptions.writeAttributes] 开启时，yaw、pitch（度）和 size（粒子 scale 单位）与位置一起缓动。
     * 过渡进行中再次调用会按当前实际位置、速度和外观重新开始。
     */
    @JvmOverloads
    fun morph(
        slotCount: Int,
        position: String,
        options: MorphOptions = MorphOptions(),
        yaw: String? = null,
        pitch: String? = null,
        size: String? = null,
        control1: String? = null,
        control2: String? = null,
        dynamicSlots: Boolean = false,
    ): ParticleGroup {
        requireLocalized(!expressionMode) { translation("error.group.morph_position") }
        MorphSlotFormulas(slotCount, position, yaw, pitch, size, control1, control2).build(0.0)
        emit(
            AnimInstruction.Morph(
                cursorNow(), slotCount, position, yaw, pitch, size, control1, control2,
                MorphSpec.of(options, dynamicSlots),
            ),
        )
        return this
    }

    /**
     * [morph] 的重载：槽位数取当前成员数，整组一起过渡。
     * 槽位比成员少时多出来的成员会停在原地，这个重载省掉先数一遍成员再填数字的步骤。
     */
    @JvmOverloads
    fun morph(
        position: String,
        options: MorphOptions = MorphOptions(),
        yaw: String? = null,
        pitch: String? = null,
        size: String? = null,
        control1: String? = null,
        control2: String? = null,
        dynamicSlots: Boolean = false,
    ): ParticleGroup = morph(this.size(), position, options, yaw, pitch, size, control1, control2, dynamicSlots)

    /**
     * 把成员过渡到一组静态槽位。默认按世界坐标处理；[MorphOptions.space] 为 `LOCAL` 时
     * 每个点都是相对组锚点的偏移。适用于字形、图片或模型采样得到的槽位。
     * 列表会被复制。粒子多于槽位时，多出来的成员留在调用时的位置。
     */
    @JvmOverloads
    fun morph(points: List<Vec3>, options: MorphOptions = MorphOptions()): ParticleGroup {
        requireLocalized(!expressionMode) { translation("error.group.morph_position") }
        requireLocalized(!options.writeAttributes) { translation("error.morph.position_only") }
        return morphSlotsInternal(points.map(::ParticleMorphSlot), options)
    }

    /**
     * 把成员过渡到一处点源（公式、文字、图片、模型、已有组或命名点集）。
     *
     * 点在此刻求值；采样源直接采样，组与点集取当前快照。需要“形变开始时再取目标”的命令写法
     * 由程序草稿提前准备点源，在开始时通过同一入口应用。
     */
    @JvmOverloads
    fun morph(source: PointSource, options: MorphOptions = MorphOptions()): ParticleGroup {
        requireLocalized(!expressionMode) { translation("error.group.morph_position") }
        requireLocalized(!options.writeAttributes) { translation("error.morph.position_only") }
        val context = PointSourceContext(manager)
        return morphPrepared(source.prepare(context, size()), options, context)
    }

    internal fun morphPrepared(
        prepared: PreparedPointSource,
        options: MorphOptions,
        context: PointSourceContext = PointSourceContext(manager),
    ): ParticleGroup = morph(prepared.morphPoints(context, pivot, options.space == MorphSpace.LOCAL), options)

    /** [morph] 的点集重载：核心点集直接当目标。 */
    @JvmOverloads
    fun morph(points: PointSet, options: MorphOptions = MorphOptions()): ParticleGroup {
        requireLocalized(!expressionMode) { translation("error.group.morph_position") }
        requireLocalized(!options.writeAttributes) { translation("error.morph.position_only") }
        return morph(points.toMinecraft(), options)
    }

    /** 把成员过渡到带可选朝向与尺寸的静态槽位，自动启用槽位属性。 */
    @JvmOverloads
    fun morphSlots(slots: List<ParticleMorphSlot>, options: MorphOptions = MorphOptions()): ParticleGroup {
        requireLocalized(!expressionMode) { translation("error.group.morph_position") }
        return morphSlotsInternal(slots.toList(), options.copy(writeAttributes = true))
    }

    private fun morphSlotsInternal(targets: List<ParticleMorphSlot>, options: MorphOptions): ParticleGroup {
        emit(
            AnimInstruction.Morph(
                cursorNow(), targets.size, position = "",
                spec = MorphSpec.of(options, dynamicSlots = false), slots = targets,
            ),
        )
        return this
    }

    /** [move] 的分量重载。 */
    fun move(x: Number, y: Number, z: Number, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        return move(Vec3(x.toDouble(), y.toDouble(), z.toDouble()), durationTicks, easing)
    }

    fun move(x: Number, y: Number, z: Number, durationTicks: Int, easing: Ease): ParticleGroup =
        move(x, y, z, durationTicks, easing.toEasingType())

    /**
     * 逐成员各自方向的平移：每颗粒子沿自己相对轴心的偏移方向外移 `scale × |偏移|`。
     * 用于球面或多面体碎裂后碎片各自沿法线向外飞，这种效果组级 [move] 表达不了。
     *
     * 方向取当前偏移（跟着 [spin] / [rotate] 一起转），所以边转边炸开也是对的；
     * `scale = 1` 表示每颗沿自己的方向移到「偏移长度翻倍」的位置。
     *
     * @param scale 沿各自偏移方向的位移倍率（1 = 移到 2 倍偏移处）
     */
    fun moveAlongOffset(scale: Float, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        emit(AnimInstruction.MoveEach(cursorNow(), scale, durationTicks * 50, easing))
        return this
    }

    fun moveAlongOffset(scale: Float, durationTicks: Int, easing: Ease): ParticleGroup =
        moveAlongOffset(scale, durationTicks, easing.toEasingType())

    /**
     * 绕当前轴心一次性旋转（轴心见 [setPivot] / [followEntity]）；本方法不接受轴心参数，
     * 想绕实体转要先 `followEntity(...)` 再调本方法。
     *
     * 与 [spin] 叠加：多条旋转指令的角度累加，后一条不覆盖前一条的相位；
     * `durationTicks = 0` 即瞬时补相位。
     */
    fun rotate(axis: Vec3, radians: Double, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        emit(AnimInstruction.RotateOnce(cursorNow(), axis, radians, durationTicks * 50, easing))
        return this
    }

    fun rotate(axis: Vec3, radians: Double, durationTicks: Int, easing: Ease): ParticleGroup =
        rotate(axis, radians, durationTicks, easing.toEasingType())

    /** [rotate] 的分量重载。 */
    fun rotate(x: Number, y: Number, z: Number, radians: Double, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        return rotate(Vec3(x.toDouble(), y.toDouble(), z.toDouble()), radians, durationTicks, easing)
    }

    fun rotate(x: Number, y: Number, z: Number, radians: Double, durationTicks: Int, easing: Ease): ParticleGroup =
        rotate(x, y, z, radians, durationTicks, easing.toEasingType())

    /** 重着色到目标颜色。 */
    fun recolor(targetColor: Color, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        emit(AnimInstruction.Recolor(cursorNow(), targetColor.r, targetColor.g, targetColor.b, targetColor.a, durationTicks * 50, easing))
        return this
    }

    fun recolor(targetColor: Color, durationTicks: Int, easing: Ease): ParticleGroup =
        recolor(targetColor, durationTicks, easing.toEasingType())

    /**
     * 相对当前轴心等比缩放：粒子到轴心的距离与视觉大小同乘 [ratio]（2f = 放大两倍），
     * `durationTicks = 0` 表示瞬时跳变。
     *
     * 倍率累积：起点是执行那一刻的当前倍率而非 1，所以 `.scale(0.01f, 0).scale(100f, 3)`
     * 会从 0.01 倍长回 1 倍，中途不会重置回 1。要直接给绝对目标用 [scaleTo]。
     */
    fun scale(ratio: Float, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        emit(AnimInstruction.ScaleBy(cursorNow(), ratio, durationTicks * 50, easing))
        return this
    }

    fun scale(ratio: Float, durationTicks: Int, easing: Ease): ParticleGroup =
        scale(ratio, durationTicks, easing.toEasingType())

    /** [scale] 的显式名字：在当前倍率之上相乘（`scaleBy(0.5f)` = 缩到一半，再来一次还是减半）。 */
    fun scaleBy(ratio: Float, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup =
        scale(ratio, durationTicks, easing)

    fun scaleBy(ratio: Float, durationTicks: Int, easing: Ease): ParticleGroup =
        scale(ratio, durationTicks, easing)

    /**
     * 把组级倍率缓动到绝对目标 [target]（1 = 原始尺寸）：终点是写死的 [target]，
     * 起点同样是执行那一刻的当前倍率。
     *
     * 从零尺寸展开可先 `scaleTo(0f, 0)` 铺成员再 `scaleTo(1f, 6)` 长开；`target = 0`
     * 表示完全收起，客户端不绘制。
     */
    fun scaleTo(target: Float, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        requireLocalized(target >= 0f) { translation("error.group.scale_to") }
        emit(AnimInstruction.ScaleTo(cursorNow(), target, durationTicks * 50, easing))
        return this
    }

    fun scaleTo(target: Float, durationTicks: Int, easing: Ease): ParticleGroup =
        scaleTo(target, durationTicks, easing.toEasingType())

    // 持续运动

    /**
     * 无限匀速旋转（绕当前轴心，同 [rotate]，与其它旋转指令叠加）；用 [stopContinuous] 停止。
     * 先 [followEntity] 再调本方法即为跟随实体转向。
     */
    fun spin(axis: Vec3, radiansPerTick: Double): ParticleGroup {
        emit(AnimInstruction.Spin(cursorNow(), axis, radiansPerTick / 50))
        return this
    }

    /** 折线路径移动：从当前基准出发依次经过 [points]，[easing] 作用于全程进度。同 [move]，不改轴心绑定。 */
    fun movePath(points: List<Vec3>, durationTicks: Int, easing: EasingType = EasingType.LINEAR): ParticleGroup {
        requireLocalized(points.isNotEmpty()) { translation("error.group.path") }
        emit(AnimInstruction.MovePath(cursorNow(), points, durationTicks * 50, easing))
        return this
    }

    fun movePath(points: List<Vec3>, durationTicks: Int, easing: Ease): ParticleGroup =
        movePath(points, durationTicks, easing.toEasingType())

    /**
     * 呼吸脉冲：1× ↔ [peakRatio]× 往复（同样作用于粒子到轴心的距离与视觉大小）；[cycles] 负数无限。
     */
    @Deprecated(
        "Use oscillate(peakRatio, halfPeriodTicks, cycles) for the same triangular wave on both channels",
        ReplaceWith("oscillate(peakRatio, halfPeriodTicks, cycles)"), level = DeprecationLevel.WARNING,
    )
    fun pulse(peakRatio: Float, halfPeriodTicks: Int, cycles: Int = -1): ParticleGroup =
        oscillate(peakRatio, halfPeriodTicks, cycles)

    /** 在 1 与 [peakRatio] 间往返。负循环数表示无限循环；停止时冻结当前倍率。 */
    @Suppress("DEPRECATION")
    @JvmOverloads
    fun oscillate(
        peakRatio: Float, halfPeriodTicks: Int, cycles: Int = -1,
        channel: OscillationChannel = OscillationChannel.BOTH, wave: OscillationWave = OscillationWave.TRIANGLE,
    ): ParticleGroup {
        if (channel == OscillationChannel.BOTH && wave == OscillationWave.TRIANGLE) {
            emit(AnimInstruction.Pulse(cursorNow(), peakRatio, halfPeriodTicks * 50, cycles))
        } else {
            requireLocalized(halfPeriodTicks in 1..Int.MAX_VALUE / 50) { translation("error.program.oscillation") }
            emit(AnimInstruction.Oscillate(cursorNow(), peakRatio, halfPeriodTicks * 50, cycles, channel, wave))
        }
        return this
    }

    // 实体句柄与表达式指令

    /**
     * 定义实体句柄：把 [uuid] 以 [handle] 名写进程序的实体注册表（下发顺序 = 句柄序号）。
     * 公式内通过 `entity.<handle>.<property>` 读取，属性表见 `EntityProp` / `WorldProp` 枚举；
     * 世界属性无需登记，直接 `world.<property>`。
     *
     * handle 必须是合法公式标识符，且不得与内建名（i/n/t/PI/E、x/y/z/r/g/b/a/vx/vy/vz/sc/glow/light）
     * 或已有变量重名，违反立即抛异常。
     */
    fun defineEntity(handle: String, uuid: UUID): ParticleGroup {
        requireLocalized(HANDLE_REGEX.matches(handle)) { translation("error.entity.handle_invalid", handle) }
        requireLocalized(handle !in RESERVED_NAMES) { translation("error.entity.handle_reserved", handle) }
        requireFreeHandle(handle)
        // 实体注册表只随首次全量程序下发；已下发后重建会重置时间轴与变换基准，属于 API 误用，
        // 必须显式失败而不是静默只影响新玩家。
        requireLocalized(!armed) { translation("error.group.define_entity_delivered") }
        validateProgramDeclarations(entityBindings.size + 1, vars.size)
        entityBindings[handle] = EntityBinding(handle, uuid)
        return this
    }

    /** 设置程序静态变量（编译进公式环境的常量）。 */
    fun setVariable(name: String, value: Double): ParticleGroup {
        requireLocalized(name !in entityBindings) { translation("error.group.variable_handle_conflict", name) }
        if (name !in vars) validateProgramDeclarations(entityBindings.size, vars.size + 1)
        liveUpdates?.checkName(name, vars)
        vars[name] = value
        liveUpdates?.clear(name)
        if (varEaseEndTicks.remove(name) != null) ledgerChanged()
        if (armed) {
            // 已下发：走增量变量通道；全量重发会把程序时间轴重置成 0 并二次叠加变换。
            commandAppends?.let(::sendCommandAppends)
            val literal = numberLiteral(value)
            sendVariable(name, literal)
        }
        return this
    }

    /**
     * 当前表达式时刻（组表达式 `t` 的同一时间轴，毫秒）。
     *
     * 表达式尚未下发时为 0；只用于编写门面计算阶段起点，不是独立时钟。
     */
    internal fun currentExpressionTimeMs(): Long {
        val start = expressionStartProgramMs ?: return 0
        val elapsed = clock.elapsedMs(manager.gameTime)
        return (elapsed - start).coerceAtLeast(0L)
    }

    /**
     * 组原生可更新阶段：进度、开始/完成状态从表达式时间 `t` 直接计算，
     * 不引入额外时钟或逐 tick 服务端执行。
     *
     * 同一组的多个输出可复用同一句柄；`start(duration)` 从当前表达式时刻重新计时。
     */
    fun phaseParameter(name: String): PhaseParameter =
        PhaseParameter(this, name).also { it.register() }

    /**
     * 表达式指令：每粒子每 tick 求值 [code]（专用标量公式，与 .pdraw 函数对象的 this 脚本语言不同）。
     * 输出 pos 为世界绝对坐标，可用 i/n/t、标量数学函数、实体和世界输入与程序变量；
     * 一旦出现即接管位置/颜色/缩放的最终解释权，FADE 因子仍叠加其上。
     *
     * @param durationTicks >0 表示求值这么多 tick 后停止求值（粒子停在最后一帧的状态），
     *   到期时刻进完成账本（[onAnimationComplete] / [retire] 认它）；0（默认）= 一直求值。
     */
    @JvmOverloads
    fun expression(code: String, durationTicks: Int = 0): ParticleGroup = expressionInSpace(code, durationTicks, false)

    /** 公式输出相对当前组锚点，自动跟随实体的位置与可选局部朝向。 */
    @JvmOverloads
    fun expressionLocal(code: String, durationTicks: Int = 0): ParticleGroup = expressionInSpace(code, durationTicks, true)

    private fun expressionInSpace(code: String, durationTicks: Int, local: Boolean): ParticleGroup {
        requireLocalized(durationTicks >= 0) { translation("error.group.expression_duration") }
        // 无限表达式不会给账本终点；已经登记 retire/onAnimationComplete 时无法定义“什么时候完成”。
        requireLocalized(!(completionRegistered && durationTicks == 0)) {
            translation("error.group.expression_retire")
        }
        work.nekow.particledrawing.animation.recipe.GroupExpressionOutputs.validate(code)
        validateFormula(code, block = true)
        val before = instructionLedgerEndMs()
        // 表达式接管几何，完成账本改看表达式与变量缓动。
        expressionMode = true
        val at = emit(AnimInstruction.Expression(cursorNow(), code, durationTicks * 50, local))
        expressionStartProgramMs = at
        if (instructionLedgerEndMs() != before) ledgerChanged()
        return this
    }

    /**
     * 运行时热更程序变量（对已激活程序生效）：value 为标量公式字符串，可引用其它程序变量
     * 或直接给常量；该路径不注入 t/i/n，公式不能引用它们。
     *
     * 立即赋值会取消该变量正在进行的缓动（连同它在完成账本上的终点）。
     */
    fun setVariableLive(name: String, value: String) {
        commandAppends?.let(::sendCommandAppends)
        validateFormula(value)
        val updates = liveUpdates ?: ProgramUpdates().also { liveUpdates = it }
        updates.checkName(name, vars)
        if (varEaseEndTicks.remove(name) != null) ledgerChanged()
        updates.record(name, value, manager.gameTime, vars[name])
        sendVariable(name, value)
    }

    /**
     * 运行时热更程序变量，并在 [ticks] tick 内缓动到目标值。
     *
     * 变量常被当作空间端点（光束末端、场中心）：立即赋值会让整段几何瞬移，本方法让客户端从
     * 当前值缓动过去。这条缓动同时进完成账本，`setVariableInterpolated("presence", "0", 7).retire()`
     * 即「7 tick 后归零、然后销毁」；重定向替换同名旧终点，每 tick 重设目标不会提前触发旧回调。
     *
     * [value] 是标量公式字符串（与 [setVariableLive] 同一套求值环境，不注入 t/i/n），
     * 在收到那一刻求出目标值；`ticks = 0` 等价于立即赋值（不进账本）。
     */
    @JvmOverloads
    fun setVariableInterpolated(
        name: String,
        value: String,
        ticks: Int,
        easing: EasingType = EasingType.LINEAR,
    ): ParticleGroup {
        requireLocalized(ticks >= 0) { translation("error.group.variable_duration") }
        validateFormula(value)
        val updates = liveUpdates ?: ProgramUpdates().also { liveUpdates = it }
        updates.checkName(name, vars)
        // 账本：同名重定向直接替换旧终点；0 tick 等于立即赋值，不留终点
        val wasEasing = if (ticks > 0) {
            varEaseEndTicks[name] = manager.gameTime + ticks
            true
        } else {
            varEaseEndTicks.remove(name) != null
        }
        // 重定向与取消都要替换兜底，否则会按老时刻提前收走这个组。
        if (wasEasing) ledgerChanged()
        commandAppends?.let(::sendCommandAppends)
        updates.record(name, value, manager.gameTime, vars[name], ticks, easing)
        val durationMs = (ticks * 50L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (manager.isLocal) ClientAnimationProgramManager.setVariableEased(id, name, value, durationMs, easing, manager.local)
        else sendUpdate(SetProgramVarEasePayload(id, name, value, durationMs, easing))
        return this
    }

    fun setVariableInterpolated(name: String, value: String, ticks: Int, easing: Ease): ParticleGroup =
        setVariableInterpolated(name, value, ticks, easing.toEasingType())

    override fun toString() = "ParticleGroup{$id size=${size()}}"

    companion object {
        /** 一个组的成员上限：受控清单要一次发完，超出会被拒绝。 */
        const val MAX_MEMBERS_PER_PROGRAM = AnimationProgramCodecs.MAX_PROGRAM_MEMBERS

        /** 校验程序可声明的实体与变量总数。 */
        @JvmStatic
        fun validateProgramDeclarations(entities: Int, variables: Int) {
            AnimationProgramCodecs.checkDeclarations(entities, variables)
        }

        /** 没有成员时最多缓存多少条待发指令（之后丢弃并告警，避免无限增长）。 */
        private const val MAX_PENDING_INSTRUCTIONS = 65_536

        private val LOGGER = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")
    }
}
