package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.particle.SingleQuadParticle
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.QuadParticleRenderState
import org.joml.Quaternionf
import org.joml.Vector3f

/**
 * 支持非等宽四边形的 quad 渲染状态：原版每颗粒子只存一个 float 尺寸，四边形永远是正方形，
 * 画不出定向细长线段。
 *
 * add() 时按层与加入顺序额外记一份宽度（高度仍走原版那个 float）；
 * renderRotatedQuad() 里先在四边形自己的坐标系按宽高各自缩放，再按朝向四元数旋转。
 * 宽度缺失时交回原版，均匀四边形不多算。
 */
class OrientedQuadRenderState(internal val compactScene: Boolean = false) : QuadParticleRenderState() {

    /** 普通正方形只计数。出现非等宽粒子或模型时，才补齐它之前的默认值。 */
    private class Widths(val layer: SingleQuadParticle.Layer) {
        var values = FloatArray(0)
        var models = arrayOfNulls<ParticleModelRenderer.Model>(0)
        var count = 0
        var written = 0

        fun add(width: Float, model: ParticleModelRenderer.Model?) {
            val slot = count++
            if (width < 0f && model == null) return
            if (slot >= values.size) {
                values = values.copyOf(maxOf(64, slot + 1, values.size * 2))
                models = models.copyOf(values.size)
            }
            if (slot > written) values.fill(-1f, written, slot)
            models[slot] = model
            values[slot] = width
            written = slot + 1
        }

        fun clear() {
            if (written > 0) models.fill(null, 0, written)
            written = 0
            count = 0
        }
    }

    // 按层排队：一次 buildLayer 只画一层，每层的加入顺序就是它顶点生成的顺序
    private val widths = HashMap<SingleQuadParticle.Layer, Widths>()
    private var lastWidths: Widths? = null
    private val ribbons = HashMap<SingleQuadParticle.Layer, RibbonVertices>()
    private val combinedLayers = it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<SingleQuadParticle.Layer>()

    internal fun ribbonVertices(layer: SingleQuadParticle.Layer): RibbonVertices =
        ribbons.getOrPut(layer) { RibbonVertices(compactScene) }

    override fun isEmpty(): Boolean = super.isEmpty() && ribbons.values.all { it.isEmpty }

    override fun layers(): Set<SingleQuadParticle.Layer> {
        // The vanilla state retains empty layers after clear(). Their textures may have been
        // released during a world change or texture reload.
        combinedLayers.clear()
        for (layer in super.layers()) {
            if ((widths[layer]?.count ?: 0) > 0) combinedLayers.add(layer)
        }
        for ((layer, ribbon) in ribbons) {
            if (!ribbon.isEmpty) combinedLayers.add(layer)
        }
        return combinedLayers
    }

    override fun submit(collector: SubmitNodeCollector, camera: CameraRenderState) {
        if (!isEmpty()) collector.submitQuadParticleGroup(this)
    }

    // 顶点生成的临时对象，只在渲染线程用，复用以免每颗粒子每帧分配
    private val scratchQ = Quaternionf()
    private val scratchV = Vector3f()
    private val modelPosition = Vector3f()

    private var current: Widths? = null
    private var cursor = 0

    /** 下一次 add() 要记的四边形宽度，小于 0 表示均匀；由 BridgeParticle 提交前写入，add() 里消费掉。 */
    var pendingWidth: Float = -1f
    internal var pendingModel: ParticleModelRenderer.Model? = null

    override fun add(
        layer: SingleQuadParticle.Layer,
        x: Float, y: Float, z: Float,
        xRot: Float, yRot: Float, zRot: Float, wRot: Float,
        scale: Float, u0: Float, u1: Float, v0: Float, v1: Float,
        color: Int, lightCoords: Int,
    ) {
        val width = pendingWidth
        pendingWidth = -1f
        val last = lastWidths
        val queue = if (last != null && last.layer == layer) last
            else widths.getOrPut(layer) { Widths(layer) }.also { lastWidths = it }
        queue.add(width, pendingModel)
        pendingModel = null
        super.add(queue.layer, x, y, z, xRot, yRot, zRot, wRot, scale, u0, u1, v0, v1, color, lightCoords)
    }

    override fun buildLayer(layer: SingleQuadParticle.Layer, bufferBuilder: VertexConsumer) {
        val queue = widths[layer]
        current = queue?.takeIf { it.written > 0 }
        cursor = 0
        if ((queue?.count ?: 0) > 0) super.buildLayer(layer, bufferBuilder)
        ribbons[layer]?.writeTo(bufferBuilder)
        current = null
    }

    /** 每帧开头原版会调用本方法清存储，宽度队列跟着一起清，没画到的层也不留陈旧数据。 */
    override fun clear() {
        super.clear()
        for (w in widths.values) w.clear()
        lastWidths = null
        for (ribbon in ribbons.values) ribbon.clear()
        current = null
        cursor = 0
    }

    override fun renderRotatedQuad(
        builder: VertexConsumer,
        x: Float, y: Float, z: Float,
        xRot: Float, yRot: Float, zRot: Float, wRot: Float,
        scale: Float, u0: Float, u1: Float, v0: Float, v1: Float,
        color: Int, lightCoords: Int,
    ) {
        val queue = current
        val index = cursor++
        val width = if (queue != null && index < queue.written) queue.values[index] else -1f
        // 均匀四边形也自己画：原版那条路每颗粒子每帧会 new 一个 Quaternionf 加四个 Vector3f，
        // 两万颗粒子就是每秒几百万个临时对象，是帧时间抖动的主因。
        val uniform = width < 0f || width == scale
        val model = if (queue != null && index < queue.written) queue.models[index] else null
        if (model != null) {
            scratchQ.set(xRot, yRot, zRot, wRot)
            ParticleModelRenderer.draw(model, builder, modelPosition.set(x, y, z), scratchQ,
                if (uniform) scale else width, scale, u0, u1, v0, v1, color, lightCoords)
            return
        }
        val instances = (builder as? SceneParticleVertices)?.instances
        if (instances != null) {
            instances.sprite(x, y, z, xRot, yRot, zRot, wRot, if (uniform) scale else width, scale,
                u0, u1, v0, v1, color, lightCoords)
            return
        }
        scratchQ.set(xRot, yRot, zRot, wRot)
        if (uniform) {
            vertex(builder, x, y, z, 1f, -1f, scale, scale, u1, v1, color, lightCoords)
            vertex(builder, x, y, z, 1f, 1f, scale, scale, u1, v0, color, lightCoords)
            vertex(builder, x, y, z, -1f, 1f, scale, scale, u0, v0, color, lightCoords)
            vertex(builder, x, y, z, -1f, -1f, scale, scale, u0, v1, color, lightCoords)
            return
        }
        // 四角与 UV 的对应关系与原版 renderRotatedQuad 完全一致
        vertex(builder, x, y, z, 1f, -1f, width, scale, u1, v1, color, lightCoords)
        vertex(builder, x, y, z, 1f, 1f, width, scale, u1, v0, color, lightCoords)
        vertex(builder, x, y, z, -1f, 1f, width, scale, u0, v0, color, lightCoords)
        vertex(builder, x, y, z, -1f, -1f, width, scale, u0, v1, color, lightCoords)
    }

    /** 写一个角：先在自己坐标系缩放到 (±宽, ±高)，再按朝向旋转、平移到粒子位置。 */
    private fun vertex(
        builder: VertexConsumer,
        x: Float, y: Float, z: Float,
        nx: Float, ny: Float, width: Float, height: Float,
        u: Float, v: Float, color: Int, lightCoords: Int,
    ) {
        cornerOffset(nx, ny, width, height, scratchQ, scratchV)
        builder.addVertex(scratchV.x + x, scratchV.y + y, scratchV.z + z)
            .setUv(u, v)
            .setColor(color)
            .setLight(lightCoords)
    }

    companion object {
        /**
         * 一个角相对粒子中心的偏移：先在自己坐标系按宽高各自缩放，再按朝向四元数旋转。
         * 单独拆出来是为了能在不启动 Minecraft 的测试里钉住这个顺序。
         */
        @JvmStatic
        fun cornerOffset(nx: Float, ny: Float, width: Float, height: Float, rotation: Quaternionf, out: Vector3f) {
            out.set(nx * width, ny * height, 0f).rotate(rotation)
        }
    }
}
