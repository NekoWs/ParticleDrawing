package work.nekow.particledrawing.api

import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.ServerEffectManager
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation

// 播放、重连补发和停止共用一个关卡。发首包前检查完整受众，不能只取首人维度。
internal inline fun <P, W : Any> playbackLevel(players: Collection<P>, expected: W?, levelOf: (P) -> W): W {
    val level = expected ?: levelOf(requireNotNullLocalized(players.firstOrNull()) { translation("error.animation.players") })
    requireLocalized(players.all { levelOf(it) === level }) { translation("error.animation.player_world") }
    return level
}

// 特效播放门面（服务端），外部模组的主要入口。
object Effects {

    /** 注册 .pdrawc 特效字节，转交 [EffectRegistry.register]。 */
    @JvmStatic
    fun register(key: Identifier, data: ByteArray): Boolean = EffectRegistry.register(key, data)

    /** 播放一个已注册特效；世界坐标由参数里的 [anchor] 决定。 */
    @JvmStatic
    @JvmOverloads
    fun play(key: Identifier, level: ServerLevel, anchor: Anchor, options: EffectOptions = EffectOptions()): EffectHandle {
        val id = ServerEffectManager.play(ParticleUtils.dimensionUUID(level), level.players(), key, anchor, options)
        return EffectHandle(id, level)
    }

    /**
     * 便捷重载：从首个玩家所在维度推导 [ServerLevel]。
     *
     * @param players 同一关卡内收特效的玩家；为空或跨关卡时在发送前抛 [IllegalArgumentException]
     */
    @JvmStatic
    @JvmOverloads
    fun play(key: Identifier, players: Collection<ServerPlayer>, anchor: Anchor, options: EffectOptions = EffectOptions()): EffectHandle {
        val level = playbackLevel(players, null) { PlatformCompat.serverLevelOf(it) }
        val id = ServerEffectManager.play(ParticleUtils.dimensionUUID(level), players, key, anchor, options)
        return EffectHandle(id, level)
    }
}

/**
 * 服务端特效播放句柄：持有播放 ID 与服务端世界，供每 tick 更新锚点 / 控制播放。
 *
 * 控制方法（[seek]/[pause]/[resume]/[setSpeed]）仅在 [EffectOptions] 标记
 * [Authority.SERVER] 时广播；默认 [Authority.CLIENT_LOCAL] 下为 no-op（时钟由客户端各自推进）。
 */
class EffectHandle internal constructor(
    private val playbackId: UUID,
    private val level: ServerLevel,
) {
    /** 更新可移动锚点，每 tick 调用；由服务端批量下发。 */
    fun updateAnchor(pos: Vec3, velocity: Vec3): EffectHandle {
        ServerEffectManager.updateAnchor(playbackId, pos, velocity)
        return this
    }

    /** 静态锚点：整条效果移到世界坐标；跟随实体时每 tick 用实体坐标调用。 */
    fun anchor(x: Double, y: Double, z: Double): EffectHandle {
        ServerEffectManager.updateAnchor(playbackId, Vec3(x, y, z), Vec3.ZERO)
        return this
    }

    fun stop(): EffectHandle {
        ServerEffectManager.stop(playbackId, level.players())
        return this
    }

    /** 跳转到时间轴毫秒位置；未设 `authority(SERVER)` 时为 no-op。 */
    fun seek(ms: Double): EffectHandle {
        ServerEffectManager.seek(playbackId, level.players(), ms)
        return this
    }

    fun pause(): EffectHandle {
        ServerEffectManager.pause(playbackId, level.players())
        return this
    }

    fun resume(): EffectHandle {
        ServerEffectManager.resume(playbackId, level.players())
        return this
    }

    /** 播放倍速，1.0 为正常速度。 */
    fun setSpeed(speed: Double): EffectHandle {
        ServerEffectManager.setSpeed(playbackId, level.players(), effectStepMs(speed))
        return this
    }

    /** 覆盖一个变量（字符串值）：非数字值客户端会忽略。 */
    fun setVariable(name: String, value: String): EffectHandle {
        ServerEffectManager.updateVariable(playbackId, name, value, level.players())
        return this
    }

    /**
     * 参数覆盖（数值）：值与 [setVariable] 同一条链路下发。
     *
     * 没有失败返回：播放已结束或 id 不存在时是 no-op，未知变量名服务端照发、客户端忽略。
     * 服务端记下的值用 [getParam] 读回。
     */
    fun setParam(name: String, value: Double): EffectHandle {
        ServerEffectManager.updateVariable(playbackId, name, value.toString(), level.players())
        return this
    }

    /**
     * 读回最近一次覆盖的参数值（数字）。服务器读不到客户端运行时里的当前 base，
     * 所以这里不是实时值；从未设置过返回 null。
     */
    fun getParam(name: String): Double? = ServerEffectManager.getParam(playbackId, name)

    /** 播放结束回调：自然播完或 stop 都触发，触发后该 ID 的回调被清空。 */
    fun onFinished(cb: (UUID) -> Unit): EffectHandle {
        if (isActive()) EffectCallbacks.onFinished(playbackId, cb)
        return this
    }

    /** 参数变化回调：本地 setParam/setVariable 触发。 */
    fun onParamChanged(cb: (UUID, String, String) -> Unit): EffectHandle {
        if (isActive()) EffectCallbacks.onParamChanged(playbackId, cb)
        return this
    }

    fun isActive(): Boolean = ServerEffectManager.isActive(playbackId)

    fun id(): UUID = playbackId
}
