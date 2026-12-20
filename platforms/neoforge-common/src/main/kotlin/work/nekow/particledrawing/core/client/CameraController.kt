package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import java.util.UUID

// 客户端「切换到指定摄像机」预览状态（/pdraw camera 命令用）。
// attach 绑定后每 game tick 用 cameraPoseAt 写入最新姿态，渲染层按 partialTick 插值并覆盖玩家相机的位置/旋转/FOV，动画停止时 detach。
// 姿态是动画局部坐标，输出前统一加播放原点 origin，保证相机与粒子同处一个世界；播放端不自动改玩家相机。
object CameraController {

    /** 当前预览绑定的播放 id（null = 未激活）。 */
    private var animationId: UUID? = null

    /** 当前预览绑定的摄像机 id（`AnimCamera.id`）。 */
    private var cameraId: String? = null

    /** 播放原点（世界坐标）：动画局部坐标 + origin = 世界坐标。 */
    private var origin: Vec3? = null

    /** 插值端点：上一 game tick 与当前 game tick 的姿态（均为动画局部坐标）。 */
    @Volatile
    private var prevPose: ClientAnimationPlayer.CameraPose? = null
    @Volatile
    private var currPose: ClientAnimationPlayer.CameraPose? = null

    /** 绑定到某次播放的某个摄像机（含播放原点）；从下一 tick 起逐刻刷新姿态。 */
    @JvmStatic
    fun attach(animId: UUID, camId: String, playOrigin: Vec3) {
        animationId = animId
        cameraId = camId
        origin = playOrigin
    }

    /**
     * 写入最新姿态快照，每个 game tick 由 ClientAnimationManager 调用。
     * [newPose] 为 null 表示姿态求值失败（摄像机不存在等），此时退出预览。
     */
    @JvmStatic
    fun updatePose(newPose: ClientAnimationPlayer.CameraPose?) {
        if (newPose == null) {
            detach()
            return
        }
        prevPose = currPose
        currPose = newPose
    }

    /** 退出预览，恢复正常视角。 */
    @JvmStatic
    fun detach() {
        animationId = null
        cameraId = null
        origin = null
        prevPose = null
        currPose = null
    }

    /** 是否处于摄像机预览模式。 */
    @JvmStatic
    fun isActive(): Boolean = animationId != null && cameraId != null

    /** 当前绑定的播放 id（供管理器每 tick 查询对应 entry）。 */
    @JvmStatic
    fun activeAnimationId(): UUID? = animationId

    /** 当前绑定的摄像机 id。 */
    @JvmStatic
    fun activeCameraId(): String? = cameraId

    /**
     * 渲染帧姿态（世界坐标，含播放原点偏移）：在上一 tick 与当前 tick 姿态间按
     * [partialTicks]（0..1，自上一 game tick 起经过的渲染进度）线性插值。
     * 刚绑定、还没有上一 tick 姿态时直接返回当前姿态。
     */
    @JvmStatic
    fun currentPose(partialTicks: Double): ClientAnimationPlayer.CameraPose? {
        val o = origin ?: return null
        val from = prevPose
        val to = currPose ?: return null
        if (from == null) return offset(to, o)
        val f = partialTicks.coerceIn(0.0, 1.0)
        val pos = DoubleArray(3)
        val target = DoubleArray(3)
        for (i in 0 until 3) {
            pos[i] = from.pos[i] + (to.pos[i] - from.pos[i]) * f
            target[i] = from.target[i] + (to.target[i] - from.target[i]) * f
        }
        val roll = from.roll + (to.roll - from.roll) * f
        val fov = from.fov + (to.fov - from.fov) * f
        val out = ClientAnimationPlayer.CameraPose(pos, target, roll, fov)
        return offset(out, o)
    }

    /** 渲染帧 FOV（度）：与 [currentPose] 同规则插值；未激活返回 null，是否覆盖由 ComputeFov 事件决定。 */
    @JvmStatic
    fun currentFov(partialTicks: Double): Float? {
        val from = prevPose
        val to = currPose ?: return null
        if (from == null) return to.fov.toFloat()
        val f = partialTicks.coerceIn(0.0, 1.0)
        return (from.fov + (to.fov - from.fov) * f).toFloat()
    }

    /** 动画局部姿态 + 播放原点 = 世界姿态；数组就地复制，不动缓存端点。 */
    private fun offset(p: ClientAnimationPlayer.CameraPose, o: Vec3): ClientAnimationPlayer.CameraPose {
        return ClientAnimationPlayer.CameraPose(
            doubleArrayOf(p.pos[0] + o.x, p.pos[1] + o.y, p.pos[2] + o.z),
            doubleArrayOf(p.target[0] + o.x, p.target[1] + o.y, p.target[2] + o.z),
            p.roll,
            p.fov,
        )
    }

    // 自由镜头：/pdraw camera 把目标姿态写进来，渲染帧向目标插值，避免 20 tick 的命令更新变成台阶。

    /** 渲染帧取用的自由镜头姿态。 */
    data class FreePose(
        @JvmField val x: Double,
        @JvmField val y: Double,
        @JvmField val z: Double,
        @JvmField val yaw: Float,
        @JvmField val pitch: Float,
        @JvmField val fov: Float,
    )

    private class FreeTarget(
        var x: Double,
        var y: Double,
        var z: Double,
        var yaw: Float,
        var pitch: Float,
        var fov: Float,
        var smooth: Double,
    )

    @Volatile
    private var remoteFreeTarget: FreeTarget? = null
    @Volatile
    private var localFreeTarget: FreeTarget? = null
    private val freeTarget: FreeTarget? get() = localFreeTarget ?: remoteFreeTarget
    private var freeCurrent: FreeTarget? = null
    private var freeLastNanos = 0L

    /** 写入自由镜头目标姿态；[smooth] 是每秒逼近速率，0 表示直接跳到目标。 */
    @JvmStatic
    fun setFreeCamera(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, fov: Float, smooth: Double) {
        remoteFreeTarget = FreeTarget(x, y, z, yaw, pitch, fov, smooth.coerceIn(0.0, 60.0))
    }

    /** 退出自由镜头，恢复玩家视角。 */
    @JvmStatic
    fun clearFreeCamera() {
        remoteFreeTarget = null
        if (localFreeTarget == null) resetFreeInterpolation()
    }

    internal fun setLocalFreeCamera(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, fov: Float, smooth: Double) {
        if (localFreeTarget == null) resetFreeInterpolation()
        localFreeTarget = FreeTarget(x, y, z, yaw, pitch, fov, smooth.coerceIn(0.0, 60.0))
    }

    internal fun clearLocalFreeCamera() {
        if (localFreeTarget == null) return
        localFreeTarget = null
        resetFreeInterpolation()
    }

    internal fun clearAllFreeCameras() {
        remoteFreeTarget = null
        localFreeTarget = null
        resetFreeInterpolation()
    }

    internal fun isLocalFreeCameraActive(): Boolean = localFreeTarget != null

    private fun resetFreeInterpolation() {
        freeCurrent = null
        freeLastNanos = 0L
    }

    /** 是否处于自由镜头模式。 */
    @JvmStatic
    fun isFreeCameraActive(): Boolean = freeTarget != null

    /** 当前渲染帧的 FOV；未激活返回 null。 */
    @JvmStatic
    fun freeCameraFov(): Float? = freeCurrent?.fov ?: freeTarget?.fov

    /** 推进并返回本渲染帧的自由镜头姿态。 */
    @JvmStatic
    fun freeCameraPose(): FreePose? {
        val target = freeTarget ?: return null
        val now = System.nanoTime()
        val current = freeCurrent
        if (current == null) {
            freeCurrent = FreeTarget(target.x, target.y, target.z, target.yaw, target.pitch, target.fov, target.smooth)
            freeLastNanos = now
            return FreePose(target.x, target.y, target.z, target.yaw, target.pitch, target.fov)
        }
        val dt = (now - freeLastNanos).coerceIn(0L, 100_000_000L) / 1_000_000_000.0
        freeLastNanos = now
        val factor = if (target.smooth <= 0.0) 1.0 else 1.0 - kotlin.math.exp(-target.smooth * dt)
        val k = factor.toFloat()
        current.x += (target.x - current.x) * factor
        current.y += (target.y - current.y) * factor
        current.z += (target.z - current.z) * factor
        current.yaw += wrapDegrees(target.yaw - current.yaw) * k
        current.pitch += (target.pitch - current.pitch) * k
        current.fov += (target.fov - current.fov) * k
        return FreePose(current.x, current.y, current.z, current.yaw, current.pitch, current.fov)
    }

    private fun wrapDegrees(value: Float): Float {
        var wrapped = value % 360.0f
        if (wrapped > 180.0f) wrapped -= 360.0f
        if (wrapped < -180.0f) wrapped += 360.0f
        return wrapped
    }
}
