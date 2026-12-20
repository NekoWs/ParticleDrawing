package work.nekow.particledrawing.api

import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.AnimationLoader
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.PdrawcReader
import work.nekow.particledrawing.core.client.ClientAnimationManager
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 客户端本地特效和私有资源。即使在单人世界，集成服务端也无法用这些资源向玩家分发动画。 */
object ClientEffects {
    private val localAssets = ConcurrentHashMap<Identifier, ByteArray>()

    /** 登记签名的 .pdrawc 字节。资源可跨关卡复用，验签失败保留之前的内容。 */
    @JvmStatic
    fun register(key: Identifier, data: ByteArray): Boolean {
        val copy = data.copyOf()
        if (!PdrawcReader.verify(copy)) return false
        localAssets[key] = copy
        return true
    }

    /** 释放本地注册的资源，已开始的播放不受影响。 */
    @JvmStatic
    fun unregister(key: Identifier): Boolean = localAssets.remove(key) != null

    /** 本地资源优先，兼容通过 [EffectRegistry] 注册的公共资源。未找到或解析失败返回 null。 */
    @JvmStatic
    fun play(key: Identifier, anchor: Anchor, options: EffectOptions): ClientEffectHandle? {
        val data = localAssets[key] ?: EffectRegistry.dataFor(key) ?: return null
        val animation = try {
            AnimationLoader.parse(data)
        } catch (_: Exception) {
            return null
        }
        return playModel(animation, anchor, options)
    }

    /** 播放由代码构建或本地文件读取的动画。每次调用独立播放，可并行控制。 */
    @JvmStatic
    fun play(animation: Animation, anchor: Anchor, options: EffectOptions): ClientEffectHandle? {
        val model = try {
            animation.animationModel
        } catch (_: Exception) {
            return null
        }
        return playModel(model, anchor, options)
    }

    private fun playModel(animation: ParticleAnimation, anchor: Anchor, options: EffectOptions): ClientEffectHandle? {
        val level = Minecraft.getInstance().level ?: return null
        LocalParticleWorld.requireCurrent(level)
        val id = UUID.randomUUID()
        ClientAnimationManager.playLocal(id, animation, anchor, options)
        return if (ClientAnimationManager.isLocalActive(id)) ClientEffectHandle(id) else null
    }
}

/** 客户端本地播放句柄：时钟控制始终本地生效；仅从客户端代码调用。 */
class ClientEffectHandle internal constructor(private val playbackId: UUID) {

    fun updateAnchor(pos: Vec3, velocity: Vec3): ClientEffectHandle {
        ClientAnimationManager.updateAnchorLocal(playbackId, pos, velocity)
        return this
    }

    fun stop(): ClientEffectHandle {
        ClientAnimationManager.stopLocal(playbackId)
        return this
    }

    /** 跳转到时间轴毫秒位置（纯本地视觉）。 */
    fun seek(ms: Double): ClientEffectHandle {
        ClientAnimationManager.seekLocal(playbackId, ms)
        return this
    }

    fun pause(): ClientEffectHandle {
        ClientAnimationManager.pauseLocal(playbackId)
        return this
    }

    fun resume(): ClientEffectHandle {
        ClientAnimationManager.resumeLocal(playbackId)
        return this
    }

    /** 播放倍速，1.0 为正常速度。 */
    fun setSpeed(speed: Double): ClientEffectHandle {
        ClientAnimationManager.setSpeedLocal(playbackId, effectStepMs(speed))
        return this
    }

    fun setVariable(name: String, value: String): ClientEffectHandle {
        ClientAnimationManager.updateVariableLocal(playbackId, name, value)
        return this
    }

    /** 静态位置更新。 */
    fun anchor(x: Double, y: Double, z: Double): ClientEffectHandle = updateAnchor(Vec3(x, y, z), Vec3.ZERO)

    fun setParam(name: String, value: Double): ClientEffectHandle = setVariable(name, value.toString())

    /** 返回最近一次覆盖的变量值。 */
    fun getParam(name: String): Double? = ClientAnimationManager.getParamLocal(playbackId, name)

    /** 自然结束或主动 stop 时回调一次，均在客户端主线程执行。 */
    fun onFinished(cb: (UUID) -> Unit): ClientEffectHandle {
        ClientAnimationManager.onFinishedLocal(playbackId, cb)
        return this
    }

    fun onParamChanged(cb: (UUID, String, String) -> Unit): ClientEffectHandle {
        ClientAnimationManager.onParamChangedLocal(playbackId, cb)
        return this
    }

    fun id(): UUID = playbackId

    fun isActive(): Boolean = ClientAnimationManager.isLocalActive(playbackId)
}
