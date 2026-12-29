package work.nekow.particledrawing.core.client

import org.joml.Quaternionf

// 1.20 的相机朝 +Z，1.21 的四边形约定朝 -Z。右乘绕 Y 的半圈，
// 同时修正绕序和贴图左右方向。仅在渲染线程使用，不能写回相机本身。
private val facing = Quaternionf()

internal fun Quaternionf.billboardRotation(): Quaternionf = facing.set(-z, w, x, -y)
