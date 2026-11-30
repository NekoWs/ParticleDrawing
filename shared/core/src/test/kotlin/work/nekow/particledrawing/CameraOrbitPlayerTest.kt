package work.nekow.particledrawing

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.AnimCamera
import work.nekow.particledrawing.animation.AnimKeyframe
import work.nekow.particledrawing.animation.AnimTrack
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.core.easing.EasingType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 摄像机旋转（绕看向目标点公转）与编辑器同语义。
 */
class CameraOrbitPlayerTest {

    private fun player(cam: AnimCamera, tracks: List<AnimTrack>): ClientAnimationPlayer =
        ClientAnimationPlayer(
            ParticleAnimation(loop = false, particles = emptyList(), tracks = tracks, groups = emptyMap(), cameras = listOf(cam)),
            origin = Vec3.ZERO, startGameTick = 0L, currentGameTick = 0L,
        )

    private fun rotTrack(comp: String, deg: Double, mode: AnimTrack.Mode = AnimTrack.Mode.SET): AnimTrack =
        AnimTrack(TrackPr.of("rot", comp)!!, listOf("c:cam1"), listOf(AnimKeyframe(0, deg, EasingType.LINEAR)), mode)

    private fun track(pr: TrackPr, value: Double, mode: AnimTrack.Mode = AnimTrack.Mode.SET): AnimTrack =
        AnimTrack(pr, listOf("c:cam1"), listOf(AnimKeyframe(0, value, EasingType.LINEAR)), mode)

    @Test
    fun cameraPositionAndTargetCombineSetAndOpTracks() {
        val cam = AnimCamera(
            "cam1", "c",
            doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(0.0, 0.0, 0.0), 0.0, 50.0, rotLocal = false,
        )
        val pose = assertNotNull(
            player(
                cam,
                listOf(
                    track(TrackPr.POS_X, 5.0),
                    track(TrackPr.POS_Y, 2.0, AnimTrack.Mode.OP),
                    track(TrackPr.TARGET_X, 1.0, AnimTrack.Mode.OP),
                    track(TrackPr.TARGET_Z, -4.0),
                ),
            ).cameraPoseAt("cam1", 0.0),
        )
        assertEquals(5.0, pose.pos[0], 1e-9) // SET 覆盖基值
        assertEquals(4.0, pose.pos[1], 1e-9) // OP 在基值上叠加
        assertEquals(3.0, pose.pos[2], 1e-9)
        assertEquals(1.0, pose.target[0], 1e-9) // OP 叠加
        assertEquals(0.0, pose.target[1], 1e-9)
        assertEquals(-4.0, pose.target[2], 1e-9) // SET 覆盖
    }

    @Test
    fun cameraFovFollowsEditorPreviewSemantics() {
        val cam = AnimCamera("cam1", "c", doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 0.0, 50.0)
        val set = assertNotNull(
            player(cam, listOf(track(TrackPr.FOV, 70.0), track(TrackPr.FOV, 5.0, AnimTrack.Mode.OP))).cameraPoseAt("cam1", 0.0),
        )
        assertEquals(70.0, set.fov, 1e-9, "有 SET 轨道时 SET 优先")
        val opOnly = assertNotNull(
            player(cam, listOf(track(TrackPr.FOV, 5.0, AnimTrack.Mode.OP))).cameraPoseAt("cam1", 0.0),
        )
        assertEquals(5.0, opOnly.fov, 1e-9, "无 SET 时 OP 与编辑器预览一样按绝对值解释")
    }

    @Test
    fun worldOrbitMatchesEditorSemantics() {
        val cam = AnimCamera("cam1", "c", doubleArrayOf(2.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), 0.0, 50.0, rotLocal = false)
        val pose = assertNotNull(player(cam, listOf(rotTrack("y", 90.0))).cameraPoseAt("cam1", 0.0))
        // 绕世界 Y 轴 90°：(2,0,0) → (0,0,-2)；target 不变
        assertEquals(0.0, pose.pos[0], 1e-5)
        assertEquals(0.0, pose.pos[1], 1e-5)
        assertEquals(-2.0, pose.pos[2], 1e-5)
        assertEquals(listOf(0.0, 0.0, 0.0), pose.target.toList())
    }

    @Test
    fun localOrbitUsesLookAtFrame() {
        // pos (2,0,0) 看向原点：局部 +Z=(1,0,0)，局部 X（right）=(0,0,-1)，局部 Y=(0,1,0)。
        // 绕局部 X 90°：(2,0,0) → (0,-2,0)
        val cam = AnimCamera("cam1", "c", doubleArrayOf(2.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), 0.0, 50.0, rotLocal = true)
        val pose = assertNotNull(player(cam, listOf(rotTrack("x", 90.0))).cameraPoseAt("cam1", 0.0))
        assertEquals(0.0, pose.pos[0], 1e-5)
        assertEquals(-2.0, pose.pos[1], 1e-5)
        assertEquals(0.0, pose.pos[2], 1e-5)
    }

    @Test
    fun localOrbitIncludesRollInBasis() {
        // pos (0,0,2) 看向原点，roll=90：局部 X 轴转到世界 (0,1,0)；rot.x=90 → (2,0,0)。
        val cam = AnimCamera("cam1", "c", doubleArrayOf(0.0, 0.0, 2.0), doubleArrayOf(0.0, 0.0, 0.0), 90.0, 50.0, rotLocal = true)
        val pose = assertNotNull(player(cam, listOf(rotTrack("x", 90.0))).cameraPoseAt("cam1", 0.0))
        assertEquals(2.0, pose.pos[0], 1e-5)
        assertEquals(0.0, pose.pos[1], 1e-5)
        assertEquals(0.0, pose.pos[2], 1e-5)
    }

    @Test
    fun degenerateLookAtFallsBackToWorld() {
        // 摄像机在目标正上方（视线与世界 up 平行）：lookAt 退化 → 回退世界轴旋转。
        // 绕世界 Z 90°：(0,2,0) → (-2,0,0)
        val cam = AnimCamera("cam1", "c", doubleArrayOf(0.0, 2.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), 0.0, 50.0, rotLocal = true)
        val pose = assertNotNull(player(cam, listOf(rotTrack("z", 90.0))).cameraPoseAt("cam1", 0.0))
        assertEquals(-2.0, pose.pos[0], 1e-5)
        assertEquals(0.0, pose.pos[1], 1e-5)
        assertEquals(0.0, pose.pos[2], 1e-5)
    }

    @Test
    fun coincidentWithTargetSkipsOrbit() {
        val cam = AnimCamera("cam1", "c", doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 0.0), 0.0, 50.0, rotLocal = true)
        val pose = assertNotNull(player(cam, listOf(rotTrack("y", 90.0))).cameraPoseAt("cam1", 0.0))
        assertEquals(listOf(0.0, 0.0, 0.0), pose.pos.toList())
    }
}