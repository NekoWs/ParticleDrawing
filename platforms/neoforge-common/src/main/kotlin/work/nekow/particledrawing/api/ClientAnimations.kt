package work.nekow.particledrawing.api

import work.nekow.particledrawing.core.client.CameraController
import work.nekow.particledrawing.core.client.ClientAnimationManager
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.PlatformCompat
import java.util.UUID

/** 当前客户端上的动画预览与运行状态。 */
object ClientAnimations {
    data class PlaybackStatus(
        val id: UUID,
        val particleCount: Int,
        val currentMs: Int,
        val maxMs: Int,
        val frameCount: Long,
        val lastAdvanceMillis: Double,
        val averageAdvanceMillis: Double,
    )

    /** 切换到播放中动画的摄像机，并返回实际摄像机 ID。 */
    @JvmStatic
    fun previewCamera(name: String): String {
        checkLocalized(PlatformCompat.supportsCameraOverride) { translation("error.camera.unsupported") }
        val target = requireNotNullLocalized(ClientAnimationManager.findCamera(name)) {
            translation("error.camera.not_found", name)
        }
        CameraController.attach(target.animationId, target.cameraId, target.origin)
        CameraController.updatePose(target.pose)
        return target.cameraId
    }

    @JvmStatic
    fun stopCameraPreview() = CameraController.detach()

    @JvmStatic
    fun reloadTextures() = ClientAnimationManager.reloadTextures()

    @JvmStatic
    fun playbacks(): List<PlaybackStatus> = ClientAnimationManager.debugInfo().map { info ->
        PlaybackStatus(info.animId, info.particleCount, info.currentMs, info.maxMs, info.frameCount,
            info.lastAdvanceMillis, info.avgAdvanceMillis)
    }

    @JvmStatic
    fun activeParticleCount(): Int = ClientParticleEngine.instance()?.activeCount() ?: 0
}
