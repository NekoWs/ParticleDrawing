package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement

internal const val packedParticleQuads = false

internal typealias LegacyStorage = ByteBufferBuilder
internal typealias LegacyMeshData = MeshData

internal fun LegacyStorage.beginBatch(mode: VertexFormat.Mode, format: VertexFormat) = BufferBuilder(this, mode, format)
internal fun BufferBuilder.finishBatch() = build()
internal fun BufferBuilder.fullscreenVertex(x: Float, y: Float, z: Float) { addVertex(x, y, z) }
internal fun LegacyMeshData.releaseBatch() = close()
internal fun LegacyStorage.releaseStorage() = close()

internal fun sceneFormat(): VertexFormat = VertexFormat.builder()
    .add("Position", VertexFormatElement.POSITION)
    .add("UV0", VertexFormatElement.UV0)
    .add("Color", VertexFormatElement.COLOR)
    .add("UV2", VertexFormatElement.UV2)
    .add("UV1", VertexFormatElement.UV1)
    .build()

internal fun instanceFormat(): VertexFormat = VertexFormat.builder()
    .add("Corner", VertexFormatElement.POSITION)
    .add("FaceNormal", VertexFormatElement.NORMAL)
    .add("ModelUV", VertexFormatElement.UV0)
    .build()

// 从 1.21 起，绑定着色器会保留绘制批次设置的混合参数。
@Suppress("NOTHING_TO_INLINE")
internal inline fun <T : AutoCloseable> T.useParticleBlend(): T = this
